package com.nexora.pos.core.data.receipt

import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.DEFAULT_TIMEZONE_ID
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.QtyMilli
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class ReceiptType { SALE, REFUND }

data class ReceiptLine(
    val productName: String,
    val sku: String,
    val unitName: String,
    val qtyMilli: Long,
    val unitPriceMinor: Long,
    val lineDiscountMinor: Long,
    val allocatedOrderDiscountMinor: Long,
    val lineTaxMinor: Long,
    val lineTotalMinor: Long,
    val restocked: Boolean? = null
)

data class ReceiptPaymentLine(
    val accountName: String,
    val amountMinor: Long
)

data class ReceiptDocument(
    val type: ReceiptType,
    val receiptNo: String,
    val originalReceiptNo: String? = null,
    val isReprint: Boolean,
    val issuedAtEpochMs: Long,
    val formattedDateTimeYangon: String,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val businessName: String,
    val businessDescription: String,
    val businessPhone: String,
    val businessAddress: String,
    val footerText: String,
    val customerName: String? = null,
    val customerPhone: String? = null,
    val lines: List<ReceiptLine>,
    val subtotalMinor: Long,
    val orderDiscountMinor: Long,
    val taxRateBps: Long,
    val taxInclusive: Boolean,
    val taxMinor: Long,
    val totalMinor: Long,
    val payments: List<ReceiptPaymentLine>,
    val cashTenderedMinor: Long,
    val changeMinor: Long,
    val paidMinor: Long,
    val dueMinor: Long,
    val creditReducedMinor: Long = 0L,
    val cashRefundedMinor: Long = 0L,
    val customerReceivableBalanceMinor: Long? = null,
    val refundReason: String? = null,
    val note: String = ""
)

object ReceiptTimeFormatter {
    fun formatYangon(
        epochMs: Long,
        datePattern: String = "yyyy-MM-dd",
        timePattern: String = "HH:mm"
    ): String {
        val sdf = SimpleDateFormat("$datePattern $timePattern", Locale.US).apply {
            timeZone = TimeZone.getTimeZone(DEFAULT_TIMEZONE_ID)
        }
        return sdf.format(Date(epochMs)) + " MMT"
    }

    fun formatYangon(
        epochMs: Long,
        dateFormat: com.nexora.pos.core.datastore.DateDisplayFormat,
        timeFormat: com.nexora.pos.core.datastore.TimeDisplayFormat
    ): String = formatYangon(epochMs, dateFormat.pattern, timeFormat.pattern)
}

object ReceiptTextFormatter {

    fun lineWidthForPaper(paperWidthMm: Int): Int = if (paperWidthMm == 80) 48 else 32

