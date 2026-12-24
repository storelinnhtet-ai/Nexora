package com.nexora.pos.core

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
import com.nexora.pos.core.data.inventory.CatalogAndInventoryRepository
import com.nexora.pos.core.data.reports.DailySalesReportRepository
import com.nexora.pos.core.data.sales.CustomerRepository
import com.nexora.pos.core.data.sales.RefundLineRequest
import com.nexora.pos.core.data.sales.RefundRepository
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.YangonTimeBounds
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import com.nexora.pos.core.domain.repository.PurchaseLineRequest
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class ReportsAndProfitV2Test {

    private lateinit var db: NexoraDatabase
    private lateinit var inventoryRepo: CatalogAndInventoryRepository
    private lateinit var customerRepo: CustomerRepository
    private lateinit var salesRepo: SalesRepository
    private lateinit var refundRepo: RefundRepository
    private lateinit var accountRepo: FinanceAccountRepository
    private lateinit var incomeRepo: IncomeRepository
    private lateinit var expenseRepo: ExpenseRepository
    private lateinit var reportRepo: DailySalesReportRepository
    private var nextSeq = 1
    private var currentNowMs = yangonEpoch(2026, Calendar.MARCH, 15, 10, 0, 0, 0)

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase

        val clock = object : Clock { override fun nowEpochMs(): Long = currentNowMs }
        val ids = object : IdGenerator { override fun nextId(): String = "rp_${nextSeq++}" }
        val logger = LocalRingBufferLogger(isDebug = true, clock = clock)
        inventoryRepo = CatalogAndInventoryRepository(db, clock, ids, logger)
        customerRepo = CustomerRepository(db, clock, ids, logger)
        salesRepo = SalesRepository(db, clock, ids, logger)
        refundRepo = RefundRepository(db, clock, ids, logger)
        accountRepo = FinanceAccountRepository(db, clock, ids, logger)
        incomeRepo = IncomeRepository(db, clock, ids, logger)
        expenseRepo = ExpenseRepository(db, clock, ids, logger)
        reportRepo = DailySalesReportRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun yangonEpoch(
        year: Int,
        monthZeroBased: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
        ms: Int = 0
    ): Long = Calendar.getInstance(TimeZone.getTimeZone("Asia/Yangon")).apply {
        set(year, monthZeroBased, day, hour, minute, second)
        set(Calendar.MILLISECOND, ms)
    }.timeInMillis

    @Test
    fun `daily profit report reconciles discounts, tax, restocked and non-restocked refunds, OpEx, income, and isolates non-P&L flows`() = runBlocking {
        // Seed Cash float via Other Income = 100,000
        incomeRepo.recordOtherIncome("p6-inc", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(100_000L), "Carton sale")

        // Supplier PO (paid 40,000 Cash) + Supplier Return (refund 4,000 Cash) -> MUST NOT affect Profit!
        val catId = (inventoryRepo.saveCategory(null, "Kitchen") as NexoraResult.Success).value
        val supId = (inventoryRepo.saveSupplier(null, "Golden Plastics") as NexoraResult.Success).value
        val prodId = (inventoryRepo.saveProduct(
            null, "P6-1", null, "Steel Pot", catId, supId, "pcs",
            MoneyMinor(1_000L), MoneyMinor(2_000L), MoneyMinor(1_800L), QtyMilli.ofWhole(5),
            openingStock = QtyMilli.ZERO
        ) as NexoraResult.Success).value

        inventoryRepo.receivePurchaseOrder(
            "p6-po", supId,
            listOf(PurchaseLineRequest(prodId, "pcs", 1_000L, QtyMilli.ofWhole(40), MoneyMinor(1_000L))),
            paidNow = MoneyMinor(40_000L),
            paymentAccountId = NexoraDatabase.ACCOUNT_CASH_ID,
            costingPolicy = CostingPolicy.WAC
        )
        inventoryRepo.returnGoodsToSupplier(
            "p6-sret", supId, prodId, QtyMilli.ofWhole(4), MoneyMinor(1_000L),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, reason = "Dent"
        )

        // Sale 1: 10 pcs @ 2,000, line disc 1,000, order disc 1,000 -> subtotal 19,000, net 18,000
        // 5% exclusive tax = 900 -> total 18,900; COGS = 10,000
        // Paid: Cash 8,900 + KBZPay 5,000 + Credit 5,000
        val custId = (customerRepo.saveCustomer(null, "U Hla", allowCredit = true) as NexoraResult.Success).value
        val saleId = (salesRepo.completeSale(
            "p6-sale-1", custId, PriceTier.RETAIL,
            listOf(SaleRequestLine(prodId, "pcs", 1_000L, QtyMilli.ofWhole(10), MoneyMinor(2_000L), MoneyMinor(1_000L), PriceTier.RETAIL)),
            orderDiscount = MoneyMinor(1_000L),
            taxEnabled = true,
            taxRate = RateBps.fromWholePercent(5L),
            taxInclusive = false,
            paymentLegs = listOf(
                SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(8_900L)),
                SalePaymentLeg(NexoraDatabase.ACCOUNT_KBZ_ID, MoneyMinor(5_000L))
            )
        ) as NexoraResult.Success).value
        val lineItem = salesRepo.getLineItems(saleId).single()

        // Customer credit payment later: 2,000 Cash -> MUST NOT double-count as new sales!
        customerRepo.recordCustomerPayment("p6-cpay", custId, NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(2_000L))

        // Partial Refund 1 (restock = true): 2 pcs -> refundAmount = 3,780, taxReversed = 180, cogsReversed = 2,000
        // (Credit reduced 3,000, Cash payout 780)
        refundRepo.processRefund(
            "p6-ref-restock", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ofWhole(2))),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, restockItems = true, reason = "Return"
        )

        // Partial Refund 2 (restock = false): 1 pc -> refundAmount = 1,890, taxReversed = 90, cogsReversed = 0
        // (Cash payout 1,890; COGS NOT reversed because damaged!)
        refundRepo.processRefund(
            "p6-ref-dmg", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ONE)),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, restockItems = false, reason = "Damaged"
        )

        // Legitimate OpEx: 3,000 Cash
        expenseRepo.recordExpense("p6-exp", "exp_utilities", NexoraDatabase.ACCOUNT_CASH_ID, "Electric", MoneyMinor(3_000L))

        // Transfer (5,000 Cash -> WavePay) & Reconciliation (-1,000) -> MUST NOT affect Profit!
        accountRepo.transferBetweenAccounts("p6-tr", NexoraDatabase.ACCOUNT_CASH_ID, NexoraDatabase.ACCOUNT_WAVE_ID, MoneyMinor(5_000L))
        val cashBal = accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor
        accountRepo.reconcileAccount("p6-rec", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(cashBal - 1_000L))

        val r = reportRepo.buildDailyReport(currentNowMs)
        assertEquals(1, r.transactionCount)
        assertEquals(2, r.refundCount)
        assertEquals(20_000L, r.grossBeforeLineDiscountsMinor)
        assertEquals(1_000L, r.lineDiscountsMinor)
        assertEquals(19_000L, r.grossSalesMinor)
        assertEquals(1_000L, r.orderDiscountsMinor)
        assertEquals(18_900L, r.salesTotalMinor)
        assertEquals(900L, r.taxCollectedMinor)
        assertEquals(270L, r.taxReversedMinor)
        assertEquals(630L, r.netTaxMinor)
        assertEquals(5_670L, r.refundsMinor) // 3,780 + 1,890
        assertEquals(13_230L, r.netSalesMinor) // 18,900 - 5,670
        assertEquals(10_000L, r.grossCogsMinor)
        assertEquals(2_000L, r.cogsReversalMinor) // ONLY restocked refund reversed COGS!
        assertEquals(8_000L, r.netCogsMinor)
        assertEquals(5_230L, r.grossProfitMinor) // 13,230 - 8,000
        assertEquals(3_000L, r.operatingExpensesMinor) // PO payment & refund payouts excluded!
        assertEquals(100_000L, r.otherIncomeMinor) // supplier return refund, transfer, rec excluded!
        assertEquals(102_230L, r.netProfitMinor) // 5,230 - 3,000 + 100,000

        // Payment breakdown distinct from profit:
        assertEquals(10_900L, r.cashReceivedMinor) // 8,900 checkout + 2,000 credit payment
        assertEquals(5_000L, r.accountPaymentsMinor) // KBZPay checkout
        assertEquals(5_000L, r.creditSalesIssuedMinor) // 18,900 - (8,900 + 5,000)
    }

    @Test
    fun `Asia Yangon midnight, week, month, year, and custom range boundaries assign transactions accurately`() = runBlocking {
        val catId = (inventoryRepo.saveCategory(null, "Time") as NexoraResult.Success).value
        val prodId = (inventoryRepo.saveProduct(
            null, "TM-1", null, "Clock Item", catId, null, "pcs",
            MoneyMinor(100L), MoneyMinor(1_000L), MoneyMinor(900L), QtyMilli.ofWhole(1),
            openingStock = QtyMilli.ofWhole(50)
        ) as NexoraResult.Success).value

        suspend fun sellAt(reqId: String, ts: Long) {
            currentNowMs = ts
            assertTrue(
                salesRepo.completeSale(
                    reqId, null, PriceTier.RETAIL,
                    listOf(SaleRequestLine(prodId, "pcs", 1_000L, QtyMilli.ONE, MoneyMinor(1_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
                    paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(1_000L)))
                ) is NexoraResult.Success
            )
        }

        // Dec 31, 2025 23:59:59.999 MMT (which is 17:29:59.999 UTC)
        val dec31LateMmt = yangonEpoch(2025, Calendar.DECEMBER, 31, 23, 59, 59, 999)
        // Jan 1, 2026 00:00:00.000 MMT (which is Dec 31, 2025 17:30:00.000 UTC — a UTC bug would misplace this!)
        val jan1MidnightMmt = yangonEpoch(2026, Calendar.JANUARY, 1, 0, 0, 0, 0)
        // Jan 1, 2026 02:00:00.000 MMT (still Dec 31 in UTC!)
        val jan1EarlyMmt = yangonEpoch(2026, Calendar.JANUARY, 1, 2, 0, 0, 0)
        // Feb 15, 2026 12:00:00 MMT
        val feb15Mmt = yangonEpoch(2026, Calendar.FEBRUARY, 15, 12, 0, 0, 0)

        sellAt("tm-dec31", dec31LateMmt)
        sellAt("tm-jan1-0", jan1MidnightMmt)
        sellAt("tm-jan1-2", jan1EarlyMmt)
        sellAt("tm-feb15", feb15Mmt)

        assertEquals(1, reportRepo.buildDailyReport(dec31LateMmt).transactionCount)
        assertEquals(2, reportRepo.buildDailyReport(jan1MidnightMmt).transactionCount)
        assertEquals(1, reportRepo.buildMonthlyReport(dec31LateMmt).transactionCount)
        assertEquals(2, reportRepo.buildMonthlyReport(jan1EarlyMmt).transactionCount)
        assertEquals(1, reportRepo.buildMonthlyReport(feb15Mmt).transactionCount)
        assertEquals(1, reportRepo.buildYearlyReport(dec31LateMmt).transactionCount)
        assertEquals(3, reportRepo.buildYearlyReport(feb15Mmt).transactionCount)

        // Week containing Jan 1, 2026 (Thu) runs Mon Dec 29 2025 -> Sun Jan 4 2026
        assertEquals(3, reportRepo.buildWeeklyReport(jan1MidnightMmt).transactionCount)

        // Custom range: Jan 1 -> Feb 15 = 3 sales
        assertEquals(3, reportRepo.buildCustomRangeReport(jan1EarlyMmt, feb15Mmt).transactionCount)

        // Empty period returns all zeros cleanly
        val emptyYear = reportRepo.buildYearlyReport(yangonEpoch(2024, Calendar.JUNE, 1, 12, 0, 0))
        assertEquals(0, emptyYear.transactionCount)
        assertEquals(0L, emptyYear.netSalesMinor)
        assertEquals(0L, emptyYear.netProfitMinor)

        // Sanity check YangonTimeBounds dayBounds spans exact 24h (86,400,000 ms - 1)
        val (ds, de) = YangonTimeBounds.dayBounds(jan1EarlyMmt)
        assertEquals(86_399_999L, de - ds)
    }
}
