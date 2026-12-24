package com.nexora.pos.core

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.inventory.CatalogAndInventoryRepository
import com.nexora.pos.core.data.sales.CustomerRepository
import com.nexora.pos.core.data.sales.RefundLineRequest
import com.nexora.pos.core.data.sales.RefundRepository
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.DatabaseSupport
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.YangonTimeBounds
import com.nexora.pos.core.database.entity.DailyClosingEntity
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import com.nexora.pos.core.domain.model.SaleStatus
import com.nexora.pos.core.domain.model.StockMovementType
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class RefundRepositoryV2Test {

    private lateinit var db: NexoraDatabase
    private lateinit var inventoryRepo: CatalogAndInventoryRepository
    private lateinit var customerRepo: CustomerRepository
    private lateinit var salesRepo: SalesRepository
    private lateinit var refundRepo: RefundRepository
    private var nextSeq = 1
    private var nowMs = 1_735_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase

        val clock = object : Clock { override fun nowEpochMs(): Long = nowMs++ }
        val ids = object : IdGenerator { override fun nextId(): String = "id_${nextSeq++}" }
        val logger = LocalRingBufferLogger(isDebug = true, clock = clock)
        inventoryRepo = CatalogAndInventoryRepository(db, clock, ids, logger)
        customerRepo = CustomerRepository(db, clock, ids, logger)
        salesRepo = SalesRepository(db, clock, ids, logger)
        refundRepo = RefundRepository(db, clock, ids, logger)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedProduct(cost: Long = 500L, price: Long = 1_000L, stock: Long = 20L): String {
        val catId = (inventoryRepo.saveCategory(null, "Household") as NexoraResult.Success).value
        return (inventoryRepo.saveProduct(
            null, "RF-01", null, "Water Jug", catId, null, "pcs",
            MoneyMinor(cost), MoneyMinor(price), MoneyMinor(price), QtyMilli.ofWhole(2),
            openingStock = QtyMilli.ofWhole(stock)
        ) as NexoraResult.Success).value
    }

    @Test
    fun `sequential partial line refunds clamp exact total, tax, and COGS with zero 1 MMK drift`() = runBlocking {
        val prodId = seedProduct(cost = 333L, price = 1_000L, stock = 10L)

        // Sell 3 pcs @ 1,000, line discount 2,000 -> net 1,000; 5% exclusive tax = 50 -> total 1,050; COGS = 999
        val saleId = (salesRepo.completeSale(
            clientRequestId = "rf-sale-seq",
            customerId = null,
            priceTier = PriceTier.RETAIL,
            lines = listOf(
                SaleRequestLine(prodId, "pcs", 1_000L, QtyMilli.ofWhole(3), MoneyMinor(1_000L), MoneyMinor(2_000L), PriceTier.RETAIL)
            ),
            taxEnabled = true,
            taxRate = RateBps.fromWholePercent(5L),
            taxInclusive = false,
            paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(1_050L)))
        ) as NexoraResult.Success).value

        val lineItem = salesRepo.getLineItems(saleId).single()
        assertEquals(1_050L, lineItem.lineTotalMinor)
        assertEquals(50L, lineItem.lineTaxMinor)
        assertEquals(999L, lineItem.lineCogsSnapshotMinor)

        // 1st partial refund: 1 pc (restock = true) -> 350, tax 17, cogs 333
        val r1Id = (refundRepo.processRefund(
            "  rf-seq-1  ", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ONE)),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, restockItems = true, reason = "Changed mind"
        ) as NexoraResult.Success).value
        assertEquals(SaleStatus.PARTIAL_REFUND.name, salesRepo.getSaleById(saleId)!!.status)

        // Idempotent retry returns same refundId
        val r1Retry = (refundRepo.processRefund(
            "rf-seq-1", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ONE)),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, restockItems = true
        ) as NexoraResult.Success).value
        assertEquals(r1Id, r1Retry)

        // 2nd partial refund: 1 pc (restock = true)
        val r2Id = (refundRepo.processRefund(
            "rf-seq-2", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ONE)),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, restockItems = true
        ) as NexoraResult.Success).value

        // 3rd final refund: 1 pc (restock = true) -> claims exact residual!
        val r3Id = (refundRepo.processRefund(
            "rf-seq-3", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ONE)),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, restockItems = true
        ) as NexoraResult.Success).value

        val r1 = refundRepo.getRefundWithItems(r1Id)!!.refund
        val r2 = refundRepo.getRefundWithItems(r2Id)!!.refund
        val r3 = refundRepo.getRefundWithItems(r3Id)!!.refund

        assertEquals(1_050L, r1.refundTotalMinor + r2.refundTotalMinor + r3.refundTotalMinor)
        assertEquals(50L, r1.taxReversedMinor + r2.taxReversedMinor + r3.taxReversedMinor)
        assertEquals(999L, r1.cogsReversalMinor + r2.cogsReversalMinor + r3.cogsReversalMinor)
        assertEquals(SaleStatus.REFUNDED.name, salesRepo.getSaleById(saleId)!!.status)
        assertEquals(10_000L, db.productDao().getById(prodId)!!.stockQtyMilli)
        assertEquals(0L, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)

        // Refund payout ledger entry MUST be REFUND_PAYOUT (OUT), never OTHER_INCOME or OpEx
        val txn = db.accountTxnDao().getByRequestId("rf-seq-1-txn")!!
        assertEquals(AccountTxnType.REFUND_PAYOUT.name, txn.txnType)
        assertEquals(false, txn.affectsOperatingExpense)

        // Exceeding max refundable quantity rejected
        val overRef = refundRepo.processRefund(
            "rf-seq-over", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ONE)),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, restockItems = true
        )
        assertTrue(overRef is NexoraResult.Failure && overRef.error is NexoraError.ValidationError)
    }

    @Test
    fun `non-restock refund does not add stock or reverse COGS and missing refund account rolls back`() = runBlocking {
        val prodId = seedProduct(cost = 400L, price = 1_000L, stock = 10L)
        val saleId = (salesRepo.completeSale(
            "rf-norest", null, PriceTier.RETAIL,
            listOf(SaleRequestLine(prodId, "pcs", 1_000L, QtyMilli.ofWhole(2), MoneyMinor(1_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(2_000L)))
        ) as NexoraResult.Success).value
        val lineItem = salesRepo.getLineItems(saleId).single()

        // Missing refund account on cash refund MUST fail and roll back completely
        val missingAcct = refundRepo.processRefund(
            "rf-no-acct", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ONE)),
            refundAccountId = null, restockItems = false
        )
        assertTrue(missingAcct is NexoraResult.Failure && missingAcct.error is NexoraError.ValidationError)
        assertEquals(8_000L, db.productDao().getById(prodId)!!.stockQtyMilli)
        assertEquals(2_000L, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)

        // Non-restock refund succeeds with cogsReversalMinor = 0 and stock still 8
        val rId = (refundRepo.processRefund(
            "rf-damaged", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ONE)),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, restockItems = false, reason = "Cracked handle"
        ) as NexoraResult.Success).value
        val refund = refundRepo.getRefundWithItems(rId)!!.refund
        assertEquals(0L, refund.cogsReversalMinor)
        assertEquals(1_000L, refund.cashRefundedMinor)
        assertEquals(8_000L, db.productDao().getById(prodId)!!.stockQtyMilli)
        assertEquals(1_000L, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
    }

    @Test
    fun `refund after partial customer payment reduces open due first and preserves historical allocations`() = runBlocking {
        val prodId = seedProduct(cost = 500L, price = 1_000L, stock = 20L)
        val cId = (customerRepo.saveCustomer(null, "Daw Aye", allowCredit = true) as NexoraResult.Success).value

        // Credit sale: 10 pcs @ 1,000 = 10,000 (0 paid now, 10,000 due)
        val saleId = (salesRepo.completeSale(
            "rf-cred-sale", cId, PriceTier.RETAIL,
            listOf(SaleRequestLine(prodId, "pcs", 1_000L, QtyMilli.ofWhole(10), MoneyMinor(1_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            paymentLegs = emptyList()
        ) as NexoraResult.Success).value
        val lineItem = salesRepo.getLineItems(saleId).single()

        // Customer pays 4,000 later -> paid 4,000, due 6,000, receivable 6,000
        val payId = (customerRepo.recordCustomerPayment(
            "rf-cred-pay", cId, NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(4_000L)
        ) as NexoraResult.Success).value
        val originalAllocs = db.paymentDao().getCustomerAllocations(payId)
        assertEquals(1, originalAllocs.size)
        assertEquals(4_000L, originalAllocs.single().allocatedMinor)

        // Refund 8 pcs = 8,000 -> reduces 6,000 due first, then 2,000 cash payout!
        val rId = (refundRepo.processRefund(
            "rf-cred-ref", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ofWhole(8))),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, restockItems = true
        ) as NexoraResult.Success).value

        val refund = refundRepo.getRefundWithItems(rId)!!.refund
        assertEquals(8_000L, refund.refundTotalMinor)
        assertEquals(6_000L, refund.creditReducedMinor)
        assertEquals(2_000L, refund.cashRefundedMinor)
        assertEquals(4_000L, refund.cogsReversalMinor)

        // Locked header invariant: paidMinor + dueMinor + creditReducedByRefundMinor == totalMinor
        val saleAfter = salesRepo.getSaleById(saleId)!!
        assertEquals(4_000L, saleAfter.paidMinor)
        assertEquals(0L, saleAfter.dueMinor)
        assertEquals(6_000L, saleAfter.creditReducedByRefundMinor)
        assertEquals(saleAfter.totalMinor, saleAfter.paidMinor + saleAfter.dueMinor + saleAfter.creditReducedByRefundMinor)

        // Customer receivable reduced to 0, cash account balance = 4,000 - 2,000 = 2,000
        assertEquals(0L, customerRepo.getById(cId)!!.receivableMinor)
        assertEquals(2_000L, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)

        // Historical customer_payment_allocations preserved untouched!
        val allocsAfter = db.paymentDao().getCustomerAllocations(payId)
        assertEquals(originalAllocs, allocsAfter)
        assertEquals(18_000L, db.productDao().getById(prodId)!!.stockQtyMilli)
    }

    @Test
    fun `credit-only refund allows null accountId and closed period rejects refund`() = runBlocking {
        val prodId = seedProduct(cost = 500L, price = 1_000L, stock = 10L)
        val cId = (customerRepo.saveCustomer(null, "U Tint", allowCredit = true) as NexoraResult.Success).value
        val saleId = (salesRepo.completeSale(
            "rf-pure-cred", cId, PriceTier.RETAIL,
            listOf(SaleRequestLine(prodId, "pcs", 1_000L, QtyMilli.ofWhole(5), MoneyMinor(1_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            paymentLegs = emptyList()
        ) as NexoraResult.Success).value
        val lineItem = salesRepo.getLineItems(saleId).single()

        // Pure credit refund succeeds with null refundAccountId
        val rId = (refundRepo.processRefund(
            "rf-pure-ok", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ofWhole(2))),
            refundAccountId = null, restockItems = true
        ) as NexoraResult.Success).value
        val r = refundRepo.getRefundWithItems(rId)!!.refund
        assertEquals(2_000L, r.creditReducedMinor)
        assertEquals(0L, r.cashRefundedMinor)
        assertNull(r.refundAccountId)
        assertEquals(3_000L, customerRepo.getById(cId)!!.receivableMinor)
        assertEquals(StockMovementType.REFUND_RESTOCK.name, db.stockMovementDao().getByRequestId("rf-pure-ok-stk-0")!!.movementType)

        // Closed period rejects refund
        val (dayStart, dayEnd) = YangonTimeBounds.dayBounds(nowMs)
        db.closingAndMetaDao().insertClosing(
            DailyClosingEntity(
                id = "z-ref",
                zReportNo = DatabaseSupport.nextDocumentNumber(db, DatabaseSupport.SEQ_Z_REPORT, "Z"),
                periodStartEpochMs = dayStart,
                periodEndEpochMs = dayEnd + 60_000L,
                totalSalesMinor = 0L, refundsMinor = 0L, netSalesMinor = 0L,
                cogsMinor = 0L, grossProfitMinor = 0L, operatingExpensesMinor = 0L,
                netProfitMinor = 0L, expectedCashMinor = 0L, countedCashMinor = 0L,
                varianceMinor = 0L, salesCount = 0, refundCount = 0,
                snapshotJson = "{}", closedAtEpochMs = nowMs
            )
        )
        val blocked = refundRepo.processRefund(
            "rf-closed", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ONE)),
            refundAccountId = null, restockItems = true
        )
        assertTrue(blocked is NexoraResult.Failure && blocked.error is NexoraError.ValidationError)
        assertEquals(3_000L, customerRepo.getById(cId)!!.receivableMinor)
    }
}
