package com.nexora.pos.core

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.CreditViolationReason
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.inventory.CatalogAndInventoryRepository
import com.nexora.pos.core.data.sales.CustomerRepository
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.DatabaseSupport
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.YangonTimeBounds
import com.nexora.pos.core.database.entity.DailyClosingEntity
import com.nexora.pos.core.domain.model.AccountType
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import com.nexora.pos.core.domain.model.SaleStatus
import com.nexora.pos.core.domain.model.StockMovementType
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class SalesRepositoryV2Test {

    private lateinit var db: NexoraDatabase
    private lateinit var inventoryRepo: CatalogAndInventoryRepository
    private lateinit var customerRepo: CustomerRepository
    private lateinit var salesRepo: SalesRepository
    private val nextSeq = AtomicLong(1L)
    private val nowMs = AtomicLong(1_735_000_000_000L)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase

        val clock = object : Clock { override fun nowEpochMs(): Long = nowMs.getAndIncrement() }
        val ids = object : IdGenerator { override fun nextId(): String = "id_${nextSeq.getAndIncrement()}" }
        val logger = LocalRingBufferLogger(isDebug = true, clock = clock)
        inventoryRepo = CatalogAndInventoryRepository(db, clock, ids, logger)
        customerRepo = CustomerRepository(db, clock, ids, logger)
        salesRepo = SalesRepository(db, clock, ids, logger)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun createAccount(name: String, type: AccountType): String {
        val id = "acct-${UUID.randomUUID()}"
        db.financialAccountDao().insert(
            com.nexora.pos.core.database.entity.FinancialAccountEntity(
                id = id,
                name = name,
                type = type.name,
                createdAtEpochMs = nowMs.get(),
                updatedAtEpochMs = nowMs.get()
            )
        )
        return id
    }

    @Test
    fun `multi-product checkout with mixed units, discounts, tax, split tender, cash change, and immutable snapshots`() = runBlocking {
        val catId = (inventoryRepo.saveCategory(null, "Kitchen") as NexoraResult.Success).value
        val bowlId = (inventoryRepo.saveProduct(
            null, "BWL-1", "8850001", "Steel Bowl", catId, null, "pcs",
            MoneyMinor(800L), MoneyMinor(1_500L), MoneyMinor(1_200L), QtyMilli.ofWhole(5),
            openingStock = QtyMilli.ofWhole(50)
        ) as NexoraResult.Success).value
        val plateId = (inventoryRepo.saveProduct(
            null, "PLT-1", "8850002", "Melamine Plate", catId, null, "pcs",
            MoneyMinor(300L), MoneyMinor(600L), MoneyMinor(500L), QtyMilli.ofWhole(10),
            openingStock = QtyMilli.ofWhole(30)
        ) as NexoraResult.Success).value
        val kbzId = createAccount("KBZPay Counter", AccountType.KBZ_PAY)

        // Bowl: 1 dozen (12_000 factor) @ 14,400, line disc 400 -> 14,000 (COGS = 12 * 800 = 9,600)
        // Plate: 5 pcs @ 600, line disc 0 -> 3,000 (COGS = 5 * 300 = 1,500)
        // Subtotal = 17,000; order disc = 1,000 -> net = 16,000; tax 5% exclusive = 800 -> grand = 16,800
        // Split tender: Cash 10,000 (tendered 15,000 -> change 5,000) + KBZPay 6,800
        val saleId = (salesRepo.completeSale(
            clientRequestId = "  pos-sale-1  ",
            customerId = null,
            priceTier = PriceTier.RETAIL,
            lines = listOf(
                SaleRequestLine(bowlId, "dozen", 12_000L, QtyMilli.ONE, MoneyMinor(14_400L), MoneyMinor(400L), PriceTier.WHOLESALE),
                SaleRequestLine(plateId, "pcs", 1_000L, QtyMilli.ofWhole(5), MoneyMinor(600L), MoneyMinor.ZERO, PriceTier.RETAIL)
            ),
            orderDiscount = MoneyMinor(1_000L),
            taxEnabled = true,
            taxRate = RateBps.fromWholePercent(5L),
            taxInclusive = false,
            paymentLegs = listOf(
                SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(10_000L)),
                SalePaymentLeg(kbzId, MoneyMinor(6_800L))
            ),
            cashTendered = MoneyMinor(15_000L),
            costingPolicy = CostingPolicy.WAC,
            note = "Counter checkout"
        ) as NexoraResult.Success).value

        // Idempotent retry returns same saleId
        val retryId = (salesRepo.completeSale(
            clientRequestId = "pos-sale-1",
            customerId = null,
            priceTier = PriceTier.RETAIL,
            lines = listOf(
                SaleRequestLine(bowlId, "dozen", 12_000L, QtyMilli.ONE, MoneyMinor(14_400L), MoneyMinor(400L), PriceTier.WHOLESALE)
            ),
            paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(14_000L)))
        ) as NexoraResult.Success).value
        assertEquals(saleId, retryId)

        val sale = salesRepo.getSaleById(saleId)!!
        assertEquals(17_000L, sale.subtotalMinor)
        assertEquals(1_000L, sale.orderDiscountMinor)
        assertEquals(800L, sale.taxMinor)
        assertEquals(16_800L, sale.totalMinor)
        assertEquals(16_800L, sale.paidMinor)
        assertEquals(0L, sale.dueMinor)
        assertEquals(0L, sale.creditReducedByRefundMinor)
        assertEquals(15_000L, sale.cashTenderedMinor)
        assertEquals(5_000L, sale.changeMinor)
        assertEquals(11_100L, sale.totalCogsSnapshotMinor)
        assertEquals(SaleStatus.COMPLETED.name, sale.status)

        // Exact line allocation invariants
        val lines = salesRepo.getLineItems(saleId)
        assertEquals(2, lines.size)
        assertEquals(1_000L, lines.sumOf { it.allocatedOrderDiscountMinor })
        assertEquals(800L, lines.sumOf { it.lineTaxMinor })
        assertEquals(16_800L, lines.sumOf { it.lineTotalMinor })
        assertEquals(11_100L, lines.sumOf { it.lineCogsSnapshotMinor })

        // Stock deducted in base units
        assertEquals(38_000L, db.productDao().getById(bowlId)!!.stockQtyMilli)
        assertEquals(25_000L, db.productDao().getById(plateId)!!.stockQtyMilli)
        assertEquals(10_000L, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
        assertEquals(6_800L, db.financialAccountDao().getById(kbzId)!!.currentBalanceMinor)

        // Mutate product name, price, and cost AFTER sale -> saved snapshots remain immutable
        inventoryRepo.saveProduct(
            bowlId, "BWL-1", "8850001", "Renamed Bowl", catId, null, "pcs",
            MoneyMinor(999L), MoneyMinor(2_500L), MoneyMinor(2_000L), QtyMilli.ofWhole(5)
        )
        val savedBowlLine = salesRepo.getLineItems(saleId).first { it.productId == bowlId }
        assertEquals("Steel Bowl", savedBowlLine.nameSnapshot)
        assertEquals(14_400L, savedBowlLine.unitPriceSnapshotMinor)
        assertEquals(800L, savedBowlLine.unitCostSnapshotMinor)
        assertEquals(PriceTier.WHOLESALE.name, savedBowlLine.priceTier)
    }

    @Test
    fun `credit sale enforces allowCredit and creditLimitMinor and duplicate lines cannot oversell`() = runBlocking {
        val catId = (inventoryRepo.saveCategory(null, "Storage") as NexoraResult.Success).value
        val boxId = (inventoryRepo.saveProduct(
            null, "BOX-1", null, "Storage Box", catId, null, "pcs",
            MoneyMinor(1_000L), MoneyMinor(2_000L), MoneyMinor(1_800L), QtyMilli.ofWhole(2),
            openingStock = QtyMilli.ofWhole(10)
        ) as NexoraResult.Success).value

        // Anonymous credit sale blocked
        val anonCredit = salesRepo.completeSale(
            "cred-anon", null, PriceTier.RETAIL,
            listOf(SaleRequestLine(boxId, "pcs", 1_000L, QtyMilli.ofWhole(1), MoneyMinor(2_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            paymentLegs = emptyList()
        )
        assertTrue(
            anonCredit is NexoraResult.Failure &&
                anonCredit.error == NexoraError.CreditPolicyViolation(CreditViolationReason.CUSTOMER_REQUIRED)
        )

        // Customer with allowCredit = false blocked
        val noCreditCust = (customerRepo.saveCustomer(null, "No Credit", allowCredit = false) as NexoraResult.Success).value
        val blockedNoCredit = salesRepo.completeSale(
            "cred-off", noCreditCust, PriceTier.RETAIL,
            listOf(SaleRequestLine(boxId, "pcs", 1_000L, QtyMilli.ofWhole(1), MoneyMinor(2_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            paymentLegs = emptyList()
        )
        assertTrue(blockedNoCredit is NexoraResult.Failure && blockedNoCredit.error is NexoraError.CreditPolicyViolation)

        // Customer with creditLimit = 5,000 blocked when due = 6,000
        val limitCust = (customerRepo.saveCustomer(null, "Limit Cust", allowCredit = true, creditLimit = MoneyMinor(5_000L)) as NexoraResult.Success).value
        val overLimit = salesRepo.completeSale(
            "cred-over", limitCust, PriceTier.RETAIL,
            listOf(SaleRequestLine(boxId, "pcs", 1_000L, QtyMilli.ofWhole(3), MoneyMinor(2_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            paymentLegs = emptyList()
        )
        assertTrue(
            overLimit is NexoraResult.Failure &&
                overLimit.error == NexoraError.CreditPolicyViolation(CreditViolationReason.LIMIT_EXCEEDED)
        )

        // Duplicate product lines summing to 12 > 10 stock MUST fail and leave stock at 10
        val dupOversell = salesRepo.completeSale(
            "dup-oversell", limitCust, PriceTier.RETAIL,
            listOf(
                SaleRequestLine(boxId, "pcs", 1_000L, QtyMilli.ofWhole(6), MoneyMinor(2_000L), MoneyMinor.ZERO, PriceTier.RETAIL),
                SaleRequestLine(boxId, "pcs", 1_000L, QtyMilli.ofWhole(6), MoneyMinor(2_000L), MoneyMinor.ZERO, PriceTier.RETAIL)
            ),
            paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(24_000L)))
        )
        assertTrue(dupOversell is NexoraResult.Failure && dupOversell.error is NexoraError.InsufficientStock)
        assertEquals(10_000L, db.productDao().getById(boxId)!!.stockQtyMilli)

        // Valid partial-credit sale: total 6,000, paid 2,000, due 4,000 (within 5,000 limit)
        assertTrue(
            salesRepo.completeSale(
                "cred-ok", limitCust, PriceTier.RETAIL,
                listOf(SaleRequestLine(boxId, "pcs", 1_000L, QtyMilli.ofWhole(3), MoneyMinor(2_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
                paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(2_000L)))
            ) is NexoraResult.Success
        )
        assertEquals(4_000L, customerRepo.getById(limitCust)!!.receivableMinor)
        assertEquals(7_000L, db.productDao().getById(boxId)!!.stockQtyMilli)
    }

    @Test
    fun `concurrent checkouts serialize safely and prevent overselling`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbFile = context.getDatabasePath("nexora_concurrent_sale_test.db")
        dbFile.delete()

        val fileDb = Room.databaseBuilder(context, NexoraDatabase::class.java, dbFile.name)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .build()
        try {
            val clock = object : Clock { override fun nowEpochMs(): Long = nowMs.getAndIncrement() }
            val ids = object : IdGenerator { override fun nextId(): String = "c_${nextSeq.getAndIncrement()}" }
            val logger = LocalRingBufferLogger(isDebug = false, clock = clock)
            val inv = CatalogAndInventoryRepository(fileDb, clock, ids, logger)
            val sales = SalesRepository(fileDb, clock, ids, logger)

            val catId = (inv.saveCategory(null, "Concurrent") as NexoraResult.Success).value
            val itemId = (inv.saveProduct(
                null, "CONC-1", null, "Limited Flask", catId, null, "pcs",
                MoneyMinor(500L), MoneyMinor(1_000L), MoneyMinor(900L), QtyMilli.ofWhole(1),
                openingStock = QtyMilli.ofWhole(10)
            ) as NexoraResult.Success).value

            // Launch 2 concurrent checkouts each attempting to buy 6 units from 10 available
            val results = listOf(
                async(Dispatchers.IO) {
                    sales.completeSale(
                        "conc-req-1", null, PriceTier.RETAIL,
                        listOf(SaleRequestLine(itemId, "pcs", 1_000L, QtyMilli.ofWhole(6), MoneyMinor(1_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
                        paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(6_000L))),
                        allowNegativeStock = false
                    )
                },
                async(Dispatchers.IO) {
                    sales.completeSale(
                        "conc-req-2", null, PriceTier.RETAIL,
                        listOf(SaleRequestLine(itemId, "pcs", 1_000L, QtyMilli.ofWhole(6), MoneyMinor(1_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
                        paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(6_000L))),
                        allowNegativeStock = false
                    )
                }
            ).awaitAll()

            val successes = results.count { it is NexoraResult.Success }
            val stockFailures = results.count { it is NexoraResult.Failure && it.error is NexoraError.InsufficientStock }
            assertEquals("Exactly one concurrent checkout must succeed", 1, successes)
            assertEquals("Exactly one concurrent checkout must fail with InsufficientStock", 1, stockFailures)
            assertEquals(4_000L, fileDb.productDao().getById(itemId)!!.stockQtyMilli)
            assertEquals(-6_000L, fileDb.stockMovementDao().sumDeltaForProduct(itemId) - 10_000L)
            assertEquals(StockMovementType.SALE_OUT.name, "SALE_OUT")
        } finally {
            fileDb.close()
            dbFile.delete()
        }
    }

    @Test
    fun `closed period rejects new sale without modifying stock or accounts`() = runBlocking {
        val catId = (inventoryRepo.saveCategory(null, "Closed") as NexoraResult.Success).value
        val itemId = (inventoryRepo.saveProduct(
            null, "CL-1", null, "Kettle", catId, null, "pcs",
            MoneyMinor(2_000L), MoneyMinor(3_000L), MoneyMinor(2_700L), QtyMilli.ofWhole(1),
            openingStock = QtyMilli.ofWhole(5)
        ) as NexoraResult.Success).value

        val (dayStart, dayEnd) = YangonTimeBounds.dayBounds(nowMs.get())
        db.closingAndMetaDao().insertClosing(
            DailyClosingEntity(
                id = "z-closed",
                zReportNo = DatabaseSupport.nextDocumentNumber(db, DatabaseSupport.SEQ_Z_REPORT, "Z"),
                periodStartEpochMs = dayStart,
                periodEndEpochMs = dayEnd + 60_000L,
                totalSalesMinor = 0L, refundsMinor = 0L, netSalesMinor = 0L,
                cogsMinor = 0L, grossProfitMinor = 0L, operatingExpensesMinor = 0L,
                netProfitMinor = 0L, expectedCashMinor = 0L, countedCashMinor = 0L,
                varianceMinor = 0L, salesCount = 0, refundCount = 0,
                snapshotJson = "{}", closedAtEpochMs = nowMs.get()
            )
        )

        val res = salesRepo.completeSale(
            "sale-closed", null, PriceTier.RETAIL,
            listOf(SaleRequestLine(itemId, "pcs", 1_000L, QtyMilli.ONE, MoneyMinor(3_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(3_000L)))
        )
        assertTrue(res is NexoraResult.Failure && res.error is NexoraError.ValidationError)
        assertEquals(5_000L, db.productDao().getById(itemId)!!.stockQtyMilli)
        assertEquals(0L, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
    }
}
