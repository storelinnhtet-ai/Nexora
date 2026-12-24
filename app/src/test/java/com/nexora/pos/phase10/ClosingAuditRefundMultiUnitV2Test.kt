package com.nexora.pos.phase10

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.finance.ExpenseRepository
import com.nexora.pos.core.data.finance.FinanceAccountRepository
import com.nexora.pos.core.data.finance.IncomeRepository
import com.nexora.pos.core.data.inventory.AuditCountInput
import com.nexora.pos.core.data.inventory.CatalogAndInventoryRepository
import com.nexora.pos.core.data.reports.DailyClosingRepository
import com.nexora.pos.core.data.sales.CustomerRepository
import com.nexora.pos.core.data.sales.RefundLineRequest
import com.nexora.pos.core.data.sales.RefundRepository
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.domain.model.AccountType
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import com.nexora.pos.core.domain.model.StockMovementType
import com.nexora.pos.core.domain.repository.PurchaseLineRequest
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClosingAuditRefundMultiUnitV2Test {

    private lateinit var context: Context
    private lateinit var db: NexoraDatabase
    private val seq = AtomicLong(1L)
    private val nowMs = AtomicLong(1_735_100_000_000L) // Fixed Yangon business day

    private lateinit var clock: Clock
    private lateinit var ids: IdGenerator
    private lateinit var logger: LocalRingBufferLogger
    private lateinit var accounts: FinanceAccountRepository
    private lateinit var expenses: ExpenseRepository
    private lateinit var income: IncomeRepository
    private lateinit var inventory: CatalogAndInventoryRepository
    private lateinit var customers: CustomerRepository
    private lateinit var sales: SalesRepository
    private lateinit var refunds: RefundRepository
    private lateinit var closing: DailyClosingRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase

        clock = object : Clock { override fun nowEpochMs(): Long = nowMs.get() }
        ids = object : IdGenerator { override fun nextId(): String = "op10_${seq.getAndIncrement()}" }
        logger = LocalRingBufferLogger(isDebug = true, clock = clock)

        accounts = FinanceAccountRepository(db, clock, ids, logger)
        expenses = ExpenseRepository(db, clock, ids, logger)
        income = IncomeRepository(db, clock, ids, logger)
        inventory = CatalogAndInventoryRepository(db, clock, ids, logger)
        customers = CustomerRepository(db, clock, ids, logger)
        sales = SalesRepository(db, clock, ids, logger)
        refunds = RefundRepository(db, clock, ids, logger)
        closing = DailyClosingRepository(db, clock, ids, logger)
    }

    @After
    fun tearDown() {
        if (db.isOpen) db.close()
    }

    @Test
    fun `X report is non-final, Z report locks date, prevents duplicate close, and isolates non-P&L cash flows`() = runBlocking {
        // Setup Cash = 50,000, Bank = 100,000
        val cashAcct = db.financialAccountDao().getById("acct_cash")!!
        accounts.reconcileAccount("open-cash-adj", cashAcct.id, MoneyMinor(50_000L), "Initial float")
        val bankId = (accounts.saveAccount(null, "KBZ Bank", AccountType.BANK, "1234", MoneyMinor(100_000L)) as NexoraResult.Success).value

        val catId = (inventory.saveCategory(null, "General") as NexoraResult.Success).value
        val supId = (inventory.saveSupplier(null, "Main Supplier") as NexoraResult.Success).value
        val prodId = (inventory.saveProduct(
            null, "P-01", null, "Coffee", catId, supId, "pcs",
            MoneyMinor(1000L), MoneyMinor(2000L), MoneyMinor(1800L),
            QtyMilli.ofWhole(5), QtyMilli.ofWhole(10)
        ) as NexoraResult.Success).value

        // Cash sale: 3 * 2000 = 6000 (COGS = 3000)
        val saleId = (sales.completeSale(
            "s-z-1", null, PriceTier.RETAIL,
            listOf(SaleRequestLine(prodId, "pcs", QtyMilli.ONE.value, QtyMilli.ofWhole(3), MoneyMinor(2000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            MoneyMinor.ZERO, false, RateBps(0L), false,
            listOf(SalePaymentLeg("acct_cash", MoneyMinor(6000L))),
            costingPolicy = CostingPolicy.WAC, allowNegativeStock = false
        ) as NexoraResult.Success).value
        assertNotNull(saleId)

        // Operating expense: 1500 cash
        val expCatId = expenses.categories.first().first().id
        assertTrue(expenses.recordExpense("e-z-1", expCatId, "acct_cash", "Ice", MoneyMinor(1500L)) is NexoraResult.Success)

        // Other income: 500 cash
        assertTrue(income.recordOtherIncome("inc-z-1", "acct_cash", MoneyMinor(500L), "Scrap") is NexoraResult.Success)

        // Supplier PO + payment: 10000 cash (MUST NOT count as OpEx!)
        assertTrue(
            inventory.receivePurchaseOrder(
                "po-z-1", supId,
                listOf(PurchaseLineRequest(prodId, "pcs", QtyMilli.ONE.value, QtyMilli.ofWhole(10), MoneyMinor(1000L))),
                MoneyMinor(10_000L), "acct_cash", CostingPolicy.WAC
            ) is NexoraResult.Success
        )

        // Transfer: 5000 cash -> bank (MUST NOT count as OpEx or income!)
        assertTrue(accounts.transferBetweenAccounts("tr-z-1", "acct_cash", bankId, MoneyMinor(5000L), "Deposit") is NexoraResult.Success)

        // X report must NOT insert or lock
        val x = closing.buildXReport(nowMs.get())
        assertFalse(x.isFinalZReport)
        assertEquals(0, closing.closingHistory.first().size)
        assertFalse(closing.isDateAlreadyClosed(nowMs.get()))

        // Verify exact cash breakdown & P&L isolation
        assertEquals(6000L, x.cashSalesMinor)
        assertEquals(1500L, x.cashOperatingExpensesMinor)
        assertEquals(500L, x.cashOtherIncomeMinor)
        assertEquals(10_000L, x.cashSupplierPaymentsMinor)
        assertEquals(5000L, x.cashTransfersOutMinor)
        assertEquals(50_000L, x.cashReconciliationAdjustmentMinor)
        assertEquals(40_000L, x.expectedCashMinor) // 50000 + 6000 + 500 - 1500 - 10000 - 5000
        assertEquals(105_000L, x.bankTotalMinor) // 100000 + 5000
        assertEquals(1500L, x.operatingExpensesMinor) // Supplier payment & transfer excluded!
        assertEquals(500L, x.otherIncomeMinor) // Transfer & reconciliation excluded!
        assertEquals(3000L, x.grossProfitMinor) // 6000 - 3000
        assertEquals(2000L, x.netProfitMinor) // 3000 - 1500 + 500

        // Close Z report with 500 MMK short (counted 39,500)
        val zRes = closing.closeZReport("z-req-day1", nowMs.get(), MoneyMinor(39_500L), "Short 500")
        assertTrue("Z close failed: $zRes", zRes is NexoraResult.Success)
        val zEntity = (zRes as NexoraResult.Success).value
        assertEquals(40_000L, zEntity.expectedCashMinor)
        assertEquals(39_500L, zEntity.countedCashMinor)
        assertEquals(-500L, zEntity.varianceMinor)
        assertTrue(closing.isDateAlreadyClosed(nowMs.get()))

        // Duplicate Z close on same Asia/Yangon date MUST fail
        val dupZ = closing.closeZReport("z-req-day1-second", nowMs.get(), MoneyMinor(39_500L))
        assertTrue(dupZ is NexoraResult.Failure)

        // Snapshot JSON round-trip preserves full breakdown
        val parsed = DailyClosingRepository.parseSnapshot(zEntity)
        assertNotNull(parsed)
        assertEquals(10_000L, parsed!!.cashSupplierPaymentsMinor)
        assertEquals(105_000L, parsed.bankTotalMinor)

        // Closed period blocks further mutations
        val lockedExp = expenses.recordExpense("e-after-z", expCatId, "acct_cash", "Late", MoneyMinor(100L))
        assertTrue(lockedExp is NexoraResult.Failure)
    }

    @Test
    fun `physical inventory audit commits adjustments, creates AUDIT_ADJUSTMENT history, and is idempotent`() = runBlocking {
        val catId = (inventory.saveCategory(null, "Stock") as NexoraResult.Success).value
        val p1 = (inventory.saveProduct(
            null, "A-1", null, "Sugar", catId, null, "kg",
            MoneyMinor(1000L), MoneyMinor(1500L), MoneyMinor(1400L),
            QtyMilli.ofWhole(2), QtyMilli.ofWhole(10)
        ) as NexoraResult.Success).value
        val p2 = (inventory.saveProduct(
            null, "A-2", null, "Salt", catId, null, "kg",
            MoneyMinor(500L), MoneyMinor(900L), MoneyMinor(800L),
            QtyMilli.ofWhole(2), QtyMilli.ofWhole(5)
        ) as NexoraResult.Success).value

        val counts = listOf(
            AuditCountInput(p1, QtyMilli.ofWhole(8), "2kg damaged"),
            AuditCountInput(p2, QtyMilli.ofWhole(7), "2kg extra found")
        )
        val res1 = inventory.commitAuditSession("audit-1", "Monthly Count", "Check A", counts)
        assertTrue(res1 is NexoraResult.Success)
        val sessionId = (res1 as NexoraResult.Success).value

        assertEquals(8_000L, db.productDao().getById(p1)!!.stockQtyMilli)
        assertEquals(7_000L, db.productDao().getById(p2)!!.stockQtyMilli)

        val movesP1 = db.stockMovementDao().observeForProduct(p1).first()
        assertTrue(movesP1.any { it.movementType == StockMovementType.AUDIT_ADJUSTMENT.name && it.qtyDeltaMilli == -2_000L })

        val auditItems = db.auditDao().getItemsForSession(sessionId)
        assertEquals(2, auditItems.size)

        // Idempotent retry must NOT double-adjust stock
        val res2 = inventory.commitAuditSession("audit-1", "Monthly Count", "Check A", counts)
        assertTrue(res2 is NexoraResult.Success)
        assertEquals(sessionId, (res2 as NexoraResult.Success).value)
        assertEquals(8_000L, db.productDao().getById(p1)!!.stockQtyMilli)
    }

    @Test
    fun `sequential partial refunds clamp residual tax and COGS with zero drift and prioritize credit reduction`() = runBlocking {
        val catId = (inventory.saveCategory(null, "Items") as NexoraResult.Success).value
        val prodId = (inventory.saveProduct(
            null, "R-1", null, "Tea Box", catId, null, "box",
            MoneyMinor(333L), MoneyMinor(1000L), MoneyMinor(900L),
            QtyMilli.ofWhole(1), QtyMilli.ofWhole(10)
        ) as NexoraResult.Success).value
        val custId = (customers.saveCustomer(null, "Daw Aye", allowCredit = true, creditLimit = MoneyMinor(50_000L)) as NexoraResult.Success).value

        // Sell 3 boxes @ 1000 = 3000 + 5% tax (150) = 3150; paid 2000 cash, due 1150 credit
        val saleId = (sales.completeSale(
            "s-ref-1", custId, PriceTier.RETAIL,
            listOf(SaleRequestLine(prodId, "box", QtyMilli.ONE.value, QtyMilli.ofWhole(3), MoneyMinor(1000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            MoneyMinor.ZERO, true, RateBps(500L), false,
            listOf(SalePaymentLeg("acct_cash", MoneyMinor(2000L))),
            costingPolicy = CostingPolicy.WAC, allowNegativeStock = false
        ) as NexoraResult.Success).value
        val lineId = sales.getLineItems(saleId).first().id

        // Refund 1 box -> total 1050; reduces credit due first (1150 -> 100), cash payout = 0
        val r1 = refunds.processRefund("ref-1", saleId, listOf(RefundLineRequest(lineId, QtyMilli.ofWhole(1))), "acct_cash", true, "part 1")
        assertTrue(r1 is NexoraResult.Success)
        val r1Ent = db.refundDao().getById((r1 as NexoraResult.Success).value)!!
        assertEquals(1050L, r1Ent.refundTotalMinor)
        assertEquals(1050L, r1Ent.creditReducedMinor)
        assertEquals(0L, r1Ent.cashRefundedMinor)

        // Over-refund attempt (request 3 remaining when only 2 left) MUST fail
        val over = refunds.processRefund("ref-over", saleId, listOf(RefundLineRequest(lineId, QtyMilli.ofWhole(3))), "acct_cash", true, "too many")
        assertTrue(over is NexoraResult.Failure)

        // Refund remaining 2 boxes -> total 2100; reduces remaining 100 credit, pays 2000 cash
        val r2 = refunds.processRefund("ref-2", saleId, listOf(RefundLineRequest(lineId, QtyMilli.ofWhole(2))), "acct_cash", true, "part 2")
        assertTrue(r2 is NexoraResult.Success)
        val r2Ent = db.refundDao().getById((r2 as NexoraResult.Success).value)!!
        assertEquals(2100L, r2Ent.refundTotalMinor)
        assertEquals(100L, r2Ent.creditReducedMinor)
        assertEquals(2000L, r2Ent.cashRefundedMinor)

        // Exact zero-drift totals across both refunds
        val allRefs = db.refundDao().getForSale(saleId)
        assertEquals(3150L, allRefs.sumOf { it.refundTotalMinor })
        assertEquals(150L, allRefs.sumOf { it.taxReversedMinor })
        assertEquals(999L, allRefs.sumOf { it.cogsReversalMinor })
        assertEquals("REFUNDED", db.saleDao().getById(saleId)!!.status)
        assertEquals(0L, db.customerDao().getById(custId)!!.receivableMinor)
        assertEquals(10_000L, db.productDao().getById(prodId)!!.stockQtyMilli)

        // Duplicate clientRequestId retry is idempotent
        val r2Dup = refunds.processRefund("ref-2", saleId, listOf(RefundLineRequest(lineId, QtyMilli.ofWhole(2))), "acct_cash", true, "part 2")
        assertTrue(r2Dup is NexoraResult.Success)
        assertEquals(r2Ent.id, (r2Dup as NexoraResult.Success).value)
    }

    @Test
    fun `multi-unit PO and POS sale convert exact base units and reject invalid factors`() = runBlocking {
        val catId = (inventory.saveCategory(null, "Eggs") as NexoraResult.Success).value
        val supId = (inventory.saveSupplier(null, "Farm") as NexoraResult.Success).value
        val prodId = (inventory.saveProduct(
            null, "EGG-1", null, "Egg", catId, supId, "pcs",
            MoneyMinor(100L), MoneyMinor(200L), MoneyMinor(180L),
            QtyMilli.ofWhole(10), QtyMilli.ZERO
        ) as NexoraResult.Success).value

        // Invalid unit factor (0) rejected
        assertTrue(inventory.saveProductUnit(null, prodId, "Bad", 0L, MoneyMinor(100L), MoneyMinor(100L)) is NexoraResult.Failure)

        // Add Dozen = 12 pcs
        assertTrue(inventory.saveProductUnit(null, prodId, "Dozen", 12_000L, MoneyMinor(2200L), MoneyMinor(2000L)) is NexoraResult.Success)

        // Receive PO: 2 Box (24x) = 48 base pcs
        assertTrue(
            inventory.receivePurchaseOrder(
                "po-mu-1", supId,
                listOf(PurchaseLineRequest(prodId, "Box", 24_000L, QtyMilli.ofWhole(2), MoneyMinor(2400L))),
                MoneyMinor.ZERO, null, CostingPolicy.WAC
            ) is NexoraResult.Success
        )
        assertEquals(48_000L, db.productDao().getById(prodId)!!.stockQtyMilli)

        // Sell 1 Dozen (12x) = -12 base pcs -> 36 remaining
        assertTrue(
            sales.completeSale(
                "s-mu-1", null, PriceTier.RETAIL,
                listOf(SaleRequestLine(prodId, "Dozen", 12_000L, QtyMilli.ofWhole(1), MoneyMinor(2200L), MoneyMinor.ZERO, PriceTier.RETAIL)),
                MoneyMinor.ZERO, false, RateBps(0L), false,
                listOf(SalePaymentLeg("acct_cash", MoneyMinor(2200L))),
                costingPolicy = CostingPolicy.WAC, allowNegativeStock = false
            ) is NexoraResult.Success
        )
        assertEquals(36_000L, db.productDao().getById(prodId)!!.stockQtyMilli)
    }

    @Test
    fun `expense edit delta, expense cancel reversal, and FIFO supplier payment preserve ledger invariants`() = runBlocking {
        accounts.reconcileAccount("seed-cash", "acct_cash", MoneyMinor(100_000L), "Seed")
        val expCatId = expenses.categories.first().first().id

        // Record expense 5000 -> edit to 8000 -> cancel -> net OpEx = 0, cash = 100,000
        val expId = (expenses.recordExpense("exp-1", expCatId, "acct_cash", "Electric", MoneyMinor(5000L)) as NexoraResult.Success).value
        assertEquals(95_000L, db.financialAccountDao().getById("acct_cash")!!.currentBalanceMinor)

        assertTrue(expenses.editExpense("exp-edit-1", expId, expCatId, "Electric Bill", MoneyMinor(8000L)) is NexoraResult.Success)
        assertEquals(92_000L, db.financialAccountDao().getById("acct_cash")!!.currentBalanceMinor)

        assertTrue(expenses.cancelExpense("exp-cancel-1", expId, "Entered twice") is NexoraResult.Success)
        assertTrue(expenses.isExpenseCancelled(expId))
        assertEquals(100_000L, db.financialAccountDao().getById("acct_cash")!!.currentBalanceMinor)
        assertEquals(0L, expenses.sumNetOperatingExpenses(0L, Long.MAX_VALUE))

        // FIFO Supplier payment across 2 POs (PO1: 10,000 due, PO2: 20,000 due) -> pay 15,000
        val catId = (inventory.saveCategory(null, "Goods") as NexoraResult.Success).value
        val supId = (inventory.saveSupplier(null, "WholeSup") as NexoraResult.Success).value
        val prodId = (inventory.saveProduct(null, "G-1", null, "Oil", catId, supId, "btl", MoneyMinor(1000L), MoneyMinor(1500L), MoneyMinor(1300L), QtyMilli.ofWhole(1), QtyMilli.ZERO) as NexoraResult.Success).value

        val po1 = (inventory.receivePurchaseOrder("po-f1", supId, listOf(PurchaseLineRequest(prodId, "btl", 1000L, QtyMilli.ofWhole(10), MoneyMinor(1000L))), MoneyMinor.ZERO, null, CostingPolicy.WAC) as NexoraResult.Success).value
        nowMs.addAndGet(1000L)
        val po2 = (inventory.receivePurchaseOrder("po-f2", supId, listOf(PurchaseLineRequest(prodId, "btl", 1000L, QtyMilli.ofWhole(20), MoneyMinor(1000L))), MoneyMinor.ZERO, null, CostingPolicy.WAC) as NexoraResult.Success).value
        assertEquals(30_000L, db.supplierDao().getById(supId)!!.payableMinor)

        val payRes = inventory.paySupplier("spay-1", supId, "acct_cash", MoneyMinor(15_000L), "FIFO pay")
        assertTrue("paySupplier failed: $payRes", payRes is NexoraResult.Success)
        assertEquals(15_000L, db.supplierDao().getById(supId)!!.payableMinor)
        assertEquals(85_000L, db.financialAccountDao().getById("acct_cash")!!.currentBalanceMinor)
        assertEquals(0L, expenses.sumNetOperatingExpenses(0L, Long.MAX_VALUE)) // Strictly NOT OpEx

        val openAfter = db.purchaseOrderDao().observeAll().first().associateBy { it.id }
        assertEquals("PAID", openAfter[po1]!!.status)
        assertEquals(0L, openAfter[po1]!!.dueMinor)
        assertEquals("PARTIAL", openAfter[po2]!!.status)
        assertEquals(15_000L, openAfter[po2]!!.dueMinor)
        assertTrue(accounts.verifyAllAccountBalances().all { it.balanced })
    }
}
