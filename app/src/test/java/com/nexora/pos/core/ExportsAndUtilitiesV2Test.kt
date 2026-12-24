package com.nexora.pos.core

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.receipt.ReceiptDocument
import com.nexora.pos.core.data.receipt.ReceiptLine
import com.nexora.pos.core.data.receipt.ReceiptPaymentLine
import com.nexora.pos.core.data.receipt.ReceiptType
import com.nexora.pos.core.data.reports.PeriodReport
import com.nexora.pos.core.data.reports.ReportPeriodFilter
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
import com.nexora.pos.core.domain.engine.ProfitLossStatement
import com.nexora.pos.core.export.NexoraCsvExporter
import com.nexora.pos.core.export.NexoraPdfExporter
import com.nexora.pos.core.export.NexoraShareHelper
import com.nexora.pos.core.export.ReceiptFileNames
import com.nexora.pos.core.export.ReceiptImageExporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.StandardCharsets

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class ExportsAndUtilitiesV2Test {

    private fun sampleReceipt(isReprint: Boolean = false, type: ReceiptType = ReceiptType.SALE): ReceiptDocument =
        ReceiptDocument(
            type = type,
            receiptNo = "S-2026-0001",
            originalReceiptNo = if (type == ReceiptType.REFUND) "S-2026-0000" else null,
            isReprint = isReprint,
            issuedAtEpochMs = 1_735_000_000_000L,
            formattedDateTimeYangon = "2024-12-24 08:36 MMT",
            businessName = "လင်းထက်စတိုး",
            businessDescription = "Household Plastic & Kitchenware",
            businessPhone = "09-440011223",
            businessAddress = "Yangon",
            footerText = "ကျေးဇူးတင်ပါသည်။",
            customerName = "ဒေါ်အေး",
            lines = listOf(
                ReceiptLine(
                    productName = "ပလတ်စတစ်ဇလုံ",
                    sku = "KT-01",
                    unitName = "pcs",
                    qtyMilli = 2_000L,
                    unitPriceMinor = 1_500L,
                    lineDiscountMinor = 0L,
                    allocatedOrderDiscountMinor = 0L,
                    lineTaxMinor = 0L,
                    lineTotalMinor = 3_000L,
                    restocked = if (type == ReceiptType.REFUND) true else null
                )
            ),
            subtotalMinor = 3_000L,
            orderDiscountMinor = 0L,
            taxRateBps = 0L,
            taxInclusive = false,
            taxMinor = 0L,
            totalMinor = 3_000L,
            payments = listOf(ReceiptPaymentLine("Cash", 3_000L)),
            cashTenderedMinor = 5_000L,
            changeMinor = 2_000L,
            paidMinor = 3_000L,
            dueMinor = 0L
        )

    private fun samplePeriodReport(): PeriodReport = PeriodReport(
        filter = ReportPeriodFilter.MONTHLY,
        startEpochMs = 1_733_011_200_000L,
        endEpochMs = 1_735_689_599_999L,
        currencyCode = "MMK",
        transactionCount = 12,
        refundCount = 1,
        grossBeforeLineDiscountsMinor = 100_000L,
        grossSalesMinor = 95_000L,
        lineDiscountsMinor = 5_000L,
        orderDiscountsMinor = 5_000L,
        salesTotalMinor = 94_500L,
        refundsMinor = 10_500L,
        netSalesMinor = 84_000L,
        taxCollectedMinor = 4_500L,
        taxReversedMinor = 500L,
        netTaxMinor = 4_000L,
        grossCogsMinor = 60_000L,
        cogsReversalMinor = 6_000L,
        netCogsMinor = 54_000L,
        grossProfitMinor = 30_000L,
        operatingExpensesMinor = 12_000L,
        otherIncomeMinor = 2_000L,
        netProfitMinor = 20_000L,
        cashReceivedMinor = 50_000L,
        accountPaymentsMinor = 30_000L,
        creditSalesIssuedMinor = 14_500L,
        statement = ProfitLossStatement(
            totalSales = com.nexora.pos.core.domain.model.MoneyMinor(94_500L),
            refunds = com.nexora.pos.core.domain.model.MoneyMinor(10_500L),
            netSales = com.nexora.pos.core.domain.model.MoneyMinor(84_000L),
            cogs = com.nexora.pos.core.domain.model.MoneyMinor(54_000L),
            grossProfit = com.nexora.pos.core.domain.model.MoneyMinor(30_000L),
            operatingExpenses = com.nexora.pos.core.domain.model.MoneyMinor(12_000L),
            otherIncome = com.nexora.pos.core.domain.model.MoneyMinor(2_000L),
            netProfit = com.nexora.pos.core.domain.model.MoneyMinor(20_000L)
        )
    )

    @Test
    fun `safe filename builder neutralizes path traversal and tags reprints`() {
        val clean = ReceiptFileNames.buildSafeFileName("NEXORA/SALE", "../S:2026 0001", ".PNG", isReprint = true)
        assertFalse(clean.contains(".."))
        assertFalse(clean.contains("/"))
        assertFalse(clean.contains(" "))
        assertTrue(clean.endsWith("_reprint.png"))
    }

    @Test
    fun `PNG cache export writes valid PNG signature for Burmese receipt`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val res = ReceiptImageExporter.savePngToCache(context, sampleReceipt(isReprint = true), paperWidthMm = 58, isBurmese = true)
        assertTrue(res is NexoraResult.Success)
        val file = (res as NexoraResult.Success).value
        assertTrue(file.exists() && file.length() > 100L)
        val header = file.readBytes().take(8).toByteArray()
        assertEquals(0x89.toByte(), header[0])
        assertEquals('P'.code.toByte(), header[1])
        assertEquals('N'.code.toByte(), header[2])
        assertEquals('G'.code.toByte(), header[3])
    }

    @Test
    fun `PDF report builders and paginator format integer MMK, Yangon dates, and split multi-page expenses`() {
        val periodLines = NexoraPdfExporter.buildPeriodReportLines(samplePeriodReport())
        assertTrue(periodLines.any { it.contains("MMT") })
        assertTrue(periodLines.any { it.contains("NET PROFIT") && it.contains("20,000 Ks") })
        assertTrue(periodLines.any { it.contains("Gross Sales") && it.contains("95,000 Ks") })
        assertTrue(periodLines.any { it.contains("Operating Expenses") && it.contains("12,000 Ks") })
        assertTrue(periodLines.any { it.contains("Other Income") && it.contains("2,000 Ks") })

        // 75 expense entries (228 lines) force multiple A4 pages at ~14pt/line inside 710pt bodyHeight!
        val manyExpenses = (1..75).map { i ->
            ExpenseEntity(
                id = "e$i",
                clientRequestId = "req-e-$i",
                categoryId = "cat-util",
                accountId = "acct-cash",
                title = "Shop Utility Expense #$i",
                amountMinor = 5_000L * i,
                note = "Monthly bill line $i for မီးဖိုချောင်ဆိုင်",
                expenseAtEpochMs = 1_735_000_000_000L + i * 60_000L
            )
        }
        val expectedTotal = (1..75).sumOf { 5_000L * it }
        val expenseLines = NexoraPdfExporter.buildExpenseReportLines(
            periodLabel = "2024-12",
            expenses = manyExpenses,
            categoryNames = mapOf("cat-util" to "Utilities"),
            accountNames = mapOf("acct-cash" to "Cash")
        )
        assertTrue(expenseLines.any { it.contains("Entries: 75") && it.contains("14,250,000 Ks") })
        assertEquals(14_250_000L, expectedTotal)
        assertTrue(expenseLines.any { it.contains("Utilities") && it.contains("Cash") })
        assertTrue(expenseLines.any { it.contains("မီးဖိုချောင်ဆိုင်") })

        val pages = NexoraPdfExporter.paginateLines(expenseLines, bodyHeight = 700) { 14 }
        assertTrue("Expected multi-page output, got ${pages.size}", pages.size >= 4)
        // Zero dropped or duplicated lines across pages
        assertEquals(expenseLines.size, pages.sumOf { it.size })
        assertEquals(expenseLines.first(), pages.first().first())
        assertEquals(expenseLines.last(), pages.last().last())

        // Empty list produces a single clean page
        val emptyPages = NexoraPdfExporter.paginateLines(emptyList(), bodyHeight = 700) { 14 }
        assertEquals(1, emptyPages.size)
        val noExpenseLines = NexoraPdfExporter.buildExpenseReportLines("2024-12", emptyList())
        assertTrue(noExpenseLines.any { it.contains("No operating expenses") })
    }

    @Test
    fun `CSV exporter includes BOM, RFC 4180 escaping, OWASP formula neutralization, and covers all 13 exports`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        // Verify OWASP formula-injection mitigation + RFC 4180 quoting
        assertEquals("'=SUM(A1:A5)", NexoraCsvExporter.escapeTextCell("=SUM(A1:A5)"))
        assertEquals("'+cmd|' /C calc", NexoraCsvExporter.escapeTextCell("+cmd|' /C calc"))
        assertEquals("'-2+3", NexoraCsvExporter.escapeTextCell("-2+3"))
        assertEquals("'@SUM(1)", NexoraCsvExporter.escapeTextCell("@SUM(1)"))
        assertEquals("'\t=1", NexoraCsvExporter.escapeTextCell("\t=1"))
        assertEquals("'\r=1", NexoraCsvExporter.escapeTextCell("\r=1").trim('"'))
        assertEquals("\"hello, \"\"world\"\"\"", NexoraCsvExporter.escapeTextCell("hello, \"world\""))

        val maliciousCsv = NexoraCsvExporter.buildCsv(
            listOf("label", "amountMMK", "active"),
            listOf(
                listOf(NexoraCsvExporter.txt("=HYPERLINK(\"http://evil\")"), NexoraCsvExporter.num(-2500L), NexoraCsvExporter.bool(true))
            )
        )
        assertTrue(maliciousCsv.startsWith("\uFEFF"))
        assertTrue(maliciousCsv.contains("\"'=HYPERLINK(\"\"http://evil\"\")\""))
        assertTrue(maliciousCsv.contains(",-2500,true")) // numeric Long stays unprefixed

        // SAF writer test using local file URI
        val outFile = File(context.cacheDir, "exports/test_saf.csv").apply { parentFile?.mkdirs() }
        val writeRes = NexoraCsvExporter.writeCsvToUri(context.contentResolver, Uri.fromFile(outFile), maliciousCsv)
        assertTrue(writeRes is NexoraResult.Success)
        assertEquals(maliciousCsv, outFile.readText(StandardCharsets.UTF_8))

        // Verify all 13 domain/report export builders emit BOM + header + data row
        val now = 1_735_000_000_000L
        val csvs = listOf(
            NexoraCsvExporter.exportProducts(
                listOf(
                    ProductEntity(
                        id = "p1", productCode = "SKU-1", barcode = "123", name = "Bowl, Large",
                        categoryId = "c1", supplierId = "s1", baseUnitName = "pcs",
                        lastPurchaseCostMinor = 100L, avgCostMinor = 120L,
                        retailPriceMinor = 200L, wholesalePriceMinor = 180L,
                        stockQtyMilli = 5000L, lowStockThresholdMilli = 1000L,
                        createdAtEpochMs = now, updatedAtEpochMs = now
                    )
                )
            ),
            NexoraCsvExporter.exportInventoryMovements(
                listOf(
                    StockMovementEntity(
                        id = "m1", productId = "p1", movementType = "PURCHASE_IN",
                        qtyDeltaMilli = 5000L, unitCostSnapshotMinor = 100L,
                        referenceType = "PO", referenceId = "po1", reason = "Initial",
                        clientRequestId = "r1", createdAtEpochMs = now
                    )
                )
            ),
            NexoraCsvExporter.exportSales(
                listOf(
                    SaleEntity(
                        id = "s1", receiptNo = "S-1", clientRequestId = "r2",
                        customerId = "cu1", customerNameSnapshot = "Aye", priceTier = "RETAIL",
                        subtotalMinor = 1000L, orderDiscountMinor = 0L, taxRateBps = 0L,
                        taxInclusive = false, taxMinor = 0L, totalMinor = 1000L,
                        cashTenderedMinor = 1000L, changeMinor = 0L, paidMinor = 1000L,
                        dueMinor = 0L, totalCogsSnapshotMinor = 500L, status = "COMPLETED",
                        soldAtEpochMs = now
                    )
                )
            ),
            NexoraCsvExporter.exportSaleLines(
                listOf(
                    SaleLineItemEntity(
                        id = "l1", saleId = "s1", productId = "p1",
                        nameSnapshot = "Bowl", codeSnapshot = "SKU-1", unitSnapshot = "pcs",
                        qtyMilli = 1000L, baseQtyMilli = 1000L,
                        unitPriceSnapshotMinor = 1000L, unitCostSnapshotMinor = 500L,
                        lineTotalMinor = 1000L, lineCogsSnapshotMinor = 500L, priceTier = "RETAIL"
                    )
                )
            ),
            NexoraCsvExporter.exportRefunds(
                listOf(
                    RefundEntity(
                        id = "rf1", refundNo = "R-1", clientRequestId = "r3", saleId = "s1",
                        refundTotalMinor = 1000L, cashRefundedMinor = 1000L, creditReducedMinor = 0L,
                        taxReversedMinor = 0L, cogsReversalMinor = 500L, refundAccountId = "acct-cash",
                        restockItems = true, reason = "Damage", refundedAtEpochMs = now
                    )
                )
            ),
            NexoraCsvExporter.exportCustomers(
                listOf(
                    CustomerEntity(
                        id = "cu1", name = "Aye", phone = "091", address = "YGN",
                        allowCredit = true, creditLimitMinor = 50000L, receivableMinor = 1000L,
                        createdAtEpochMs = now, updatedAtEpochMs = now
                    )
                )
            ),
            NexoraCsvExporter.exportCustomerAllocations(
                listOf(CustomerPaymentAllocationEntity("al1", "pay1", "s1", 500L))
            ),
            NexoraCsvExporter.exportSuppliers(
                listOf(
                    SupplierEntity(
                        id = "sup1", name = "ABC", phone = "092", address = "MDY",
                        payableMinor = 10000L, createdAtEpochMs = now, updatedAtEpochMs = now
                    )
                )
            ),
            NexoraCsvExporter.exportPurchaseOrders(
                listOf(
                    PurchaseOrderEntity(
                        id = "po1", poNumber = "PO-1", clientRequestId = "r4", supplierId = "sup1",
                        totalMinor = 10000L, paidMinor = 5000L, dueMinor = 5000L,
                        status = "PARTIAL", purchasedAtEpochMs = now
                    )
                )
            ),
            NexoraCsvExporter.exportExpenses(
                listOf(
                    ExpenseEntity(
                        id = "e1", clientRequestId = "r5", categoryId = "cat1", accountId = "acct-cash",
                        title = "Rent", amountMinor = 50000L, expenseAtEpochMs = now
                    )
                )
            ),
            NexoraCsvExporter.exportFinanceAccounts(
                listOf(
                    FinancialAccountEntity(
                        id = "acct-cash", name = "Cash", type = "CASH",
                        openingBalanceMinor = 0L, currentBalanceMinor = 50000L,
                        createdAtEpochMs = now, updatedAtEpochMs = now
                    )
                )
            ),
            NexoraCsvExporter.exportAccountTransactions(
                listOf(
                    AccountTxnEntity(
                        id = "t1", clientRequestId = "r6", accountId = "acct-cash",
                        txnType = "SALE_PAYMENT", direction = "IN", amountMinor = 1000L,
                        referenceType = "SALE", referenceId = "s1", description = "Cash in",
                        occurredAtEpochMs = now
                    )
                )
            ),
            NexoraCsvExporter.exportPeriodReports(listOf(samplePeriodReport()))
        )
        assertEquals(13, csvs.size)
        csvs.forEach { csv ->
            assertTrue(csv.startsWith("\uFEFF"))
            assertTrue(csv.lines().size >= 2)
        }
    }

    @Test
    fun `share helper creates FileProvider content URIs with read grant and safe MIME types`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val png = File(context.cacheDir, "receipts/share_test.png").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        val pdf = File(context.cacheDir, "exports/share_test.pdf").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(4, 5, 6)) }
        val csv = File(context.cacheDir, "exports/share_test.csv").apply { parentFile?.mkdirs(); writeText("a,b\n1,2") }

        val uri = NexoraShareHelper.contentUriForCacheFile(context, png)
        assertEquals("content", uri.scheme)
        assertEquals("${context.packageName}.fileprovider", uri.authority)

        val pngChooser = NexoraShareHelper.buildSharePngIntent(context, png, "Share PNG")
        val pdfChooser = NexoraShareHelper.buildSharePdfIntent(context, pdf, "Share PDF")
        val csvChooser = NexoraShareHelper.buildShareCsvIntent(context, csv, "Share CSV")

        assertEquals(Intent.ACTION_CHOOSER, pngChooser.action)
        assertTrue((pngChooser.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        @Suppress("DEPRECATION")
        val innerPng = pngChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals("image/png", innerPng.type)
        assertEquals(Intent.ACTION_SEND, innerPng.action)
        assertTrue((innerPng.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        @Suppress("DEPRECATION")
        assertEquals("content", innerPng.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!.scheme)

        @Suppress("DEPRECATION")
        assertEquals("application/pdf", pdfChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!.type)
        @Suppress("DEPRECATION")
        assertEquals("text/csv", csvChooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!.type)
    }
}
