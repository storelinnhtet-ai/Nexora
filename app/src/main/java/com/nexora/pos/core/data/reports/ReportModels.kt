package com.nexora.pos.core.data.reports

import com.nexora.pos.core.database.entity.AccountTxnEntity
import com.nexora.pos.core.database.entity.AuditSessionEntity
import com.nexora.pos.core.database.entity.CustomerEntity
import com.nexora.pos.core.database.entity.CustomerPaymentAllocationEntity
import com.nexora.pos.core.database.entity.FinancialAccountEntity
import com.nexora.pos.core.database.entity.PaymentEntity
import com.nexora.pos.core.database.entity.ProductEntity
import com.nexora.pos.core.database.entity.ProductUnitEntity
import com.nexora.pos.core.database.entity.PurchaseOrderEntity
import com.nexora.pos.core.database.entity.RefundEntity
import com.nexora.pos.core.database.entity.SaleEntity
import com.nexora.pos.core.database.entity.StockMovementEntity
import com.nexora.pos.core.database.entity.SupplierEntity
import com.nexora.pos.core.domain.engine.ProfitLossStatement
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE

enum class ReportPeriodFilter { DAILY, WEEKLY, MONTHLY, YEARLY, CUSTOM }

/**
 * Authoritative financial & sales summary for an Asia/Yangon business period.
 *
 * Profit reconciliation formula (zero double-counting):
 * - grossSalesMinor       = SUM(sales.subtotalMinor)           [after line discounts, before order discount & refunds]
 * - lineDiscountsMinor    = SUM(sale_line_items.lineDiscountMinor)
 * - orderDiscountsMinor   = SUM(sales.orderDiscountMinor)
 * - salesTotalMinor       = SUM(sales.totalMinor)              [subtotal - orderDiscount + exclusiveTax]
 * - netSalesMinor         = salesTotalMinor - refundsMinor
 * - netCogsMinor          = SUM(sales.totalCogsSnapshotMinor) - SUM(refunds.cogsReversalMinor)
 * - grossProfitMinor      = netSalesMinor - netCogsMinor
 * - operatingExpenses     = SUM(OUT - IN) for OPERATING_EXPENSE with affectsOperatingExpense = 1
 * - otherIncome           = SUM(IN - OUT) for OTHER_INCOME
 * - netProfitMinor        = grossProfitMinor - operatingExpenses + otherIncome
 */
data class PeriodReport(
    val filter: ReportPeriodFilter,
    val startEpochMs: Long,
    val endEpochMs: Long,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val transactionCount: Int,
    val refundCount: Int,
    val grossBeforeLineDiscountsMinor: Long,
    val grossSalesMinor: Long,
    val lineDiscountsMinor: Long,
    val orderDiscountsMinor: Long,
    val salesTotalMinor: Long,
    val refundsMinor: Long,
    val netSalesMinor: Long,
    val taxCollectedMinor: Long,
    val taxReversedMinor: Long,
    val netTaxMinor: Long,
    val grossCogsMinor: Long,
    val cogsReversalMinor: Long,
    val netCogsMinor: Long,
    val grossProfitMinor: Long,
    val operatingExpensesMinor: Long,
    val otherIncomeMinor: Long,
    val netProfitMinor: Long,
    val cashReceivedMinor: Long,
    val accountPaymentsMinor: Long,
    val creditSalesIssuedMinor: Long,
    val statement: ProfitLossStatement
)

data class AccountTypeBalances(
    val cashTotalMinor: Long,
    val kbzPayTotalMinor: Long,
    val wavePayTotalMinor: Long,
    val bankTotalMinor: Long,
    val otherMobileTotalMinor: Long,
    val grandTotalMinor: Long,
    val accounts: List<FinancialAccountEntity>
)

data class DashboardSnapshot(
    val todayReport: PeriodReport,
    val totalCustomerReceivableMinor: Long,
    val totalSupplierPayableMinor: Long,
    val totalInventoryValuationMinor: Long,
    val lowStockProductCount: Int,
    val outOfStockProductCount: Int,
    val balances: AccountTypeBalances
)

data class ProductStockRow(
    val product: ProductEntity,
    val units: List<ProductUnitEntity>,
    val valuationMinor: Long
)

data class InventoryReportSnapshot(
    val totalValuationMinor: Long,
    val lowStockItems: List<ProductEntity>,
    val outOfStockItems: List<ProductEntity>,
    val productRows: List<ProductStockRow>,
    val damagedWriteOffQtyMilli: Long,
    val recentMovements: List<StockMovementEntity>,
    val auditSessions: List<AuditSessionEntity>,
    val purchaseOrders: List<PurchaseOrderEntity>,
    val supplierReturns: List<StockMovementEntity>
)

data class CustomerReportSnapshot(
    val totalOutstandingCreditMinor: Long,
    val customersWithOutstanding: List<CustomerEntity>,
    val salesInRange: List<SaleEntity>,
    val creditPayments: List<PaymentEntity>,
    val allocations: List<CustomerPaymentAllocationEntity>,
    val creditReductionRefunds: List<RefundEntity>
)

data class SupplierReportSnapshot(
    val totalPayableMinor: Long,
    val openPurchaseOrderDueSumMinor: Long,
    val payableInvariantMatched: Boolean,
    val suppliersWithPayable: List<SupplierEntity>,
    val openPurchaseOrders: List<PurchaseOrderEntity>,
    val purchaseOrdersInRange: List<PurchaseOrderEntity>,
    val supplierPayments: List<PaymentEntity>,
    val supplierReturnsInRange: List<StockMovementEntity>
)

data class FinanceReportSnapshot(
    val balances: AccountTypeBalances,
    val netOtherIncomeMinor: Long,
    val netOperatingExpensesMinor: Long,
    val otherIncomeTxns: List<AccountTxnEntity>,
    val operatingExpenseTxns: List<AccountTxnEntity>,
    val reconciliations: List<AccountTxnEntity>,
    val startEpochMs: Long,
    val endEpochMs: Long
)
