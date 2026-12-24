package com.nexora.pos.core.export

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.nexora.pos.core.common.HardwareDevice
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.receipt.ReceiptDocument
import com.nexora.pos.core.data.receipt.ReceiptTextFormatter
import com.nexora.pos.core.data.receipt.ReceiptTimeFormatter
import com.nexora.pos.core.data.reports.PeriodReport
import com.nexora.pos.core.database.entity.ExpenseEntity
import com.nexora.pos.core.domain.model.MoneyMinor
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Offline native Android PDF exporter for sale/refund receipts and multi-page business reports.
 *
 * Uses Android's native [PdfDocument] + [StaticLayout] for zero-network Burmese Unicode rendering.
 */
object NexoraPdfExporter {

    private const val A4_WIDTH_PT = 595
    private const val A4_HEIGHT_PT = 842
    private const val MARGIN_PT = 36

    fun exportReceiptPdf(
        context: Context,
        doc: ReceiptDocument,
        paperWidthMm: Int = 80,
        isBurmese: Boolean = true
    ): NexoraResult<File> {
        val text = ReceiptTextFormatter.formatPlainText(doc, paperWidthMm, isBurmese)
        val fileName = ReceiptFileNames.buildSafeFileName(
            prefix = "NEXORA_${doc.type.name}",
            identifier = doc.receiptNo,
            extension = "pdf",
            isReprint = doc.isReprint
        )
        return writeMultiPageTextPdf(
            context = context,
            subDir = "receipts",
            fileName = fileName,
            title = doc.businessName,
            lines = text.lines(),
            pageWidthPt = if (paperWidthMm == 58) 220 else A4_WIDTH_PT,
            pageHeightPt = if (paperWidthMm == 58) 600 else A4_HEIGHT_PT
        )
    }

    internal fun buildPeriodReportLines(report: PeriodReport): List<String> {
        val money: (Long) -> String = { MoneyMinor(it).format(report.currencyCode) }
        return listOf(
            "Period: ${ReceiptTimeFormatter.formatYangon(report.startEpochMs)} -> ${ReceiptTimeFormatter.formatYangon(report.endEpochMs)}",
            "Transactions: ${report.transactionCount} | Refunds: ${report.refundCount}",
            "-".repeat(52),
            "Gross Before Line Discounts : ${money(report.grossBeforeLineDiscountsMinor)}",
            "Line Discounts              : -${money(report.lineDiscountsMinor)}",
            "Gross Sales (Subtotal)      : ${money(report.grossSalesMinor)}",
            "Order Discounts             : -${money(report.orderDiscountsMinor)}",
            "Tax Collected               : ${money(report.taxCollectedMinor)}",
            "Tax Reversed                : -${money(report.taxReversedMinor)}",
            "Sales Total                 : ${money(report.salesTotalMinor)}",
            "Refunds                     : -${money(report.refundsMinor)}",
            "Net Sales                   : ${money(report.netSalesMinor)}",
            "-".repeat(52),
            "Gross COGS                  : ${money(report.grossCogsMinor)}",
            "COGS Reversal (Restocked)   : -${money(report.cogsReversalMinor)}",
            "Net COGS                    : ${money(report.netCogsMinor)}",
            "Gross Profit                : ${money(report.grossProfitMinor)}",
            "Operating Expenses (OpEx)   : -${money(report.operatingExpensesMinor)}",
            "Other Income                : ${money(report.otherIncomeMinor)}",
            "=".repeat(52),
            "NET PROFIT                  : ${money(report.netProfitMinor)}",
            "-".repeat(52),
            "Cash Received               : ${money(report.cashReceivedMinor)}",
            "Account Payments            : ${money(report.accountPaymentsMinor)}",
            "Credit Sales Issued         : ${money(report.creditSalesIssuedMinor)}"
        )
    }

    fun exportPeriodReportPdf(
        context: Context,
        businessName: String,
        reportTitle: String,
        report: PeriodReport
    ): NexoraResult<File> {
        val lines = buildPeriodReportLines(report)
        val fileName = ReceiptFileNames.buildSafeFileName(
            prefix = "NEXORA_REPORT",
            identifier = "${report.filter.name}_${report.startEpochMs}",
            extension = "pdf"
        )
        return writeMultiPageTextPdf(
            context = context,
            subDir = "exports",
            fileName = fileName,
            title = "$businessName — $reportTitle",
            lines = lines
        )
    }

    internal fun buildExpenseReportLines(
        periodLabel: String,
        expenses: List<ExpenseEntity>,
        categoryNames: Map<String, String> = emptyMap(),
        accountNames: Map<String, String> = emptyMap()
    ): List<String> {
        val total = expenses.fold(0L) { acc, e -> Math.addExact(acc, e.amountMinor) }
        return buildList {
            add("Period: $periodLabel")
            add("Entries: ${expenses.size} | Total: ${MoneyMinor(total).format()}")
            add("-".repeat(52))
            if (expenses.isEmpty()) {
                add("No operating expenses recorded for this period.")
            } else {
                expenses.forEachIndexed { idx, e ->
                    val cat = categoryNames[e.categoryId] ?: e.categoryId
                    val acct = accountNames[e.accountId] ?: e.accountId
                    add("${idx + 1}. [${ReceiptTimeFormatter.formatYangon(e.expenseAtEpochMs)}] ${e.title}")
                    add("   Category: $cat | Account: $acct | Amount: ${MoneyMinor(e.amountMinor).format()}")
                    if (e.note.isNotBlank()) add("   Note: ${e.note}")
                }
            }
        }
    }

