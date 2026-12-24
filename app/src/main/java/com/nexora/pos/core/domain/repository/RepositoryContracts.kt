package com.nexora.pos.core.domain.repository

import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.domain.engine.InvoiceAllocation
import com.nexora.pos.core.domain.engine.ProfitLossStatement
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps

data class SaleRequestLine(
    val productId: String,
    val unitName: String,
    val factorMilli: Long,
    val qty: QtyMilli,
    val unitPrice: MoneyMinor,
    val lineDiscount: MoneyMinor,
    val priceTier: PriceTier
)

data class SalePaymentLeg(
    val accountId: String,
    val amount: MoneyMinor
)

data class PurchaseLineRequest(
    val productId: String,
    val unitName: String,
    val factorMilli: Long,
    val qty: QtyMilli,
    val unitCost: MoneyMinor
)

data class IntegrityCheckIssue(
    val code: String,
    val entity: String,
    val detail: String
)

data class IntegrityCheckResult(
    val checkedAtEpochMs: Long,
    val checksExecuted: Int,
    val issues: List<IntegrityCheckIssue>
) {
    val passed: Boolean get() = issues.isEmpty()
}

data class PeriodSummary(
    val startEpochMs: Long,
    val endEpochMs: Long,
    val currencyCode: String,
    val salesCount: Int,
    val refundCount: Int,
    val statement: ProfitLossStatement,
    val cashInflow: MoneyMinor,
    val cashOutflow: MoneyMinor,
    val supplierPaymentsExcludedFromOpEx: MoneyMinor,
    val totalReceivables: MoneyMinor,
    val totalPayables: MoneyMinor
)

interface TransactionContracts {
    suspend fun completeSale(
        clientRequestId: String,
        customerId: String?,
        priceTier: PriceTier,
        lines: List<SaleRequestLine>,
        orderDiscount: MoneyMinor,
        taxEnabled: Boolean,
        taxRate: RateBps,
        taxInclusive: Boolean,
        paymentLegs: List<SalePaymentLeg>,
        note: String
    ): NexoraResult<String> // returns saleId

    suspend fun receivePurchaseOrder(
        clientRequestId: String,
        supplierId: String,
        lines: List<PurchaseLineRequest>,
        paidNow: MoneyMinor,
        paymentAccountId: String?,
        costingPolicy: CostingPolicy,
        note: String
    ): NexoraResult<String> // returns purchaseOrderId

    suspend fun allocateCustomerPayment(
        clientRequestId: String,
        customerId: String,
        accountId: String,
        amount: MoneyMinor,
        manualAllocations: List<InvoiceAllocation>?,
        note: String
    ): NexoraResult<Unit>

    suspend fun allocateSupplierPayment(
        clientRequestId: String,
        supplierId: String,
        accountId: String,
        amount: MoneyMinor,
        manualAllocations: List<InvoiceAllocation>?,
        note: String
    ): NexoraResult<Unit>

    suspend fun transferBetweenAccounts(
        clientRequestId: String,
        fromAccountId: String,
        toAccountId: String,
        amount: MoneyMinor,
        note: String
    ): NexoraResult<Unit>
}

interface IntegrityRepository {
    suspend fun runFullVerification(): IntegrityCheckResult
}