    fun formatPlainText(
        doc: ReceiptDocument,
        paperWidthMm: Int = 58,
        isBurmese: Boolean = true
    ): String {
        val width = lineWidthForPaper(paperWidthMm)
        val sep = "-".repeat(width)
        val eqSep = "=".repeat(width)
        val t: (String, String) -> String = { my, en -> if (isBurmese) my else en }
        val money: (Long) -> String = { MoneyMinor(it).format(doc.currencyCode) }

        val sb = StringBuilder()
        fun center(text: String) {
            val clean = text.trim()
            if (clean.length >= width) {
                sb.appendLine(clean)
            } else {
                val pad = (width - clean.length) / 2
                sb.appendLine(" ".repeat(pad) + clean)
            }
        }
        fun kv(left: String, right: String) {
            val gap = width - left.length - right.length
            if (gap >= 1) {
                sb.appendLine(left + " ".repeat(gap) + right)
            } else {
                sb.appendLine(left)
                sb.appendLine(right.padStart(width))
            }
        }

        center(doc.businessName)
        if (doc.businessPhone.isNotBlank()) center(doc.businessPhone)
        if (doc.businessAddress.isNotBlank()) center(doc.businessAddress)
        sb.appendLine(eqSep)

        val headerTitle = when {
            doc.type == ReceiptType.REFUND && doc.isReprint -> t("ပြန်အမ်းပြေစာ (မိတ္တူ)", "REFUND RECEIPT (REPRINT)")
            doc.type == ReceiptType.REFUND -> t("ပြန်အမ်းပြေစာ", "REFUND RECEIPT")
            doc.isReprint -> t("အရောင်းပြေစာ (မိတ္တူ)", "SALE RECEIPT (REPRINT)")
            else -> t("အရောင်းပြေစာ", "SALE RECEIPT")
        }
        center(headerTitle)
        kv(t("ပြေစာအမှတ်", "No"), doc.receiptNo)
        if (!doc.originalReceiptNo.isNullOrBlank()) {
            kv(t("မူရင်းပြေစာ", "Orig"), doc.originalReceiptNo)
        }
        kv(t("ရက်စွဲ", "Date"), doc.formattedDateTimeYangon)
        if (!doc.customerName.isNullOrBlank()) {
            kv(t("ဝယ်ယူသူ", "Customer"), doc.customerName)
        }
        sb.appendLine(sep)

        for (line in doc.lines) {
            sb.appendLine("${line.productName} (${line.sku})")
            val qtyStr = "${QtyMilli(line.qtyMilli).format()} ${line.unitName}"
            val priceStr = money(line.unitPriceMinor)
            val totalStr = money(line.lineTotalMinor)
            kv("  $qtyStr x $priceStr", totalStr)
            if (line.lineDiscountMinor > 0L) {
                kv("  ${t("လျှော့ဈေး", "Line Disc")}", "-${money(line.lineDiscountMinor)}")
            }
            if (line.allocatedOrderDiscountMinor > 0L) {
                kv("  ${t("ဘောက်ချာလျှော့", "Order Disc")}", "-${money(line.allocatedOrderDiscountMinor)}")
            }
            if (line.restocked != null) {
                val status = if (line.restocked) t("ပစ္စည်းပြန်သွင်း", "Restocked") else t("ပစ္စည်းမသွင်း", "Not restocked")
                sb.appendLine("  [$status]")
            }
        }
        sb.appendLine(sep)

        if (doc.type == ReceiptType.SALE) {
            kv(t("စုစုပေါင်း", "Subtotal"), money(doc.subtotalMinor))
            if (doc.orderDiscountMinor > 0L) {
                kv(t("လျှော့ဈေး", "Discount"), "-${money(doc.orderDiscountMinor)}")
            }
            if (doc.taxMinor > 0L) {
                val taxLabel = if (doc.taxInclusive) {
                    t("အခွန် (ပါဝင်)", "Tax (Incl)")
                } else {
                    t("အခွန်", "Tax")
                }
                kv(taxLabel, money(doc.taxMinor))
            }
            sb.appendLine(eqSep)
            kv(t("ကျသင့်ငွေ", "TOTAL"), money(doc.totalMinor))
            sb.appendLine(sep)
            for (p in doc.payments) {
                kv(p.accountName, money(p.amountMinor))
            }
            if (doc.cashTenderedMinor > 0L) {
                kv(t("ပေးငွေ", "Cash Tendered"), money(doc.cashTenderedMinor))
                kv(t("ပြန်အမ်းငွေ", "Change"), money(doc.changeMinor))
            }
            if (doc.dueMinor > 0L) {
                kv(t("ကျန်ငွေ (အကြွေး)", "Due"), money(doc.dueMinor))
            }
            if (doc.customerReceivableBalanceMinor != null) {
                kv(t("စုစုပေါင်းအကြွေး", "Balance"), money(doc.customerReceivableBalanceMinor))
            }
        } else {
            if (!doc.refundReason.isNullOrBlank()) {
                sb.appendLine("${t("အကြောင်းရင်း", "Reason")}: ${doc.refundReason}")
            }
            if (doc.taxMinor > 0L) {
                kv(t("ပြန်အမ်းအခွန်", "Tax Reversed"), money(doc.taxMinor))
            }
            sb.appendLine(eqSep)
            kv(t("ပြန်အမ်းစုစုပေါင်း", "REFUND TOTAL"), money(doc.totalMinor))
            if (doc.creditReducedMinor > 0L) {
                kv(t("အကြွေးလျှော့", "Credit Reduced"), money(doc.creditReducedMinor))
            }
            if (doc.cashRefundedMinor > 0L) {
                kv(t("ငွေသားပြန်အမ်း", "Cash Refunded"), money(doc.cashRefundedMinor))
            }
        }

        sb.appendLine(eqSep)
        if (doc.footerText.isNotBlank()) center(doc.footerText)
        return sb.toString().trimEnd()
    }
}
