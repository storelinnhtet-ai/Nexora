package com.nexora.pos.core.domain.engine

import com.nexora.pos.core.common.CreditViolationReason
import com.nexora.pos.core.domain.model.BPS_SCALE
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.NexoraCurrencyException
import com.nexora.pos.core.domain.model.NexoraOverflowException
import com.nexora.pos.core.domain.model.QTY_SCALE_MILLI
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import java.math.BigInteger

data class InvoiceLineInput(
    val unitPrice: MoneyMinor,
    val qty: QtyMilli,
    val lineDiscount: MoneyMinor = MoneyMinor.ZERO,
    val baseQty: QtyMilli = qty,
    val unitCostSnapshot: MoneyMinor = MoneyMinor.ZERO
)

data class ComputedInvoiceLine(
    val gross: MoneyMinor,
    val lineDiscount: MoneyMinor,
    val netBeforeOrderDiscount: MoneyMinor,
    val allocatedOrderDiscount: MoneyMinor,
    val netTaxable: MoneyMinor,
    val allocatedTax: MoneyMinor,
    val finalTotal: MoneyMinor,
    val cogsSnapshot: MoneyMinor
)

data class ComputedInvoice(
    val lines: List<ComputedInvoiceLine>,
    val subtotal: MoneyMinor,
    val orderDiscount: MoneyMinor,
    val taxTotal: MoneyMinor,
    val grandTotal: MoneyMinor,
    val totalCogsSnapshot: MoneyMinor
)

data class ProfitLossStatement(
    val totalSales: MoneyMinor,
    val refunds: MoneyMinor,
    val netSales: MoneyMinor,
    val cogs: MoneyMinor,
    val grossProfit: MoneyMinor,
    val operatingExpenses: MoneyMinor,
    val shrinkage: MoneyMinor = MoneyMinor.ZERO,
    val otherIncome: MoneyMinor = MoneyMinor.ZERO,
    val netProfit: MoneyMinor
)

data class OpenInvoice(
    val id: String,
    val issuedAtEpochMs: Long,
    val due: MoneyMinor
)

data class InvoiceAllocation(
    val invoiceId: String,
    val allocated: MoneyMinor
)

/**
 * Pure-Kotlin, zero-Float/Double financial calculation engine for NEXORA.
 *
 * Guarantees:
 * - Symmetric Half-Up integer rounding via BigInteger intermediates.
 * - Checked Long arithmetic throwing NexoraOverflowException on overflow.
 * - Largest-remainder allocation so Σ line shares == invoice header total EXACTLY to 1 MMK.
 * - Moving Weighted Average Cost (WAC) integer computation.
 * - Exact final-unit refund clamping preventing 1 MMK drift across partial refunds.
 * - FIFO payment allocation for customer receivables & supplier payables.
 */
object FinancialEngine {

    fun mulDivHalfUp(value: Long, numerator: Long, denominator: Long): Long {
        require(denominator > 0L) { "Denominator must be positive, got $denominator" }
        val prod = BigInteger.valueOf(value).multiply(BigInteger.valueOf(numerator))
        val denom = BigInteger.valueOf(denominator)
        val negative = prod.signum() < 0
        val absProd = prod.abs()
        val (q, r) = absProd.divideAndRemainder(denom)
        val roundedAbs = if (r.multiply(BigInteger.valueOf(2L)) >= denom) q.add(BigInteger.ONE) else q
        val signed = if (negative) roundedAbs.negate() else roundedAbs
        return try {
            signed.longValueExact()
        } catch (e: ArithmeticException) {
            throw NexoraOverflowException("mulDivHalfUp result overflow: $signed", e)
        }
    }

    fun lineAmount(unitPrice: MoneyMinor, qty: QtyMilli): MoneyMinor {
        require(unitPrice.value >= 0L) { "Unit price cannot be negative" }
        require(qty.value >= 0L) { "Quantity cannot be negative" }
        return MoneyMinor(mulDivHalfUp(unitPrice.value, qty.value, QTY_SCALE_MILLI))
    }

    fun computeTaxExclusive(taxable: MoneyMinor, rate: RateBps): MoneyMinor {
        if (taxable.value <= 0L || rate.value <= 0L) return MoneyMinor.ZERO
        return MoneyMinor(mulDivHalfUp(taxable.value, rate.value, BPS_SCALE))
    }

    fun computeTaxInclusive(grossWithTax: MoneyMinor, rate: RateBps): MoneyMinor {
        if (grossWithTax.value <= 0L || rate.value <= 0L) return MoneyMinor.ZERO
        val denom = try {
            Math.addExact(BPS_SCALE, rate.value)
        } catch (e: ArithmeticException) {
            throw NexoraOverflowException("Tax denominator overflow", e)
        }
        return MoneyMinor(mulDivHalfUp(grossWithTax.value, rate.value, denom))
    }

