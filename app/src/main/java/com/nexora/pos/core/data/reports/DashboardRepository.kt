package com.nexora.pos.core.data.reports

import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.YangonTimeBounds
import com.nexora.pos.core.database.entity.FinancialAccountEntity
import com.nexora.pos.core.database.entity.ProductEntity
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.model.AccountType
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.DEFAULT_TIMEZONE_ID
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.QtyMilli
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first

/**
 * Clean-rebuild Phase 6 repository powering the reactive Dashboard and
 * Inventory, Customer, Supplier, and Finance report snapshots.
 *
 * Guarantees:
 * - Zero Float/Double calculations (exact integer minor-unit arithmetic via FinancialEngine).
 * - Reactive Flow-based Dashboard updates backed by SQLite aggregate queries.
 * - Strict Asia/Yangon business-day boundaries for "Today".
 * - Inventory valuation uses exact FinancialEngine.lineAmount half-up integer math.
 */
class DashboardRepository(
    private val db: NexoraDatabase,
    private val clock: Clock,
    private val reportRepository: DailySalesReportRepository,
    private val timezoneId: String = DEFAULT_TIMEZONE_ID
) {
    fun observeDashboard(
        costingPolicy: CostingPolicy = CostingPolicy.WAC,
        anchorEpochMs: Long? = null
    ): Flow<DashboardSnapshot> {
        val targetEpoch = anchorEpochMs ?: clock.nowEpochMs()
        val (dayStart, dayEnd) = YangonTimeBounds.dayBounds(targetEpoch, timezoneId)

        val salesFlow = db.saleDao().observeAggregateInRange(dayStart, dayEnd)
        val refundsFlow = db.refundDao().observeAggregateInRange(dayStart, dayEnd)
        val opExFlow = db.accountTxnDao().observeNetOperatingExpenses(dayStart, dayEnd)
        val otherIncFlow = db.accountTxnDao().observeNetOtherIncome(dayStart, dayEnd)
        val accountsFlow = db.financialAccountDao().observeActive()
        val receivableFlow = db.customerDao().observeTotalReceivable()
        val payableFlow = db.supplierDao().observeTotalPayable()
        val productsFlow = db.productDao().observeActive()
        val lowCountFlow = db.productDao().observeLowStockCount()
        val outCountFlow = db.productDao().observeOutOfStockCount()

        val todayFlow = combine(salesFlow, refundsFlow, opExFlow, otherIncFlow) { _, _, _, _ ->
            reportRepository.buildReport(ReportPeriodFilter.DAILY, dayStart, dayEnd)
        }
        val balanceFlow = combine(receivableFlow, payableFlow, accountsFlow) { recv, pay, accts ->
            Triple(recv, pay, groupBalances(accts))
        }
        val stockFlow = combine(productsFlow, lowCountFlow, outCountFlow) { products, low, out ->
            Triple(computeInventoryValuation(products, costingPolicy), low, out)
        }

        return combine(todayFlow, balanceFlow, stockFlow) { todayReport, balancesTriple, stockTriple ->
            DashboardSnapshot(
                todayReport = todayReport,
                totalCustomerReceivableMinor = balancesTriple.first,
                totalSupplierPayableMinor = balancesTriple.second,
                totalInventoryValuationMinor = stockTriple.first,
                lowStockProductCount = stockTriple.second,
                outOfStockProductCount = stockTriple.third,
                balances = balancesTriple.third
            )
        }
    }

    suspend fun loadInventoryReport(
        startEpochMs: Long,
        endEpochMs: Long,
        costingPolicy: CostingPolicy = CostingPolicy.WAC
    ): InventoryReportSnapshot {
        val activeProducts = db.productDao().observeActive().first()
        val rows = activeProducts.map { product ->
            val units = db.productUnitDao().getForProduct(product.id)
            val valuation = computeProductValuation(product, costingPolicy)
            ProductStockRow(product = product, units = units, valuationMinor = valuation)
        }
        val totalVal = rows.fold(0L) { acc, r -> Math.addExact(acc, r.valuationMinor) }
        val lowStock = db.productDao().observeLowStock().first()
        val outStock = db.productDao().observeOutOfStock().first()
        val damagedQty = db.stockMovementDao().sumDamagedWriteOffQtyInRange(startEpochMs, endEpochMs)
        val movements = db.stockMovementDao().observeInRange(startEpochMs, endEpochMs).first()
        val audits = db.auditDao().observeSessions().first()
        val pos = db.purchaseOrderDao().observeInRange(startEpochMs, endEpochMs).first()
        val supplierReturns = db.stockMovementDao().observeSupplierReturnsInRange(startEpochMs, endEpochMs).first()

        return InventoryReportSnapshot(
            totalValuationMinor = totalVal,
            lowStockItems = lowStock,
            outOfStockItems = outStock,
            productRows = rows,
            damagedWriteOffQtyMilli = damagedQty,
            recentMovements = movements,
            auditSessions = audits,
            purchaseOrders = pos,
            supplierReturns = supplierReturns
        )
    }

    suspend fun loadCustomerReport(
        startEpochMs: Long,
        endEpochMs: Long
    ): CustomerReportSnapshot {
        val totalOutstanding = db.customerDao().sumTotalReceivable()
        val withOutstanding = db.customerDao().observeWithOutstanding().first()
        val sales = db.saleDao().observeInRange(startEpochMs, endEpochMs).first()
        val creditPayments = db.paymentDao().observeAllCustomerCreditPayments().first()
        val allocations = db.paymentDao().observeAllCustomerAllocations().first()
        val creditRefunds = db.refundDao().observeCreditReductions().first()

        return CustomerReportSnapshot(
            totalOutstandingCreditMinor = totalOutstanding,
            customersWithOutstanding = withOutstanding,
            salesInRange = sales,
            creditPayments = creditPayments,
            allocations = allocations,
            creditReductionRefunds = creditRefunds
        )
    }

    suspend fun loadSupplierReport(
        startEpochMs: Long,
        endEpochMs: Long
    ): SupplierReportSnapshot {
        val totalPayable = db.supplierDao().sumTotalPayable()
        val withPayable = db.supplierDao().observeWithPayable().first()
        val openPos = db.purchaseOrderDao().observeOpenAll().first()
        val openDueSum = openPos.fold(0L) { acc, po -> Math.addExact(acc, po.dueMinor) }
        val posInRange = db.purchaseOrderDao().observeInRange(startEpochMs, endEpochMs).first()
        val supplierPayments = db.paymentDao().observeAllSupplierPayments().first()
        val returns = db.stockMovementDao().observeSupplierReturnsInRange(startEpochMs, endEpochMs).first()

        return SupplierReportSnapshot(
            totalPayableMinor = totalPayable,
            openPurchaseOrderDueSumMinor = openDueSum,
            payableInvariantMatched = totalPayable == openDueSum,
            suppliersWithPayable = withPayable,
            openPurchaseOrders = openPos,
            purchaseOrdersInRange = posInRange,
            supplierPayments = supplierPayments,
            supplierReturnsInRange = returns
        )
    }

    suspend fun loadFinanceReport(
        startEpochMs: Long,
        endEpochMs: Long
    ): FinanceReportSnapshot {
        val activeAccounts = db.financialAccountDao().observeActive().first()
        val balances = groupBalances(activeAccounts)
        val otherIncome = db.accountTxnDao().sumNetOtherIncome(startEpochMs, endEpochMs)
        val opEx = db.accountTxnDao().sumNetOperatingExpenses(startEpochMs, endEpochMs)
        val incomeTxns = db.accountTxnDao().observeOtherIncomeInRange(startEpochMs, endEpochMs).first()
        val opExTxns = db.accountTxnDao().observeOperatingExpensesInRange(startEpochMs, endEpochMs).first()
        val reconciliations = db.accountTxnDao().observeReconciliationsInRange(startEpochMs, endEpochMs).first()

        return FinanceReportSnapshot(
            balances = balances,
            netOtherIncomeMinor = otherIncome,
            netOperatingExpensesMinor = opEx,
            otherIncomeTxns = incomeTxns,
            operatingExpenseTxns = opExTxns,
            reconciliations = reconciliations,
            startEpochMs = startEpochMs,
            endEpochMs = endEpochMs
        )
    }

    private fun computeProductValuation(product: ProductEntity, policy: CostingPolicy): Long {
        if (product.stockQtyMilli <= 0L) return 0L
        val unitCost = when (policy) {
            CostingPolicy.WAC -> product.avgCostMinor
            CostingPolicy.LAST_PURCHASE_COST -> product.lastPurchaseCostMinor
        }
        if (unitCost <= 0L) return 0L
        return FinancialEngine.lineAmount(MoneyMinor(unitCost), QtyMilli(product.stockQtyMilli)).value
    }

    private fun computeInventoryValuation(products: List<ProductEntity>, policy: CostingPolicy): Long =
        products.fold(0L) { acc, p -> Math.addExact(acc, computeProductValuation(p, policy)) }

    private fun groupBalances(accounts: List<FinancialAccountEntity>): AccountTypeBalances {
        var cash = 0L
        var kbz = 0L
        var wave = 0L
        var bank = 0L
        var otherMobile = 0L
        for (acct in accounts) {
            when (acct.type) {
                AccountType.CASH.name -> cash = Math.addExact(cash, acct.currentBalanceMinor)
                AccountType.KBZ_PAY.name -> kbz = Math.addExact(kbz, acct.currentBalanceMinor)
                AccountType.WAVE_PAY.name -> wave = Math.addExact(wave, acct.currentBalanceMinor)
                AccountType.BANK.name -> bank = Math.addExact(bank, acct.currentBalanceMinor)
                AccountType.OTHER_MOBILE.name -> otherMobile = Math.addExact(otherMobile, acct.currentBalanceMinor)
                else -> otherMobile = Math.addExact(otherMobile, acct.currentBalanceMinor)
            }
        }
        val grand = Math.addExact(
            Math.addExact(Math.addExact(cash, kbz), Math.addExact(wave, bank)),
            otherMobile
        )
        return AccountTypeBalances(
            cashTotalMinor = cash,
            kbzPayTotalMinor = kbz,
            wavePayTotalMinor = wave,
            bankTotalMinor = bank,
            otherMobileTotalMinor = otherMobile,
            grandTotalMinor = grand,
            accounts = accounts
        )
    }
}
