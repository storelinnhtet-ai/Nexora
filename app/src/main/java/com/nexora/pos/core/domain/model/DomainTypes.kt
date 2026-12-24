package com.nexora.pos.core.domain.model

import java.text.NumberFormat
import java.util.Locale

const val DEFAULT_CURRENCY_CODE = "MMK"
const val DEFAULT_MINOR_SCALE = 0
const val DEFAULT_TIMEZONE_ID = "Asia/Yangon"
const val QTY_SCALE_MILLI = 1_000L
const val BPS_SCALE = 10_000L

/** Type-safe integer minor-unit currency value (MMK scale = 0, so 1L = 1 MMK). */
@JvmInline
value class MoneyMinor(val value: Long) : Comparable<MoneyMinor> {
    override fun compareTo(other: MoneyMinor): Int = value.compareTo(other.value)

    operator fun plus(other: MoneyMinor): MoneyMinor = try {
        MoneyMinor(Math.addExact(value, other.value))
    } catch (e: ArithmeticException) {
        throw NexoraOverflowException("MoneyMinor addition overflow", e)
    }

    operator fun minus(other: MoneyMinor): MoneyMinor = try {
        MoneyMinor(Math.subtractExact(value, other.value))
    } catch (e: ArithmeticException) {
        throw NexoraOverflowException("MoneyMinor subtraction overflow", e)
    }

    operator fun unaryMinus(): MoneyMinor = try {
        MoneyMinor(Math.negateExact(value))
    } catch (e: ArithmeticException) {
        throw NexoraOverflowException("MoneyMinor negation overflow", e)
    }

    fun format(currencyCode: String = DEFAULT_CURRENCY_CODE): String {
        val nf = NumberFormat.getIntegerInstance(Locale.US)
        val suffix = if (currencyCode == DEFAULT_CURRENCY_CODE) "Ks" else currencyCode
        return "${nf.format(value)} $suffix"
    }

    companion object {
        val ZERO = MoneyMinor(0L)

        fun parse(raw: String): MoneyMinor? {
            val clean = raw.replace(",", "").replace(" ", "").trim()
            if (clean.isEmpty()) return null
            return clean.toLongOrNull()?.let(::MoneyMinor)
        }
    }
}

/** Type-safe quantity in milli-units (1,000L = 1.000 base unit). */
@JvmInline
value class QtyMilli(val value: Long) : Comparable<QtyMilli> {
    override fun compareTo(other: QtyMilli): Int = value.compareTo(other.value)

    operator fun plus(other: QtyMilli): QtyMilli = try {
        QtyMilli(Math.addExact(value, other.value))
    } catch (e: ArithmeticException) {
        throw NexoraOverflowException("QtyMilli addition overflow", e)
    }

    operator fun minus(other: QtyMilli): QtyMilli = try {
        QtyMilli(Math.subtractExact(value, other.value))
    } catch (e: ArithmeticException) {
        throw NexoraOverflowException("QtyMilli subtraction overflow", e)
    }

    fun format(): String {
        val neg = value < 0L
        val absVal = kotlin.math.abs(value)
        val whole = absVal / QTY_SCALE_MILLI
        val frac = absVal % QTY_SCALE_MILLI
        val prefix = if (neg) "-" else ""
        return if (frac == 0L) "$prefix$whole"
        else "$prefix$whole.${frac.toString().padStart(3, '0').trimEnd('0')}"
    }

    companion object {
        val ZERO = QtyMilli(0L)
        val ONE = QtyMilli(QTY_SCALE_MILLI)

        fun ofWhole(whole: Long): QtyMilli = try {
            QtyMilli(Math.multiplyExact(whole, QTY_SCALE_MILLI))
        } catch (e: ArithmeticException) {
            throw NexoraOverflowException("QtyMilli whole overflow", e)
        }

        fun parse(raw: String): QtyMilli? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null
            val negative = trimmed.startsWith('-')
            val unsigned = if (negative) trimmed.substring(1) else trimmed
            val parts = unsigned.split('.')
            if (parts.size > 2) return null
            val whole = parts[0].toLongOrNull() ?: return null
            val fracMilli = if (parts.size == 2) {
                val frac = parts[1]
                if (frac.isEmpty() || !frac.all(Char::isDigit)) return null
                frac.take(3).padEnd(3, '0').toLong()
            } else 0L
            return try {
                val mag = Math.addExact(Math.multiplyExact(whole, QTY_SCALE_MILLI), fracMilli)
                QtyMilli(if (negative) Math.negateExact(mag) else mag)
            } catch (_: ArithmeticException) {
                null
            }
        }
    }
}

/** Type-safe percentage rate in basis points (10,000L = 100.00%, 500L = 5.00%). */
@JvmInline
value class RateBps(val value: Long) {
    init {
        require(value in 0L..BPS_SCALE) { "RateBps must be between 0 and $BPS_SCALE, got $value" }
    }

    companion object {
        val ZERO = RateBps(0L)
        fun fromWholePercent(percent: Long): RateBps = RateBps(percent * 100L)
    }
}

class NexoraOverflowException(message: String, cause: Throwable? = null) :
    RuntimeException(message, cause)

class NexoraCurrencyException(message: String) : RuntimeException(message)

enum class PriceTier { RETAIL, WHOLESALE }
enum class CostingPolicy { WAC, LAST_PURCHASE_COST }
enum class SaleStatus { COMPLETED, PARTIAL_REFUND, REFUNDED }
enum class PurchaseStatus { UNPAID, PARTIAL, PAID }
enum class AccountType { CASH, KBZ_PAY, WAVE_PAY, BANK, OTHER_MOBILE }
enum class Direction { IN, OUT }
enum class PaymentPurpose { SALE, CUSTOMER_CREDIT, SUPPLIER, REFUND }
enum class StockMovementType {
    OPENING_STOCK,
    PURCHASE_IN,
    SALE_OUT,
    REFUND_RESTOCK,
    MANUAL_IN,
    MANUAL_OUT,
    ADJUSTMENT,
    AUDIT_ADJUSTMENT,
    DAMAGED_WRITE_OFF,
    SUPPLIER_RETURN
}
enum class AccountTxnType {
    OPENING_BALANCE,
    SALE_PAYMENT,
    CUSTOMER_CREDIT_PAYMENT,
    SUPPLIER_PAYMENT,
    REFUND_PAYOUT,
    OPERATING_EXPENSE,
    OTHER_INCOME,
    TRANSFER_OUT,
    TRANSFER_IN,
    RECONCILIATION_ADJUSTMENT,
    SUPPLIER_RETURN_REFUND
}
