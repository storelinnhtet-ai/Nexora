package com.nexora.pos.core.data.receipt

import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.domain.model.QTY_SCALE_MILLI

/**
 * Clean-rebuild Phase 7 read-only receipt builder.
 *
 * Guarantees:
 * - Always reads immutable `sale_line_items` / `refund_items` snapshots.
 * - NEVER joins current `products` prices/names/SKUs when regenerating old receipts.
 * - Reprinting is strictly read-only and never creates sales, payments, refunds, or ledger entries.
 */
class ReceiptRepository(private val db: NexoraDatabase) {

    suspend fun buildSaleReceipt(
        saleId: String,
        settings: NexoraSettings,
        isReprint: Boolean = false
    ): NexoraResult<ReceiptDocument> {
        val sale = db.saleDao().getById(saleId)
            ?: return NexoraResult.Failure(NexoraError.NotFound("sale"))
        val lineEntities = db.saleDao().getLineItems(sale.id)
        val paymentEntities = db.paymentDao().getForSale(sale.id)
        val accountMap = db.financialAccountDao().getAll().associateBy { it.id }
        val customer = sale.customerId?.let { db.customerDao().getById(it) }

        val lines = lineEntities.map { li ->
            ReceiptLine(
                productName = li.nameSnapshot,
                sku = li.codeSnapshot,
                unitName = li.unitSnapshot,
                qtyMilli = li.qtyMilli,
                unitPriceMinor = li.unitPriceSnapshotMinor,
                lineDiscountMinor = li.lineDiscountMinor,
                allocatedOrderDiscountMinor = li.allocatedOrderDiscountMinor,
                lineTaxMinor = li.lineTaxMinor,
                lineTotalMinor = li.lineTotalMinor
            )
        }
        val payments = paymentEntities.map { p ->
            ReceiptPaymentLine(
                accountName = accountMap[p.accountId]?.name ?: p.accountId,
                amountMinor = p.amountMinor
            )
        }

        return NexoraResult.Success(
            ReceiptDocument(
                type = ReceiptType.SALE,
                receiptNo = sale.receiptNo,
                isReprint = isReprint,
                issuedAtEpochMs = sale.soldAtEpochMs,
                formattedDateTimeYangon = ReceiptTimeFormatter.formatYangon(sale.soldAtEpochMs),
                currencyCode = sale.currencyCode,
                businessName = settings.businessName,
                businessDescription = settings.businessDescription,
                businessPhone = settings.businessPhone,
                businessAddress = settings.businessAddress,
                footerText = settings.receiptFooter,
                customerName = sale.customerNameSnapshot,
                customerPhone = customer?.phone?.takeIf { it.isNotBlank() },
                lines = lines,
                subtotalMinor = sale.subtotalMinor,
                orderDiscountMinor = sale.orderDiscountMinor,
                taxRateBps = sale.taxRateBps,
                taxInclusive = sale.taxInclusive,
                taxMinor = sale.taxMinor,
                totalMinor = sale.totalMinor,
                payments = payments,
                cashTenderedMinor = sale.cashTenderedMinor,
                changeMinor = sale.changeMinor,
                paidMinor = sale.paidMinor,
                dueMinor = sale.dueMinor,
                customerReceivableBalanceMinor = customer?.receivableMinor,
                note = sale.note
            )
        )
    }

    suspend fun buildRefundReceipt(
        refundId: String,
        settings: NexoraSettings,
        isReprint: Boolean = false
    ): NexoraResult<ReceiptDocument> {
        val refund = db.refundDao().getById(refundId)
            ?: return NexoraResult.Failure(NexoraError.NotFound("refund"))
        val sale = db.saleDao().getById(refund.saleId)
            ?: return NexoraResult.Failure(NexoraError.NotFound("sale"))
        val refundItems = db.refundDao().getItemsForRefund(refund.id)
        val saleLineMap = db.saleDao().getLineItems(sale.id).associateBy { it.id }
        val payments = db.paymentDao().getForRefund(refund.id)
        val accountMap = db.financialAccountDao().getAll().associateBy { it.id }
        val customer = sale.customerId?.let { db.customerDao().getById(it) }

        val lines = refundItems.map { ri ->
            val orig = saleLineMap[ri.saleItemId]
            val factor = orig?.factorMilli ?: QTY_SCALE_MILLI
            val unitPriceBaseSnapshot = if (orig != null && orig.baseQtyMilli > 0L) {
                com.nexora.pos.core.domain.engine.FinancialEngine.mulDivHalfUp(
                    orig.unitPriceSnapshotMinor,
                    QTY_SCALE_MILLI,
                    factor
                )
            } else {
                0L
            }
            ReceiptLine(
                productName = orig?.nameSnapshot ?: ri.productId,
                sku = orig?.codeSnapshot ?: "",
                unitName = orig?.unitSnapshot?.let { if (factor == QTY_SCALE_MILLI) it else "base" } ?: "base",
                qtyMilli = ri.qtyBaseMilli,
                unitPriceMinor = unitPriceBaseSnapshot,
                lineDiscountMinor = 0L,
                allocatedOrderDiscountMinor = 0L,
                lineTaxMinor = 0L,
                lineTotalMinor = ri.refundAmountMinor,
                restocked = ri.restocked
            )
        }

        val paymentLines = payments.map { p ->
            ReceiptPaymentLine(
                accountName = accountMap[p.accountId]?.name ?: p.accountId,
                amountMinor = p.amountMinor
            )
        }

        return NexoraResult.Success(
            ReceiptDocument(
                type = ReceiptType.REFUND,
                receiptNo = refund.refundNo,
                originalReceiptNo = sale.receiptNo,
                isReprint = isReprint,
                issuedAtEpochMs = refund.refundedAtEpochMs,
                formattedDateTimeYangon = ReceiptTimeFormatter.formatYangon(refund.refundedAtEpochMs),
                currencyCode = refund.currencyCode,
                businessName = settings.businessName,
                businessDescription = settings.businessDescription,
                businessPhone = settings.businessPhone,
                businessAddress = settings.businessAddress,
                footerText = settings.receiptFooter,
                customerName = sale.customerNameSnapshot,
                customerPhone = customer?.phone?.takeIf { it.isNotBlank() },
                lines = lines,
                subtotalMinor = refund.refundTotalMinor,
                orderDiscountMinor = 0L,
                taxRateBps = sale.taxRateBps,
                taxInclusive = sale.taxInclusive,
                taxMinor = refund.taxReversedMinor,
                totalMinor = refund.refundTotalMinor,
                payments = paymentLines,
                cashTenderedMinor = 0L,
                changeMinor = 0L,
                paidMinor = 0L,
                dueMinor = sale.dueMinor,
                creditReducedMinor = refund.creditReducedMinor,
                cashRefundedMinor = refund.cashRefundedMinor,
                customerReceivableBalanceMinor = customer?.receivableMinor,
                refundReason = refund.reason
            )
        )
    }
}
