package com.nexora.pos.core.export

import android.content.ContentResolver
import android.net.Uri
import com.nexora.pos.core.common.HardwareDevice
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.receipt.ReceiptTimeFormatter
import com.nexora.pos.core.data.reports.PeriodReport
import com.nexora.pos.core.database.entity.AccountTxnEntity
import com.nexora.pos.core.database.entity.CustomerEntity
import com.nexora.pos.core.database.entity.CustomerPaymentAllocationEntity
import com.nexora.pos.core.database.entity.ExpenseEntity
import com.nexora.pos.core.database.entity.FinancialAccountEntity
import com.nexora.pos.core.database.entity.ProductEntity
import com.nexora.pos.core.database.entity.PurchaseOrderEntity
import com.nexora.pos.core.database.entity.RefundEntity
import com.nexora.pos.core.database.entity.SaleEntity
import com.nexora.pos.core.database.entity.SaleLineItemEntity
import com.nexora.pos.core.database.entity.StockMovementEntity
import com.nexora.pos.core.database.entity.SupplierEntity
import java.io.IOException
import java.nio.charset.StandardCharsets

/**
 * RFC 4180 CSV exporter with UTF-8 BOM and OWASP formula-injection mitigation.
 *
 * Security rule:
 * - Text cells starting with `=`, `+`, `-`, `@`, `\t`, or `\r` are prefixed with `'`
 *   so Excel/Sheets/Calc never evaluate untrusted strings as formulas.
 * - Explicit integer numeric cells (`num(...)`) emit exact Long minor-unit digits unprefixed.
 */
object NexoraCsvExporter {

    private const val UTF8_BOM = "\uFEFF"
    private val FORMULA_TRIGGERS = charArrayOf('=', '+', '-', '@', '\t', '\r')

    sealed interface CsvCell {
        data class Text(val value: String) : CsvCell
        data class Num(val value: Long) : CsvCell
        data class Bool(val value: Boolean) : CsvCell
    }

    fun txt(value: String?): CsvCell = CsvCell.Text(value.orEmpty())
    fun num(value: Long): CsvCell = CsvCell.Num(value)
    fun bool(value: Boolean): CsvCell = CsvCell.Bool(value)