    /**
     * Distributes [totalToAllocate] proportionally across [weights] using Largest Remainder method.
     * Invariant: result.sumOf { it.value } == totalToAllocate.value (when weights sum > 0).
     */
    fun allocateByWeight(totalToAllocate: MoneyMinor, weights: List<Long>): List<MoneyMinor> {
        require(totalToAllocate.value >= 0L) { "Total to allocate cannot be negative" }
        if (weights.isEmpty()) return emptyList()
        if (totalToAllocate.value == 0L) return List(weights.size) { MoneyMinor.ZERO }
        val totalWeight = weights.fold(BigInteger.ZERO) { acc, w ->
            require(w >= 0L) { "Weight cannot be negative" }
            acc.add(BigInteger.valueOf(w))
        }
        if (totalWeight.signum() == 0) return List(weights.size) { MoneyMinor.ZERO }

        val target = BigInteger.valueOf(totalToAllocate.value)
        val baseShares = LongArray(weights.size)
        val remainders = ArrayList<Pair<Int, BigInteger>>(weights.size)
        var assigned = 0L

        for (i in weights.indices) {
            val numerator = target.multiply(BigInteger.valueOf(weights[i]))
            val (q, r) = numerator.divideAndRemainder(totalWeight)
            val floorShare = q.longValueExact()
            baseShares[i] = floorShare
            assigned = Math.addExact(assigned, floorShare)
            remainders.add(i to r)
        }

        val leftOver = totalToAllocate.value - assigned
        if (leftOver > 0L) {
            val ordered = remainders.sortedWith(
                compareByDescending<Pair<Int, BigInteger>> { it.second }.thenBy { it.first }
            )
            for (k in 0 until leftOver.toInt()) {
                val idx = ordered[k].first
                baseShares[idx] = Math.addExact(baseShares[idx], 1L)
            }
        }
        return baseShares.map(::MoneyMinor)
    }

    /** Full invoice calculation with exact line-level order discount and tax allocation. */
    fun computeInvoice(
        lines: List<InvoiceLineInput>,
        orderDiscount: MoneyMinor,
        taxEnabled: Boolean,
        taxRate: RateBps,
        taxInclusive: Boolean
    ): ComputedInvoice {
        require(lines.isNotEmpty()) { "Invoice must have at least one line" }
        val grossList = lines.map { lineAmount(it.unitPrice, it.qty) }
        val netBeforeOrder = lines.mapIndexed { idx, line ->
            require(line.lineDiscount.value in 0L..grossList[idx].value) {
                "Line discount exceeds gross at index $idx"
            }
            grossList[idx] - line.lineDiscount
        }
        val subtotal = netBeforeOrder.fold(MoneyMinor.ZERO) { acc, m -> acc + m }
        require(orderDiscount.value in 0L..subtotal.value) {
            "Order discount (${orderDiscount.value}) exceeds subtotal (${subtotal.value})"
        }

        val netAfterOrderTotal = subtotal - orderDiscount
        val taxTotal = if (!taxEnabled || taxRate.value <= 0L) {
            MoneyMinor.ZERO
        } else if (taxInclusive) {
            computeTaxInclusive(netAfterOrderTotal, taxRate)
        } else {
            computeTaxExclusive(netAfterOrderTotal, taxRate)
        }
        val grandTotal = if (!taxEnabled || taxInclusive) netAfterOrderTotal else netAfterOrderTotal + taxTotal

        val discShares = allocateByWeight(orderDiscount, netBeforeOrder.map { it.value })
        val taxablePerLine = netBeforeOrder.mapIndexed { idx, n -> n - discShares[idx] }
        val taxShares = allocateByWeight(taxTotal, taxablePerLine.map { it.value })

        var totalCogs = MoneyMinor.ZERO
        val computedLines = lines.mapIndexed { idx, line ->
            val cogs = lineAmount(line.unitCostSnapshot, line.baseQty)
            totalCogs += cogs
            val finalLine = if (!taxEnabled || taxInclusive) {
                taxablePerLine[idx]
            } else {
                taxablePerLine[idx] + taxShares[idx]
            }
            ComputedInvoiceLine(
                gross = grossList[idx],
                lineDiscount = line.lineDiscount,
                netBeforeOrderDiscount = netBeforeOrder[idx],
                allocatedOrderDiscount = discShares[idx],
                netTaxable = taxablePerLine[idx],
                allocatedTax = taxShares[idx],
                finalTotal = finalLine,
                cogsSnapshot = cogs
            )
        }

        return ComputedInvoice(
            lines = computedLines,
            subtotal = subtotal,
            orderDiscount = orderDiscount,
            taxTotal = taxTotal,
            grandTotal = grandTotal,
            totalCogsSnapshot = totalCogs
        )
    }

