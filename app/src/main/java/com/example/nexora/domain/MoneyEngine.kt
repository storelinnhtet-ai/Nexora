package com.example.nexora.domain

import java.text.NumberFormat
import java.util.Locale

/**
 * Strict integer minor-unit financial engine for NEXORA.
 *
 * ZERO Float or Double arithmetic is permitted anywhere in financial calculations.
 * - MMK uses scale = 0 (1 Long = 1 whole Kyat), preventing 100x overflow on wholesale invoices.
 * - Quantities use milli-units (1,000 Long = 1.000 base unit).
 * - Percentages (tax/discount) use basis points (10,000 bps = 100.00%).
 * - All multiplications and additions use checked Long arithmetic via Math.*Exact.
 */
object MoneyEngine {
    const val DEFAULT_CURRENCY_CODE = "MMK"
    const val QTY_SCALE = 1_000L
    const val BPS_SCALE = 10_000L

    fun addExact(a: Long, b: Long): Long = try {
        Math.addExact(a, b)
    } catch (e: ArithmeticException) {
        throw FinancialOverflowException("Addition overflow: $a + $b", e)
    }

    fun subtractExact(a: Long, b: Long): Long = try {
        Math.subtractExact(a, b)
    } catch (e: ArithmeticException) {
        throw FinancialOverflowException("Subtraction overflow: $a - $b", e)
    }

    fun multiplyExact(a: Long, b: Long): Long = try {
        Math.multiplyExact(a, b)
    } catch (e: ArithmeticException) {
        throw FinancialOverflowException("Multiplication overflow: $a * $b", e)
    }

    /**
     * Computes (value * numerator) / denominator using Half-Up rounding without floating-point math.
     * Supports negative inputs symmetrically (away from zero on exact half).
     */
    fun mulDivHalfUp(value: Long, numerator: Long, denominator: Long): Long {
        require(denominator > 0L) { "Denominator must be positive, got $denominator" }
        val product = try {
            java.math.BigInteger.valueOf(value)
                .multiply(java.math.BigInteger.valueOf(numerator))
        } catch (e: ArithmeticException) {
            throw FinancialOverflowException("Intermediate overflow in mulDivHalfUp", e)
        }
        val denom = java.math.BigInteger.valueOf(denominator)
        val half = denom.divide(java.math.BigInteger.valueOf(2L))
        val isNegative = product.signum() < 0
        val absProduct = product.abs()
        val (quotient, remainder) = absProduct.divideAndRemainder(denom)
        val shouldRoundUp = remainder.multiply(java.math.BigInteger.valueOf(2L)) >= denom
        val roundedAbs = if (shouldRoundUp || (denominator % 2L == 0L && remainder >= half && remainder.multiply(java.math.BigInteger.valueOf(2L)) == denom)) {
            quotient.add(java.math.BigInteger.ONE)
        } else {
            quotient
        }
        val signed = if (isNegative) roundedAbs.negate() else roundedAbs
        return try {
            signed.longValueExact()
        } catch (e: ArithmeticException) {
            throw FinancialOverflowException("Result overflow in mulDivHalfUp: $signed", e)
        }
    }

    fun lineGrossMinor(unitPriceMinor: Long, qtyMilli: Long): Long {
        require(unitPriceMinor >= 0L) { "Unit price cannot be negative" }
        require(qtyMilli >= 0L) { "Quantity cannot be negative" }
        return mulDivHalfUp(unitPriceMinor, qtyMilli, QTY_SCALE)
    }

    fun percentMinor(baseMinor: Long, rateBps: Long): Long {
        require(baseMinor >= 0L) { "Base amount cannot be negative" }
        require(rateBps in 0L..BPS_SCALE) { "Rate bps must be between 0 and $BPS_SCALE" }
        return mulDivHalfUp(baseMinor, rateBps, BPS_SCALE)
    }

    fun computeTaxExclusive(taxableMinor: Long, taxRateBps: Long): Long {
        if (taxRateBps <= 0L || taxableMinor <= 0L) return 0L
        return mulDivHalfUp(taxableMinor, taxRateBps, BPS_SCALE)
    }

    fun computeTaxInclusive(grossWithTaxMinor: Long, taxRateBps: Long): Long {
        if (taxRateBps <= 0L || grossWithTaxMinor <= 0L) return 0L
        return mulDivHalfUp(grossWithTaxMinor, taxRateBps, addExact(BPS_SCALE, taxRateBps))
    }

    fun computeLineTotal(
        unitPriceMinor: Long,
        qtyMilli: Long,
        lineDiscountMinor: Long,
        unitCostSnapshotMinor: Long
    ): LineCalculation {
        val gross = lineGrossMinor(unitPriceMinor, qtyMilli)
        require(lineDiscountMinor in 0L..gross) { "Discount ($lineDiscountMinor) exceeds gross ($gross)" }
        val net = subtractExact(gross, lineDiscountMinor)
        val cogs = lineGrossMinor(unitCostSnapshotMinor.coerceAtLeast(0L), qtyMilli)
        return LineCalculation(
            grossMinor = gross,
            discountMinor = lineDiscountMinor,
            netMinor = net,
            cogsMinor = cogs
        )
    }