    fun escapeTextCell(raw: String): String {
        val neutralized = if (raw.isNotEmpty() && raw[0] in FORMULA_TRIGGERS) "'$raw" else raw
        val needsQuote = neutralized.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuote) {
            "\"${neutralized.replace("\"", "\"\"")}\""
        } else {
            neutralized
        }
    }

    fun buildCsv(headers: List<String>, rows: List<List<CsvCell>>): String {
        val sb = StringBuilder(UTF8_BOM)
        sb.append(headers.joinToString(",") { escapeTextCell(it) }).append("\r\n")
        for (row in rows) {
            val encoded = row.joinToString(",") { cell ->
                when (cell) {
                    is CsvCell.Text -> escapeTextCell(cell.value)
                    is CsvCell.Num -> cell.value.toString()
                    is CsvCell.Bool -> if (cell.value) "true" else "false"
                }
            }
            sb.append(encoded).append("\r\n")
        }
        return sb.toString()
    }

    /** Writes UTF-8 CSV content safely through Android Storage Access Framework (SAF). */
    fun writeCsvToUri(
        contentResolver: ContentResolver,
        uri: Uri,
        csvContent: String
    ): NexoraResult<Unit> = try {
        val out = contentResolver.openOutputStream(uri, "wt")
            ?: return NexoraResult.Failure(
                NexoraError.HardwareError(HardwareDevice.STORAGE, "saf_stream_null")
            )
        out.use {
            it.write(csvContent.toByteArray(StandardCharsets.UTF_8))
            it.flush()
        }
        NexoraResult.Success(Unit)
    } catch (e: IOException) {
        NexoraResult.Failure(NexoraError.HardwareError(HardwareDevice.STORAGE, "csv_write_failed:${e.message}"))
    }

    // ─── All 13 Domain & Report CSV Exports ──────────────────────────────────

    fun exportProducts(items: List<ProductEntity>): String = buildCsv(
        listOf("id", "productCode", "barcode", "name", "categoryId", "supplierId", "baseUnit", "lastCostMMK", "avgCostMMK", "retailPriceMMK", "wholesalePriceMMK", "stockQtyMilli", "lowStockMilli", "archived", "deleted"),
        items.map { listOf(txt(it.id), txt(it.productCode), txt(it.barcode), txt(it.name), txt(it.categoryId), txt(it.supplierId), txt(it.baseUnitName), num(it.lastPurchaseCostMinor), num(it.avgCostMinor), num(it.retailPriceMinor), num(it.wholesalePriceMinor), num(it.stockQtyMilli), num(it.lowStockThresholdMilli), bool(it.isArchived), bool(it.isDeleted)) }
    )

    fun exportInventoryMovements(items: List<StockMovementEntity>): String = buildCsv(
        listOf("id", "productId", "movementType", "qtyDeltaMilli", "unitCostMMK", "referenceType", "referenceId", "reason", "dateYangon"),
        items.map { listOf(txt(it.id), txt(it.productId), txt(it.movementType), num(it.qtyDeltaMilli), num(it.unitCostSnapshotMinor), txt(it.referenceType), txt(it.referenceId), txt(it.reason), txt(ReceiptTimeFormatter.formatYangon(it.createdAtEpochMs))) }
    )

    fun exportSales(items: List<SaleEntity>): String = buildCsv(
        listOf("id", "receiptNo", "customerId", "customerName", "priceTier", "subtotalMMK", "orderDiscountMMK", "taxMMK", "totalMMK", "paidMMK", "dueMMK", "creditReducedMMK", "cogsMMK", "status", "dateYangon"),
        items.map { listOf(txt(it.id), txt(it.receiptNo), txt(it.customerId), txt(it.customerNameSnapshot), txt(it.priceTier), num(it.subtotalMinor), num(it.orderDiscountMinor), num(it.taxMinor), num(it.totalMinor), num(it.paidMinor), num(it.dueMinor), num(it.creditReducedByRefundMinor), num(it.totalCogsSnapshotMinor), txt(it.status), txt(ReceiptTimeFormatter.formatYangon(it.soldAtEpochMs))) }
    )

    fun exportSaleLines(items: List<SaleLineItemEntity>): String = buildCsv(
        listOf("id", "saleId", "productId", "nameSnapshot", "codeSnapshot", "unit", "qtyMilli", "baseQtyMilli", "unitPriceMMK", "unitCostMMK", "lineDiscMMK", "orderDiscShareMMK", "lineTaxMMK", "lineTotalMMK", "lineCogsMMK", "refundedBaseQtyMilli", "refundedAmountMMK"),
        items.map { listOf(txt(it.id), txt(it.saleId), txt(it.productId), txt(it.nameSnapshot), txt(it.codeSnapshot), txt(it.unitSnapshot), num(it.qtyMilli), num(it.baseQtyMilli), num(it.unitPriceSnapshotMinor), num(it.unitCostSnapshotMinor), num(it.lineDiscountMinor), num(it.allocatedOrderDiscountMinor), num(it.lineTaxMinor), num(it.lineTotalMinor), num(it.lineCogsSnapshotMinor), num(it.refundedBaseQtyMilli), num(it.refundedAmountMinor)) }
    )

    fun exportRefunds(items: List<RefundEntity>): String = buildCsv(
        listOf("id", "refundNo", "saleId", "refundTotalMMK", "cashRefundedMMK", "creditReducedMMK", "taxReversedMMK", "cogsReversalMMK", "restockItems", "reason", "dateYangon"),
        items.map { listOf(txt(it.id), txt(it.refundNo), txt(it.saleId), num(it.refundTotalMinor), num(it.cashRefundedMinor), num(it.creditReducedMinor), num(it.taxReversedMinor), num(it.cogsReversalMinor), bool(it.restockItems), txt(it.reason), txt(ReceiptTimeFormatter.formatYangon(it.refundedAtEpochMs))) }
    )

    fun exportCustomers(items: List<CustomerEntity>): String = buildCsv(
        listOf("id", "name", "phone", "address", "allowCredit", "creditLimitMMK", "receivableMMK", "archived"),
        items.map { listOf(txt(it.id), txt(it.name), txt(it.phone), txt(it.address), bool(it.allowCredit), txt(it.creditLimitMinor?.toString() ?: ""), num(it.receivableMinor), bool(it.isArchived)) }
    )

    fun exportCustomerAllocations(items: List<CustomerPaymentAllocationEntity>): String = buildCsv(
        listOf("id", "paymentId", "saleId", "allocatedMMK"),
        items.map { listOf(txt(it.id), txt(it.paymentId), txt(it.saleId), num(it.allocatedMinor)) }
    )

    fun exportSuppliers(items: List<SupplierEntity>): String = buildCsv(
        listOf("id", "name", "phone", "address", "payableMMK", "archived"),
        items.map { listOf(txt(it.id), txt(it.name), txt(it.phone), txt(it.address), num(it.payableMinor), bool(it.isArchived)) }
    )

    fun exportPurchaseOrders(items: List<PurchaseOrderEntity>): String = buildCsv(
        listOf("id", "poNumber", "supplierId", "totalMMK", "paidMMK", "dueMMK", "status", "note", "dateYangon"),
        items.map { listOf(txt(it.id), txt(it.poNumber), txt(it.supplierId), num(it.totalMinor), num(it.paidMinor), num(it.dueMinor), txt(it.status), txt(it.note), txt(ReceiptTimeFormatter.formatYangon(it.purchasedAtEpochMs))) }
    )

    fun exportExpenses(items: List<ExpenseEntity>): String = buildCsv(
        listOf("id", "categoryId", "accountId", "title", "amountMMK", "note", "dateYangon"),
        items.map { listOf(txt(it.id), txt(it.categoryId), txt(it.accountId), txt(it.title), num(it.amountMinor), txt(it.note), txt(ReceiptTimeFormatter.formatYangon(it.expenseAtEpochMs))) }
    )

    fun exportFinanceAccounts(items: List<FinancialAccountEntity>): String = buildCsv(
        listOf("id", "name", "type", "accountNumber", "openingBalanceMMK", "currentBalanceMMK", "active"),
        items.map { listOf(txt(it.id), txt(it.name), txt(it.type), txt(it.accountNumber), num(it.openingBalanceMinor), num(it.currentBalanceMinor), bool(it.isActive)) }
    )

    fun exportAccountTransactions(items: List<AccountTxnEntity>): String = buildCsv(
        listOf("id", "accountId", "txnType", "direction", "amountMMK", "affectsOpEx", "transferGroupId", "referenceType", "referenceId", "description", "dateYangon"),
        items.map { listOf(txt(it.id), txt(it.accountId), txt(it.txnType), txt(it.direction), num(it.amountMinor), bool(it.affectsOperatingExpense), txt(it.transferGroupId), txt(it.referenceType), txt(it.referenceId), txt(it.description), txt(ReceiptTimeFormatter.formatYangon(it.occurredAtEpochMs))) }
    )

    fun exportPeriodReports(reports: List<PeriodReport>): String = buildCsv(
        listOf("filter", "startYangon", "endYangon", "txnCount", "refundCount", "grossSalesMMK", "orderDiscountsMMK", "taxCollectedMMK", "taxReversedMMK", "refundsMMK", "netSalesMMK", "netCogsMMK", "grossProfitMMK", "opExMMK", "otherIncomeMMK", "netProfitMMK"),
        reports.map { listOf(txt(it.filter.name), txt(ReceiptTimeFormatter.formatYangon(it.startEpochMs)), txt(ReceiptTimeFormatter.formatYangon(it.endEpochMs)), num(it.transactionCount.toLong()), num(it.refundCount.toLong()), num(it.grossSalesMinor), num(it.orderDiscountsMinor), num(it.taxCollectedMinor), num(it.taxReversedMinor), num(it.refundsMinor), num(it.netSalesMinor), num(it.netCogsMinor), num(it.grossProfitMinor), num(it.operatingExpensesMinor), num(it.otherIncomeMinor), num(it.netProfitMinor)) }
    )
}