    fun exportExpenseReportPdf(
        context: Context,
        businessName: String,
        periodLabel: String,
        expenses: List<ExpenseEntity>,
        categoryNames: Map<String, String> = emptyMap(),
        accountNames: Map<String, String> = emptyMap()
    ): NexoraResult<File> {
        val lines = buildExpenseReportLines(periodLabel, expenses, categoryNames, accountNames)
        val fileName = ReceiptFileNames.buildSafeFileName(
            prefix = "NEXORA_EXPENSES",
            identifier = periodLabel,
            extension = "pdf"
        )
        return writeMultiPageTextPdf(
            context = context,
            subDir = "exports",
            fileName = fileName,
            title = "$businessName — Expense Report",
            lines = lines
        )
    }

    /** Splits lines into pages cleanly without breaking any single line across pages. */
    internal fun paginateLines(
        lines: List<String>,
        bodyHeight: Int,
        measureLineHeight: (String) -> Int
    ): List<List<String>> {
        val safeBodyHeight = bodyHeight.coerceAtLeast(12)
        val pages = ArrayList<List<String>>()
        var currentPage = ArrayList<String>()
        var usedHeight = 0
        for (line in lines.ifEmpty { listOf("") }) {
            val safeLine = if (line.isEmpty()) " " else line
            val h = measureLineHeight(safeLine).coerceAtLeast(12)
            if (currentPage.isNotEmpty() && usedHeight + h > safeBodyHeight) {
                pages.add(currentPage)
                currentPage = ArrayList()
                usedHeight = 0
            }
            currentPage.add(safeLine)
            usedHeight += h
        }
        if (currentPage.isNotEmpty()) pages.add(currentPage)
        return pages
    }

    /** Internal multi-page text-to-PDF writer returning exact file. */
    fun writeMultiPageTextPdf(
        context: Context,
        subDir: String,
        fileName: String,
        title: String,
        lines: List<String>,
        pageWidthPt: Int = A4_WIDTH_PT,
        pageHeightPt: Int = A4_HEIGHT_PT
    ): NexoraResult<File> {
        val dir = File(context.cacheDir, subDir).apply { mkdirs() }
        val target = File(dir, fileName)
        val margin = if (pageWidthPt < 300) 12 else MARGIN_PT
        val usableWidth = pageWidthPt - margin * 2
        val footerHeight = 22

        val titlePaint = TextPaint().apply {
            isAntiAlias = true
            color = Color.BLACK
            textSize = if (pageWidthPt < 300) 10f else 14f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = TextPaint().apply {
            isAntiAlias = true
            color = Color.BLACK
            textSize = if (pageWidthPt < 300) 7.5f else 10f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL)
        }
        val footerPaint = TextPaint().apply {
            isAntiAlias = true
            color = Color.DKGRAY
            textSize = 8f
        }

        val titleLayout = StaticLayout.Builder
            .obtain(title, 0, title.length, titlePaint, usableWidth)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .build()
        val headerHeight = titleLayout.height.coerceAtLeast(18) + 10
        val bodyHeight = (pageHeightPt - margin * 2 - headerHeight - footerHeight).coerceAtLeast(80)

        val pages = paginateLines(lines, bodyHeight) { safeLine ->
            StaticLayout.Builder
                .obtain(safeLine, 0, safeLine.length, bodyPaint, usableWidth)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .build()
                .height
        }

        val pdf = PdfDocument()
        return try {
            pages.forEachIndexed { idx, pageLines ->
                val pageInfo = PdfDocument.PageInfo.Builder(pageWidthPt, pageHeightPt, idx + 1).create()
                val page = pdf.startPage(pageInfo)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                canvas.save()
                canvas.translate(margin.toFloat(), margin.toFloat())
                titleLayout.draw(canvas)
                canvas.restore()

                var y = margin + headerHeight
                for (ln in pageLines) {
                    val lineLayout = StaticLayout.Builder
                        .obtain(ln, 0, ln.length, bodyPaint, usableWidth)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .build()
                    canvas.save()
                    canvas.translate(margin.toFloat(), y.toFloat())
                    lineLayout.draw(canvas)
                    canvas.restore()
                    y += lineLayout.height.coerceAtLeast(12)
                }

                canvas.drawText(
                    "Page ${idx + 1} / ${pages.size}",
                    margin.toFloat(),
                    (pageHeightPt - margin / 2).toFloat(),
                    footerPaint
                )
                pdf.finishPage(page)
            }
            FileOutputStream(target).use { out ->
                pdf.writeTo(out)
                out.flush()
            }
            NexoraResult.Success(target)
        } catch (e: IOException) {
            runCatching { target.delete() }
            NexoraResult.Failure(NexoraError.HardwareError(HardwareDevice.STORAGE, "pdf_write_failed:${e.message}"))
        } finally {
            pdf.close()
        }
    }
}
