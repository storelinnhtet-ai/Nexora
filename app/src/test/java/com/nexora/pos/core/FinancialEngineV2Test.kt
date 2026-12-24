package com.nexora.pos.core

import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.CreditViolationReason
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.LogLevel
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.engine.InvoiceLineInput
import com.nexora.pos.core.domain.engine.OpenInvoice
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.NexoraCurrencyException
import com.nexora.pos.core.domain.model.NexoraOverflowException
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class FinancialEngineV2Test {

    // ─── Value Type Tests ────────────────────────────────────────────────────

    @Test
    fun `MoneyMinor parse, format, and overflow protection`() {
        assertEquals(MoneyMinor(12500L), MoneyMinor.parse("12,500"))
        assertEquals(MoneyMinor(500L), MoneyMinor.parse(" 500 "))
        assertNull(MoneyMinor.parse("abc"))
        assertNull(MoneyMinor.parse(""))
        assertEquals("15,000 Ks", MoneyMinor(15000L).format())
        assertEquals("15,000 USD", MoneyMinor(15000L).format("USD"))

        val max = MoneyMinor(Long.MAX_VALUE)
        assertThrowsOverflow { max + MoneyMinor(1L) }
        val min = MoneyMinor(Long.MIN_VALUE)
        assertThrowsOverflow { min - MoneyMinor(1L) }
        assertThrowsOverflow { -min }
    }

    @Test
    fun `QtyMilli parse, format, and overflow protection`() {
        assertEquals(QtyMilli(2500L), QtyMilli.parse("2.5"))
        assertEquals(QtyMilli(1005L), QtyMilli.parse("1.005"))
        assertEquals(QtyMilli(3000L), QtyMilli.parse("3"))
        assertEquals(QtyMilli(-1250L), QtyMilli.parse("-1.25"))
        assertNull(QtyMilli.parse("1.2.3"))
        assertNull(QtyMilli.parse("1."))
        assertEquals("2.5", QtyMilli(2500L).format())
        assertEquals("3", QtyMilli(3000L).format())
        assertEquals("-1.05", QtyMilli(-1050L).format())

        assertThrowsOverflow { QtyMilli.ofWhole(Long.MAX_VALUE) }
        assertThrowsOverflow { QtyMilli(Long.MAX_VALUE) + QtyMilli(1L) }
        assertThrowsOverflow { QtyMilli(Long.MIN_VALUE) - QtyMilli(1L) }
    }

    @Test
    fun `RateBps validates range 0 to 10000`() {
        assertEquals(0L, RateBps.ZERO.value)
        assertEquals(500L, RateBps.fromWholePercent(5L).value)
        assertEquals(10000L, RateBps(10000L).value)
        var threw = false
        try {
            RateBps(10001L)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    // ─── Rounding & Largest-Remainder Allocation ─────────────────────────────

    @Test
    fun `mulDivHalfUp rounds symmetrically half up without floating point`() {
        // 5 / 2 = 2.5 -> 3
        assertEquals(3L, FinancialEngine.mulDivHalfUp(5L, 1L, 2L))
        // -5 / 2 = -2.5 -> -3
        assertEquals(-3L, FinancialEngine.mulDivHalfUp(-5L, 1L, 2L))
        // 1 / 3 = 0.333 -> 0
        assertEquals(0L, FinancialEngine.mulDivHalfUp(1L, 1L, 3L))
        // 2 / 3 = 0.666 -> 1
        assertEquals(1L, FinancialEngine.mulDivHalfUp(2L, 1L, 3L))
    }

    @Test
    fun `allocateByWeight guarantees exact sum invariant`() {
        val shares = FinancialEngine.allocateByWeight(
            totalToAllocate = MoneyMinor(100L),
            weights = listOf(1L, 1L, 1L)
        )
        assertEquals(listOf(MoneyMinor(34L), MoneyMinor(33L), MoneyMinor(33L)), shares)
        assertEquals(100L, shares.sumOf { it.value })

        val weighted = FinancialEngine.allocateByWeight(
            totalToAllocate = MoneyMinor(1001L),
            weights = listOf(3000L, 7000L, 5000L)
        )
        assertEquals(1001L, weighted.sumOf { it.value })

        val zeroWeights = FinancialEngine.allocateByWeight(MoneyMinor(50L), listOf(0L, 0L))
        assertEquals(listOf(MoneyMinor.ZERO, MoneyMinor.ZERO), zeroWeights)
    }

    // ─── Invoice Line-Level Discount & Tax Parity ────────────────────────────

    @Test
    fun `computeInvoice exclusive tax reconciles line sums with header totals`() {
        val invoice = FinancialEngine.computeInvoice(
            lines = listOf(
                InvoiceLineInput(
                    unitPrice = MoneyMinor(1000L),
                    qty = QtyMilli.ofWhole(3),
                    lineDiscount = MoneyMinor(100L),
                    unitCostSnapshot = MoneyMinor(600L)
                ),
                InvoiceLineInput(
                    unitPrice = MoneyMinor(2500L),
                    qty = QtyMilli(1500L), // 1.5
                    lineDiscount = MoneyMinor.ZERO,
                    unitCostSnapshot = MoneyMinor(1500L)
                )
            ),
            orderDiscount = MoneyMinor(333L),
            taxEnabled = true,
            taxRate = RateBps.fromWholePercent(5L),
            taxInclusive = false
        )

        // Line 1 netBeforeOrder = 2900, Line 2 netBeforeOrder = 3750, subtotal = 6650
        assertEquals(MoneyMinor(6650L), invoice.subtotal)
        assertEquals(333L, invoice.lines.sumOf { it.allocatedOrderDiscount.value })
        assertEquals(invoice.taxTotal.value, invoice.lines.sumOf { it.allocatedTax.value })
        assertEquals(invoice.grandTotal.value, invoice.lines.sumOf { it.finalTotal.value })
        // Net after discount = 6317; 5% = 315.85 -> 316; grand = 6633
        assertEquals(MoneyMinor(316L), invoice.taxTotal)
        assertEquals(MoneyMinor(6633L), invoice.grandTotal)
        // COGS: 3*600 + 1.5*1500 = 1800 + 2250 = 4050
        assertEquals(MoneyMinor(4050L), invoice.totalCogsSnapshot)
    }

    @Test
    fun `computeInvoice inclusive tax keeps grand total equal to discounted subtotal`() {
        val invoice = FinancialEngine.computeInvoice(
            lines = listOf(
                InvoiceLineInput(unitPrice = MoneyMinor(10500L), qty = QtyMilli.ONE),
                InvoiceLineInput(unitPrice = MoneyMinor(10500L), qty = QtyMilli.ONE),
                InvoiceLineInput(unitPrice = MoneyMinor(10500L), qty = QtyMilli.ONE)
            ),
            orderDiscount = MoneyMinor(100L),
            taxEnabled = true,
            taxRate = RateBps.fromWholePercent(5L),
            taxInclusive = true
        )
        assertEquals(MoneyMinor(31400L), invoice.grandTotal)
        assertEquals(invoice.grandTotal.value, invoice.lines.sumOf { it.finalTotal.value })
        assertEquals(invoice.taxTotal.value, invoice.lines.sumOf { it.allocatedTax.value })
        assertEquals(100L, invoice.lines.sumOf { it.allocatedOrderDiscount.value })
    }

    // ─── Moving Weighted Average Cost (WAC) ──────────────────────────────────

    @Test
    fun `computeWeightedAverageCost computes exact integer WAC and resets from zero stock`() {
        // From 0 stock -> uses incoming cost directly
        assertEquals(
            MoneyMinor(1200L),
            FinancialEngine.computeWeightedAverageCost(
                existingQty = QtyMilli.ZERO,
                existingAvgCost = MoneyMinor(999L),
                receivedQty = QtyMilli.ofWhole(10),
                receivedUnitCost = MoneyMinor(1200L)
            )
        )
        // 10 @ 1000 + 20 @ 1300 = 36000 / 30 = 1200
        assertEquals(
            MoneyMinor(1200L),
            FinancialEngine.computeWeightedAverageCost(
                existingQty = QtyMilli.ofWhole(10),
                existingAvgCost = MoneyMinor(1000L),
                receivedQty = QtyMilli.ofWhole(20),
                receivedUnitCost = MoneyMinor(1300L)
            )
        )
        // Half-up: 1 @ 1000 + 2 @ 1001 = 3002 / 3 = 1000.66 -> 1001
        assertEquals(
            MoneyMinor(1001L),
            FinancialEngine.computeWeightedAverageCost(
                existingQty = QtyMilli.ONE,
                existingAvgCost = MoneyMinor(1000L),
                receivedQty = QtyMilli.ofWhole(2),
                receivedUnitCost = MoneyMinor(1001L)
            )
        )
    }

    // ─── Sequential Partial Refunds (Zero 1 MMK Drift) ───────────────────────

    @Test
    fun `computeSequentialRefundAmount clamps final unit to eliminate 1 MMK drift`() {
        // 3 units for 10,000 MMK total
        val originalTotal = MoneyMinor(10_000L)
        val originalQty = QtyMilli.ofWhole(3)

        val r1 = FinancialEngine.computeSequentialRefundAmount(
            originalTotal, originalQty, QtyMilli.ZERO, MoneyMinor.ZERO, QtyMilli.ONE
        )
        assertEquals(MoneyMinor(3_333L), r1)

        val r2 = FinancialEngine.computeSequentialRefundAmount(
            originalTotal, originalQty, QtyMilli.ONE, r1, QtyMilli.ONE
        )
        assertEquals(MoneyMinor(3_333L), r2)

        val r3 = FinancialEngine.computeSequentialRefundAmount(
            originalTotal, originalQty, QtyMilli.ofWhole(2), r1 + r2, QtyMilli.ONE
        )
        assertEquals(MoneyMinor(3_334L), r3)
        assertEquals(originalTotal, r1 + r2 + r3)
    }

    // ─── FIFO Payment Allocation & P&L ───────────────────────────────────────

    @Test
    fun `allocateFifo pays oldest open invoices first and stops on partial`() {
        val allocations = FinancialEngine.allocateFifo(
            paymentAmount = MoneyMinor(12_000L),
            openInvoices = listOf(
                OpenInvoice("inv_new", 3000L, MoneyMinor(10_000L)),
                OpenInvoice("inv_old", 1000L, MoneyMinor(5_000L)),
                OpenInvoice("inv_mid", 2000L, MoneyMinor(10_000L))
            )
        )
        assertEquals(2, allocations.size)
        assertEquals("inv_old", allocations[0].invoiceId)
        assertEquals(MoneyMinor(5_000L), allocations[0].allocated)
        assertEquals("inv_mid", allocations[1].invoiceId)
        assertEquals(MoneyMinor(7_000L), allocations[1].allocated)
    }

    @Test
    fun `computeProfitLoss and assertSameCurrency`() {
        val pl = FinancialEngine.computeProfitLoss(
            totalSales = MoneyMinor(100_000L),
            refunds = MoneyMinor(10_000L),
            cogs = MoneyMinor(55_000L),
            operatingExpenses = MoneyMinor(12_000L),
            shrinkage = MoneyMinor(3_000L),
            otherIncome = MoneyMinor(5_000L)
        )
        assertEquals(MoneyMinor(90_000L), pl.netSales)
        assertEquals(MoneyMinor(35_000L), pl.grossProfit)
        // 35,000 - 12,000 - 3,000 + 5,000 = 25,000
        assertEquals(MoneyMinor(25_000L), pl.netProfit)

        assertEquals(
            MoneyMinor(2_500L),
            FinancialEngine.computeCashChange(MoneyMinor(7_500L), MoneyMinor(10_000L))
        )
        assertEquals(
            CreditViolationReason.CUSTOMER_REQUIRED,
            FinancialEngine.validateCustomerCredit(
                hasCustomer = false,
                allowCredit = true,
                creditLimit = null,
                currentReceivable = MoneyMinor.ZERO,
                newDue = MoneyMinor(1_000L)
            )
        )
        assertEquals(
            CreditViolationReason.CUSTOMER_REQUIRED,
            FinancialEngine.validateCustomerCredit(
                hasCustomer = true,
                allowCredit = false,
                creditLimit = null,
                currentReceivable = MoneyMinor.ZERO,
                newDue = MoneyMinor(1_000L)
            )
        )
        assertEquals(
            CreditViolationReason.LIMIT_EXCEEDED,
            FinancialEngine.validateCustomerCredit(
                hasCustomer = true,
                allowCredit = true,
                creditLimit = MoneyMinor(50_000L),
                currentReceivable = MoneyMinor(45_000L),
                newDue = MoneyMinor(6_000L)
            )
        )
        assertNull(
            FinancialEngine.validateCustomerCredit(
                hasCustomer = true,
                allowCredit = true,
                creditLimit = null, // unlimited
                currentReceivable = MoneyMinor(900_000L),
                newDue = MoneyMinor(100_000L)
            )
        )

        var currencyThrew = false
        try {
            FinancialEngine.assertSameCurrency("MMK", "USD")
        } catch (_: NexoraCurrencyException) {
            currencyThrew = true
        }
        assertTrue(currencyThrew)
    }

    @Test
    fun `computeInvoice handles full discount boundaries and mulDivHalfUp overflow`() {
        val fullDiscount = FinancialEngine.computeInvoice(
            lines = listOf(
                InvoiceLineInput(unitPrice = MoneyMinor(1000L), qty = QtyMilli.ofWhole(2), lineDiscount = MoneyMinor(2000L)),
                InvoiceLineInput(unitPrice = MoneyMinor(3000L), qty = QtyMilli.ONE, lineDiscount = MoneyMinor.ZERO)
            ),
            orderDiscount = MoneyMinor(3000L),
            taxEnabled = true,
            taxRate = RateBps.fromWholePercent(5L),
            taxInclusive = false
        )
        assertEquals(MoneyMinor(3000L), fullDiscount.subtotal)
        assertEquals(MoneyMinor.ZERO, fullDiscount.taxTotal)
        assertEquals(MoneyMinor.ZERO, fullDiscount.grandTotal)
        assertEquals(0L, fullDiscount.lines.sumOf { it.finalTotal.value })

        assertThrowsOverflow {
            FinancialEngine.mulDivHalfUp(Long.MAX_VALUE, 2L, 1L)
        }
    }

    // ─── Logger PII Redaction, Un-comma'd Amounts & File Persistence ─────────

    @Test
    fun `LocalRingBufferLogger redacts phone numbers and comma or plain MMK amounts and persists`() {
        val fakeClock = object : Clock {
            var now = 1000L
            override fun nowEpochMs(): Long = now++
        }
        val tmpFile = File.createTempFile("nexora_logger_test", ".log").apply { deleteOnExit() }
        val releaseLogger = LocalRingBufferLogger(
            isDebug = false,
            clock = fakeClock,
            capacity = 3,
            persistFile = tmpFile
        )

        // INFO/DEBUG ignored in release mode
        releaseLogger.log(LogLevel.DEBUG, "POS", "debug note")
        releaseLogger.log(LogLevel.INFO, "POS", "info note")
        assertTrue(releaseLogger.recentEvents().isEmpty())

        releaseLogger.log(
            LogLevel.WARN,
            "PAY",
            "Failed payment 125,000 Ks for phone +95 9 123 456 789",
            errorCode = "DB_FAIL"
        )
        releaseLogger.log(LogLevel.ERROR, "PAY", "Second 1,500,000 MMK phone 09450011223")
        releaseLogger.log(LogLevel.ERROR, "PAY", "Small 500 Ks and 900 MMK")
        releaseLogger.log(LogLevel.ERROR, "PAY", "Fourth event trims oldest")

        val events = releaseLogger.recentEvents()
        assertEquals(3, events.size)
        assertFalse(events[0].message.contains("1,500,000"))
        assertFalse(events[0].message.contains("09450011223"))
        assertTrue(events[0].message.contains("[AMOUNT]"))
        assertTrue(events[0].message.contains("[PHONE]"))
        assertEquals("Small [AMOUNT] and [AMOUNT]", events[1].message)
        assertEquals("Fourth event trims oldest", events[2].message)

        // Reload from persisted app-private file
        val reloaded = LocalRingBufferLogger(isDebug = false, clock = fakeClock, capacity = 3, persistFile = tmpFile)
        assertEquals(3, reloaded.recentEvents().size)
        assertEquals("Small [AMOUNT] and [AMOUNT]", reloaded.recentEvents()[1].message)
        assertFalse(reloaded.exportSanitizedText().contains("1,500,000"))

        val redacted = LocalRingBufferLogger.redactPii("Paid 25,500 Ks and 500 Ks and 900 MMK contact 09-791234567")
        assertEquals("Paid [AMOUNT] and [AMOUNT] and [AMOUNT] contact [PHONE]", redacted)
        tmpFile.delete()
    }

    private fun assertThrowsOverflow(block: () -> Unit) {
        var threw = false
        try {
            block()
        } catch (_: NexoraOverflowException) {
            threw = true
        }
        assertTrue("Expected NexoraOverflowException", threw)
    }
}
