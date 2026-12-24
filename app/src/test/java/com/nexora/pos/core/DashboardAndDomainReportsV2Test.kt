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
import com.nexora.pos.core.data.reports.DashboardRepository
import com.nexora.pos.core.data.sales.CustomerRepository
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.domain.model.AccountType
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.StockMovementType
import com.nexora.pos.core.domain.repository.PurchaseLineRequest
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class DashboardAndDomainReportsV2Test {

    private lateinit var db: NexoraDatabase
    private lateinit var inventoryRepo: CatalogAndInventoryRepository
    private lateinit var customerRepo: CustomerRepository
    private lateinit var salesRepo: SalesRepository
    private lateinit var accountRepo: FinanceAccountRepository
    private lateinit var incomeRepo: IncomeRepository
    private lateinit var expenseRepo: ExpenseRepository
    private lateinit var reportRepo: DailySalesReportRepository
    private lateinit var dashboardRepo: DashboardRepository
    private var nextSeq = 1
    private var nowMs = 1_735_700_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase

        val clock = object : Clock { override fun nowEpochMs(): Long = nowMs++ }
        val ids = object : IdGenerator { override fun nextId(): String = "dr_${nextSeq++}" }
        val logger = LocalRingBufferLogger(isDebug = true, clock = clock)
        inventoryRepo = CatalogAndInventoryRepository(db, clock, ids, logger)
        customerRepo = CustomerRepository(db, clock, ids, logger)
        salesRepo = SalesRepository(db, clock, ids, logger)
        accountRepo = FinanceAccountRepository(db, clock, ids, logger)
        incomeRepo = IncomeRepository(db, clock, ids, logger)
        expenseRepo = ExpenseRepository(db, clock, ids, logger)
        reportRepo = DailySalesReportRepository(db)
        dashboardRepo = DashboardRepository(db, clock, reportRepo)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `dashboard and domain reports reconcile inventory valuation, mixed units, customer FIFO, supplier payable, and multi-account balances`() = runBlocking {
        val startMs = nowMs - 10L
        val catId = (inventoryRepo.saveCategory(null, "Household") as NexoraResult.Success).value
        val supId = (inventoryRepo.saveSupplier(null, "Apex Plastics") as NexoraResult.Success).value

        // Product A: 10 pcs @ WAC 1,000 (low stock: threshold 10)
        val prodA = (inventoryRepo.saveProduct(
            null, "DR-A", null, "Bowl", catId, supId, "pcs",
            MoneyMinor(1_000L), MoneyMinor(2_000L), MoneyMinor(1_800L), QtyMilli.ofWhole(10),
            openingStock = QtyMilli.ZERO
        ) as NexoraResult.Success).value
        inventoryRepo.saveProductUnit(null, prodA, "dozen", 12_000L, MoneyMinor(21_000L), MoneyMinor(19_000L))

        // Product B: 0 pcs (out of stock!)
        val prodB = (inventoryRepo.saveProduct(
            null, "DR-B", null, "Spoon", catId, supId, "pcs",
            MoneyMinor(200L), MoneyMinor(500L), MoneyMinor(450L), QtyMilli.ofWhole(5),
            openingStock = QtyMilli.ZERO
        ) as NexoraResult.Success).value

        // Receive PO for Product A: 1 dozen (12 pcs) @ 12,000 -> paid 4,000, due 8,000
        incomeRepo.recordOtherIncome("dr-float", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(20_000L), "Opening float")
        inventoryRepo.receivePurchaseOrder(
            "dr-po-1", supId,
            listOf(PurchaseLineRequest(prodA, "dozen", 12_000L, QtyMilli.ONE, MoneyMinor(12_000L))),
            paidNow = MoneyMinor(4_000L),
            paymentAccountId = NexoraDatabase.ACCOUNT_CASH_ID,
            costingPolicy = CostingPolicy.WAC
        )
        // Return 2 pcs to supplier (2,000 reduces PO due from 8,000 -> 6,000)
        inventoryRepo.returnGoodsToSupplier(
            "dr-sret", supId, prodA, QtyMilli.ofWhole(2), MoneyMinor(1_000L),
            refundAccountId = null, reason = "Broken"
        )
        // Damaged write-off: 1 pc -> stock = 9 pcs (low stock <= 10!)
        inventoryRepo.recordStockMovement(
            "dr-dmg", prodA, StockMovementType.DAMAGED_WRITE_OFF, QtyMilli.ofWhole(-1), "Cracked"
        )

        // Add extra Bank & OTHER_MOBILE accounts
        accountRepo.saveAccount(null, "CB Bank", AccountType.BANK, "111-222", MoneyMinor(50_000L))
        accountRepo.saveAccount(null, "AYA Pay", AccountType.OTHER_MOBILE, "099-001", MoneyMinor(10_000L))

        // Credit sale to customer: 2 pcs @ 2,000 = 4,000 (0 paid now, 4,000 due) -> stock = 7 pcs
        val custId = (customerRepo.saveCustomer(null, "Daw Sein", allowCredit = true) as NexoraResult.Success).value
        salesRepo.completeSale(
            "dr-sale", custId, PriceTier.RETAIL,
            listOf(SaleRequestLine(prodA, "pcs", 1_000L, QtyMilli.ofWhole(2), MoneyMinor(2_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            paymentLegs = emptyList()
        )
        // Customer pays 1,500 into KBZPay -> receivable = 2,500
        customerRepo.recordCustomerPayment("dr-cpay", custId, NexoraDatabase.ACCOUNT_KBZ_ID, MoneyMinor(1_500L))
        // Record 1,000 expense on Cash
        expenseRepo.recordExpense("dr-exp", "exp_packaging", NexoraDatabase.ACCOUNT_CASH_ID, "Bags", MoneyMinor(1_000L))

        val endMs = nowMs + 100L
        val snap = dashboardRepo.observeDashboard(CostingPolicy.WAC, nowMs).first()
        assertEquals(7_000L, snap.totalInventoryValuationMinor) // 7 pcs * 1,000
        assertEquals(1, snap.lowStockProductCount) // prodA = 7 <= 10
        assertEquals(1, snap.outOfStockProductCount) // prodB = 0
        assertEquals(2_500L, snap.totalCustomerReceivableMinor)
        assertEquals(6_000L, snap.totalSupplierPayableMinor)
        assertEquals(15_000L, snap.balances.cashTotalMinor) // 20k - 4k - 1k
        assertEquals(1_500L, snap.balances.kbzPayTotalMinor)
        assertEquals(50_000L, snap.balances.bankTotalMinor)
        assertEquals(10_000L, snap.balances.otherMobileTotalMinor)
        assertEquals(76_500L, snap.balances.grandTotalMinor)

        val invRep = dashboardRepo.loadInventoryReport(startMs, endMs, CostingPolicy.WAC)
        assertEquals(7_000L, invRep.totalValuationMinor)
        assertEquals(1_000L, invRep.damagedWriteOffQtyMilli)
        assertEquals(1, invRep.supplierReturns.size)
        assertEquals(1, invRep.productRows.first { it.product.id == prodA }.units.size)

        val custRep = dashboardRepo.loadCustomerReport(startMs, endMs)
        assertEquals(2_500L, custRep.totalOutstandingCreditMinor)
        assertEquals(1, custRep.allocations.size)
        assertEquals(1_500L, custRep.allocations.single().allocatedMinor)

        val supRep = dashboardRepo.loadSupplierReport(startMs, endMs)
        assertTrue(supRep.payableInvariantMatched)
        assertEquals(6_000L, supRep.totalPayableMinor)
        assertEquals(6_000L, supRep.openPurchaseOrderDueSumMinor)

        val finRep = dashboardRepo.loadFinanceReport(startMs, endMs)
        assertEquals(20_000L, finRep.netOtherIncomeMinor)
        assertEquals(1_000L, finRep.netOperatingExpensesMinor)
        assertEquals(76_500L, finRep.balances.grandTotalMinor)
    }

    @Test
    fun `large dataset aggregation across 150 sales matches exact totals to 1 MMK`() = runBlocking {
        val catId = (inventoryRepo.saveCategory(null, "Bulk") as NexoraResult.Success).value
        val prodId = (inventoryRepo.saveProduct(
            null, "BK-1", null, "Bulk Cup", catId, null, "pcs",
            MoneyMinor(333L), MoneyMinor(1_000L), MoneyMinor(900L), QtyMilli.ofWhole(5),
            openingStock = QtyMilli.ofWhole(1_000L)
        ) as NexoraResult.Success).value

        var expectedTotal = 0L
        var expectedCogs = 0L
        for (i in 1..150) {
            val price = 1_000L + (i % 7) * 50L
            expectedTotal += price
            expectedCogs += 333L
            assertTrue(
                salesRepo.completeSale(
                    "bulk-$i", null, PriceTier.RETAIL,
                    listOf(SaleRequestLine(prodId, "pcs", 1_000L, QtyMilli.ONE, MoneyMinor(price), MoneyMinor.ZERO, PriceTier.RETAIL)),
                    paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(price)))
                ) is NexoraResult.Success
            )
        }

        val monthly = reportRepo.buildMonthlyReport(nowMs)
        assertEquals(150, monthly.transactionCount)
        assertEquals(expectedTotal, monthly.salesTotalMinor)
        assertEquals(expectedCogs, monthly.netCogsMinor)
        assertEquals(expectedTotal - expectedCogs, monthly.netProfitMinor)
        assertEquals(expectedTotal, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
    }
}
