package com.example.nexora

import com.example.nexora.data.repo.BackupAndToolsRepository
import com.example.nexora.domain.CurrencyMismatchException
import com.example.nexora.domain.FinancialOverflowException
import com.example.nexora.domain.MoneyEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoneyEngineTest {

    @Test
    fun `half up rounding handles exact halves symmetrically`() {
        assertEquals(2L, MoneyEngine.mulDivHalfUp(3L, 1L, 2L))
        assertEquals(-2L, MoneyEngine.mulDivHalfUp(-3L, 1L, 2L))
        assertEquals(1L, MoneyEngine.mulDivHalfUp(1L, 500L, 1_000L))
        assertEquals(0L, MoneyEngine.mulDivHalfUp(1L, 499L, 1_000L))
    }

    @Test
    fun `exclusive and inclusive tax calculate accurately with bps`() {
        // 5% exclusive tax on 10,000 MMK = 500 MMK, total 10,500
        val excl = MoneyEngine.computeInvoiceSummary(
            lineNetsMinor = listOf(6_000L, 4_000L),
            orderDiscountMinor = 0L,
            taxRateBps = 500L,
            taxEnabled = true,
            taxInclusive = false
        )
        assertEquals(10_000L, excl.subtotalMinor)
        assertEquals(500L, excl.taxMinor)
        assertEquals(10_500L, excl.totalMinor)

        // 5% inclusive tax inside 10,500 MMK = 500 MMK, total stays 10,500
        val incl = MoneyEngine.computeInvoiceSummary(
            lineNetsMinor = listOf(10_500L),
            orderDiscountMinor = 0L,
            taxRateBps = 500L,
            taxEnabled = true,
            taxInclusive = true
        )
        assertEquals(500L, incl.taxMinor)
        assertEquals(10_500L, incl.totalMinor)
    }

    @Test
    fun `profit loss follows canonical accounting formula`() {
        val pl = MoneyEngine.computeProfitLoss(
            totalSalesMinor = 500_000L,
            refundsMinor = 50_000L,
            cogsMinor = 300_000L,
            operatingExpensesMinor = 40_000L
        )
        assertEquals(450_000L, pl.netSalesMinor)
        assertEquals(150_000L, pl.grossProfitMinor)
        assertEquals(110_000L, pl.netProfitMinor)
    }

    @Test(expected = FinancialOverflowException::class)
    fun `checked addition throws on Long overflow`() {
        MoneyEngine.addExact(Long.MAX_VALUE, 1L)
    }

    @Test(expected = CurrencyMismatchException::class)
    fun `currency isolation rejects mixed currencies`() {
        MoneyEngine.assertSameCurrency("MMK", "USD")
    }

    @Test
    fun `milli quantity parser and formatter avoid floats`() {
        assertEquals(2_500L, MoneyEngine.parseQtyMilli("2.5"))
        assertEquals(12_000L, MoneyEngine.parseQtyMilli("12"))
        assertEquals("2.5", MoneyEngine.formatQty(2_500L))
        assertEquals("12", MoneyEngine.formatQty(12_000L))
        assertNull(MoneyEngine.parseQtyMilli("-1"))
    }

    @Test
    fun `csv escape guards against formula injection and parses quotes`() {
        assertEquals("'=SUM(A1)", BackupAndToolsRepository.csvEscape("=SUM(A1)"))
        assertEquals("\"Plastic, Large\"", BackupAndToolsRepository.csvEscape("Plastic, Large"))
        val parsed = BackupAndToolsRepository.parseCsvLine("P01,885001,\"Bucket, 12L\",Kitchen")
        assertEquals(listOf("P01", "885001", "Bucket, 12L", "Kitchen"), parsed)
    }
}