    /** Moving Weighted Average Cost (WAC) on stock-in. */
    fun computeWeightedAverageCost(
        existingQty: QtyMilli,
        existingAvgCost: MoneyMinor,
        receivedQty: QtyMilli,
        receivedUnitCost: MoneyMinor
    ): MoneyMinor {
        require(receivedQty.value > 0L) { "Received quantity must be positive" }
        require(receivedUnitCost.value >= 0L) { "Received cost cannot be negative" }
        if (existingQty.value <= 0L) return receivedUnitCost

        val oldVal = BigInteger.valueOf(existingQty.value).multiply(BigInteger.valueOf(existingAvgCost.value))
        val newVal = BigInteger.valueOf(receivedQty.value).multiply(BigInteger.valueOf(receivedUnitCost.value))
        val totalVal = oldVal.add(newVal)
        val totalQty = BigInteger.valueOf(existingQty.value).add(BigInteger.valueOf(receivedQty.value))
        val (q, r) = totalVal.divideAndRemainder(totalQty)
        val rounded = if (r.multiply(BigInteger.valueOf(2L)) >= totalQty) q.add(BigInteger.ONE) else q
        return try {
            MoneyMinor(rounded.longValueExact())
        } catch (e: ArithmeticException) {
            throw NexoraOverflowException("WAC overflow", e)
        }
    }

    /**
     * Exact sequential partial refund calculator.
     * Ensures refunding remaining quantity claims the exact residual amount (zero 1 MMK drift).
     */
    fun computeSequentialRefundAmount(
        originalLineTotal: MoneyMinor,
        originalBaseQty: QtyMilli,
        alreadyRefundedBaseQty: QtyMilli,
        alreadyRefundedAmount: MoneyMinor,
        refundBaseQty: QtyMilli
    ): MoneyMinor {
        require(refundBaseQty.value > 0L) { "Refund quantity must be positive" }
        val remainingQty = originalBaseQty - alreadyRefundedBaseQty
        require(refundBaseQty.value <= remainingQty.value) { "Refund quantity exceeds remaining" }
        if (refundBaseQty.value == remainingQty.value) {
            return (originalLineTotal - alreadyRefundedAmount).let {
                if (it.value < 0L) MoneyMinor.ZERO else it
            }
        }
        return MoneyMinor(mulDivHalfUp(originalLineTotal.value, refundBaseQty.value, originalBaseQty.value))
    }

    /** FIFO allocation across open invoices (oldest first). */
    fun allocateFifo(
        paymentAmount: MoneyMinor,
        openInvoices: List<OpenInvoice>
    ): List<InvoiceAllocation> {
        require(paymentAmount.value > 0L) { "Payment amount must be positive" }
        var remaining = paymentAmount.value
        val result = mutableListOf<InvoiceAllocation>()
        for (inv in openInvoices.sortedBy { it.issuedAtEpochMs }) {
            if (remaining <= 0L) break
            if (inv.due.value <= 0L) continue
            val applied = minOf(remaining, inv.due.value)
            result.add(InvoiceAllocation(inv.id, MoneyMinor(applied)))
            remaining -= applied
        }
        return result
    }

    fun computeProfitLoss(
        totalSales: MoneyMinor,
        refunds: MoneyMinor,
        cogs: MoneyMinor,
        operatingExpenses: MoneyMinor,
        shrinkage: MoneyMinor = MoneyMinor.ZERO,
        otherIncome: MoneyMinor = MoneyMinor.ZERO
    ): ProfitLossStatement {
        val netSales = totalSales - refunds
        val grossProfit = netSales - cogs
        val netProfit = grossProfit - operatingExpenses - shrinkage + otherIncome
        return ProfitLossStatement(
            totalSales = totalSales,
            refunds = refunds,
            netSales = netSales,
            cogs = cogs,
            grossProfit = grossProfit,
            operatingExpenses = operatingExpenses,
            shrinkage = shrinkage,
            otherIncome = otherIncome,
            netProfit = netProfit
        )
    }

    /** Returns change due to customer for cash tender >= applied payment. */
    fun computeCashChange(appliedPayment: MoneyMinor, tendered: MoneyMinor): MoneyMinor {
        require(appliedPayment.value >= 0L) { "Applied payment cannot be negative" }
        require(tendered.value >= appliedPayment.value) { "Cash tendered cannot be less than applied payment" }
        return tendered - appliedPayment
    }

    /** Validates whether a customer may carry [newDue] on top of [currentReceivable]. */
    fun validateCustomerCredit(
        hasCustomer: Boolean,
        allowCredit: Boolean,
        creditLimit: MoneyMinor?,
        currentReceivable: MoneyMinor,
        newDue: MoneyMinor
    ): CreditViolationReason? {
        if (newDue.value <= 0L) return null
        if (!hasCustomer || !allowCredit) return CreditViolationReason.CUSTOMER_REQUIRED
        if (creditLimit != null && (currentReceivable + newDue) > creditLimit) {
            return CreditViolationReason.LIMIT_EXCEEDED
        }
        return null
    }

    fun assertSameCurrency(expected: String, actual: String) {
        if (expected != actual) {
            throw NexoraCurrencyException("Currency mismatch: $expected != $actual")
        }
    }
}