    fun computeInvoiceSummary(
        lineNetsMinor: List<Long>,
        orderDiscountMinor: Long,
        taxRateBps: Long,
        taxEnabled: Boolean,
        taxInclusive: Boolean
    ): InvoiceCalculation {
        var subtotal = 0L
        for (lineNet in lineNetsMinor) {
            subtotal = addExact(subtotal, lineNet)
        }
        require(orderDiscountMinor in 0L..subtotal) { "Order discount exceeds subtotal" }
        val netAfterDiscount = subtractExact(subtotal, orderDiscountMinor)
        val taxMinor = if (!taxEnabled || taxRateBps <= 0L) {
            0L
        } else if (taxInclusive) {
            computeTaxInclusive(netAfterDiscount, taxRateBps)
        } else {
            computeTaxExclusive(netAfterDiscount, taxRateBps)
        }
        val totalMinor = if (!taxEnabled || taxInclusive) {
            netAfterDiscount
        } else {
            addExact(netAfterDiscount, taxMinor)
        }
        return InvoiceCalculation(
            subtotalMinor = subtotal,
            orderDiscountMinor = orderDiscountMinor,
            taxMinor = taxMinor,
            totalMinor = totalMinor
        )
    }

    fun computeProfitLoss(
        totalSalesMinor: Long,
        refundsMinor: Long,
        cogsMinor: Long,
        operatingExpensesMinor: Long
    ): ProfitLossSummary {
        val netSales = subtractExact(totalSalesMinor, refundsMinor)
        val grossProfit = subtractExact(netSales, cogsMinor)
        val netProfit = subtractExact(grossProfit, operatingExpensesMinor)
        return ProfitLossSummary(
            totalSalesMinor = totalSalesMinor,
            refundsMinor = refundsMinor,
            netSalesMinor = netSales,
            cogsMinor = cogsMinor,
            grossProfitMinor = grossProfit,
            operatingExpensesMinor = operatingExpensesMinor,
            netProfitMinor = netProfit
        )
    }

    fun assertSameCurrency(expected: String, actual: String) {
        if (expected != actual) {
            throw CurrencyMismatchException("Currency mismatch: expected $expected, got $actual")
        }
    }

    fun formatMoney(amountMinor: Long, currencyCode: String = DEFAULT_CURRENCY_CODE): String {
        val nf = NumberFormat.getIntegerInstance(Locale.US)
        val suffix = if (currencyCode == "MMK") "Ks" else currencyCode
        return "${nf.format(amountMinor)} $suffix"
    }

    fun formatQty(qtyMilli: Long): String {
        val negative = qtyMilli < 0L
        val absVal = kotlin.math.abs(qtyMilli)
        val whole = absVal / QTY_SCALE
        val frac = absVal % QTY_SCALE
        val prefix = if (negative) "-" else ""
        if (frac == 0L) return "$prefix$whole"
        val fracStr = frac.toString().padStart(3, '0').trimEnd('0')
        return "$prefix$whole.$fracStr"
    }

    /** Parses decimal quantity text into milli-units strictly without Double/Float. */
    fun parseQtyMilli(input: String): Long? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split('.')
        if (parts.size > 2) return null
        val whole = parts[0].toLongOrNull() ?: return null
        if (whole < 0L) return null
        val fracMilli = if (parts.size == 2) {
            val raw = parts[1]
            if (raw.isEmpty() || !raw.all { it.isDigit() }) return null
            raw.take(3).padEnd(3, '0').toLong()
        } else {
            0L
        }
        return try {
            addExact(multiplyExact(whole, QTY_SCALE), fracMilli)
        } catch (_: FinancialOverflowException) {
            null
        }
    }

    /** Parses whole MMK integer string (allowing commas/spaces) into Long safely. */
    fun parseMoneyMinor(input: String): Long? {
        val clean = input.replace(",", "").replace(" ", "").trim()
        if (clean.isEmpty()) return null
        return clean.toLongOrNull()
    }
}

data class LineCalculation(
    val grossMinor: Long,
    val discountMinor: Long,
    val netMinor: Long,
    val cogsMinor: Long
)

data class InvoiceCalculation(
    val subtotalMinor: Long,
    val orderDiscountMinor: Long,
    val taxMinor: Long,
    val totalMinor: Long
)

data class ProfitLossSummary(
    val totalSalesMinor: Long,
    val refundsMinor: Long,
    val netSalesMinor: Long,
    val cogsMinor: Long,
    val grossProfitMinor: Long,
    val operatingExpensesMinor: Long,
    val netProfitMinor: Long
)
