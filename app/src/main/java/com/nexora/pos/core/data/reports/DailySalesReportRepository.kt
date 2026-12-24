package com.nexora.pos.core.data.reports

import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.YangonTimeBounds
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.model.DEFAULT_TIMEZONE_ID
import com.nexora.pos.core.domain.model.MoneyMinor

/**
 * Clean-rebuild Phase 6 reporting repository for Daily, Weekly, Monthly, Yearly,
 * and Custom Date Range Sales & Profit Reports using strict Asia/Yangon boundaries.
 *
 * All calculations use zero Float/Double arithmetic and delegate P&L computation
 * directly to [FinancialEngine.computeProfitLoss].
 */
class DailySalesReportRepository(
    private val db: NexoraDatabase,
    private val timezoneId: String = DEFAULT_TIMEZONE_ID
) {
    suspend fun buildDailyReport(anchorEpochMs: Long): PeriodReport {
        val (start, end) = YangonTimeBounds.dayBounds(anchorEpochMs, timezoneId)
        return buildReport(ReportPeriodFilter.DAILY, start, end)
    }

    suspend fun buildWeeklyReport(anchorEpochMs: Long): PeriodReport {
        val (start, end) = YangonTimeBounds.weekBounds(anchorEpochMs, timezoneId)
        return buildReport(ReportPeriodFilter.WEEKLY, start, end)
    }

    suspend fun buildMonthlyReport(anchorEpochMs: Long): PeriodReport {
        val (start, end) = YangonTimeBounds.monthBounds(anchorEpochMs, timezoneId)
        return buildReport(ReportPeriodFilter.MONTHLY, start, end)
    }

    suspend fun buildYearlyReport(anchorEpochMs: Long): PeriodReport {
        val (start, end) = YangonTimeBounds.yearBounds(anchorEpochMs, timezoneId)
        return buildReport(ReportPeriodFilter.YEARLY, start, end)
    }

    suspend fun buildCustomRangeReport(startEpochMs: Long, endEpochMs: Long): PeriodReport {
        val (start, end) = YangonTimeBounds.customRangeBounds(startEpochMs, endEpochMs, timezoneId)
        return buildReport(ReportPeriodFilter.CUSTOM, start, end)
    }

    suspend fun buildReport(
        filter: ReportPeriodFilter,
        startEpochMs: Long,
        endEpochMs: Long
    ): PeriodReport {
        require(startEpochMs <= endEpochMs) { "Invalid report range: $startEpochMs > $endEpochMs" }

        val salesAgg = db.saleDao().aggregateInRange(startEpochMs, endEpochMs)
        val lineDiscounts = db.saleDao().sumLineDiscountsInRange(startEpochMs, endEpochMs)
        val refundAgg = db.refundDao().aggregateInRange(startEpochMs, endEpochMs)
        val operatingExpenses = db.accountTxnDao().sumNetOperatingExpenses(startEpochMs, endEpochMs)
        val otherIncome = db.accountTxnDao().sumNetOtherIncome(startEpochMs, endEpochMs)

        val cashReceived = db.accountTxnDao().sumCashCustomerReceiptsInRange(startEpochMs, endEpochMs)
        val accountPayments = db.accountTxnDao().sumNonCashCustomerReceiptsInRange(startEpochMs, endEpochMs)
        val paidAtCheckout = db.paymentDao().sumSalePaymentsAtCheckoutInRange(startEpochMs, endEpochMs)

        val grossBeforeLineDiscounts = Math.addExact(salesAgg.subtotalMinor, lineDiscounts)
        val netCogs = Math.subtractExact(salesAgg.grossCogsMinor, refundAgg.cogsReversalMinor)
        val netTax = Math.subtractExact(salesAgg.taxCollectedMinor, refundAgg.taxReversedMinor)
        val creditSalesIssued = Math.subtractExact(salesAgg.salesTotalMinor, paidAtCheckout).coerceAtLeast(0L)

        // Delegate P&L strictly to FinancialEngine (single source of truth)
        val statement = FinancialEngine.computeProfitLoss(
            totalSales = MoneyMinor(salesAgg.salesTotalMinor),
            refunds = MoneyMinor(refundAgg.refundsMinor),
            cogs = MoneyMinor(netCogs),
            operatingExpenses = MoneyMinor(operatingExpenses),
            shrinkage = MoneyMinor.ZERO,
            otherIncome = MoneyMinor(otherIncome)
        )

        return PeriodReport(
            filter = filter,
            startEpochMs = startEpochMs,
            endEpochMs = endEpochMs,
            transactionCount = salesAgg.salesCount,
            refundCount = refundAgg.refundCount,
            grossBeforeLineDiscountsMinor = grossBeforeLineDiscounts,
            grossSalesMinor = salesAgg.subtotalMinor,
            lineDiscountsMinor = lineDiscounts,
            orderDiscountsMinor = salesAgg.orderDiscountMinor,
            salesTotalMinor = salesAgg.salesTotalMinor,
            refundsMinor = refundAgg.refundsMinor,
            netSalesMinor = statement.netSales.value,
            taxCollectedMinor = salesAgg.taxCollectedMinor,
            taxReversedMinor = refundAgg.taxReversedMinor,
            netTaxMinor = netTax,
            grossCogsMinor = salesAgg.grossCogsMinor,
            cogsReversalMinor = refundAgg.cogsReversalMinor,
            netCogsMinor = netCogs,
            grossProfitMinor = statement.grossProfit.value,
            operatingExpensesMinor = statement.operatingExpenses.value,
            otherIncomeMinor = statement.otherIncome.value,
            netProfitMinor = statement.netProfit.value,
            cashReceivedMinor = cashReceived,
            accountPaymentsMinor = accountPayments,
            creditSalesIssuedMinor = creditSalesIssued,
            statement = statement
        )
    }
}
