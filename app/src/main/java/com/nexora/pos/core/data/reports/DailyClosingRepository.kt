package com.nexora.pos.core.data.reports

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LogLevel
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraLogger
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.database.DatabaseSupport
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.YangonTimeBounds
import com.nexora.pos.core.database.entity.DailyClosingEntity
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.AccountType
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.DEFAULT_TIMEZONE_ID
import com.nexora.pos.core.domain.model.Direction
import com.nexora.pos.core.domain.model.MoneyMinor
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class AccountClosingBalance(
    val accountId: String,
    val accountName: String,
    val accountType: String,
    val openingBalanceMinor: Long,
    val closingBalanceMinor: Long
)

data class DailyClosingSnapshot(
    val isFinalZReport: Boolean,
    val zReportNo: String?,
    val businessDate: String,
    val timezoneId: String,
    val periodStartEpochMs: Long,
    val periodEndEpochMs: Long,
    // Cash drawer breakdown (exact Long minor units)
    val openingCashMinor: Long,
    val cashSalesMinor: Long,
    val cashCustomerCreditMinor: Long,
    val cashRefundsMinor: Long,
    val cashOperatingExpensesMinor: Long,
    val cashOtherIncomeMinor: Long,
    val cashSupplierPaymentsMinor: Long,
    val cashTransfersInMinor: Long,
    val cashTransfersOutMinor: Long,
    val cashReconciliationAdjustmentMinor: Long,
    val expectedCashMinor: Long,
    val countedCashMinor: Long?,
    val varianceMinor: Long?,
    // Separate balances by payment channel/type
    val accountBalances: List<AccountClosingBalance>,
    val cashAccountsTotalMinor: Long,
    val kbzPayTotalMinor: Long,
    val wavePayTotalMinor: Long,
    val bankTotalMinor: Long,
    val otherMobileTotalMinor: Long,
    // P&L summary (strictly isolated from transfers, reconciliations, and supplier payments)
    val salesCount: Int,
    val refundCount: Int,
    val totalSalesMinor: Long,
    val refundsMinor: Long,
    val netSalesMinor: Long,
    val cogsMinor: Long,
    val grossProfitMinor: Long,
    val operatingExpensesMinor: Long,
    val otherIncomeMinor: Long,
    val shrinkageMinor: Long,
    val netProfitMinor: Long,
    val varianceNote: String = ""
)

/**
 * X / Z Daily Closing repository using the existing Room Schema v1 `daily_closings` table.
 *
 * Guarantees:
 * - Zero Float/Double arithmetic; all calculations use exact Long minor units.
 * - Strict Asia/Yangon (UTC+06:30) day boundaries.
 * - X Report is a live, non-final snapshot (never inserts or locks the period).
 * - Z Report locks the business date, prevents duplicate closing for the same date, and
 *   persists full snapshotJson for immutable historical viewing.
 * - Supplier payments, account transfers, and reconciliation adjustments are strictly
 *   classified separately and NEVER misclassified as income or operating expenses.
 */
class DailyClosingRepository(
    private val db: NexoraDatabase,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val logger: NexoraLogger,
    private val timezoneId: String = DEFAULT_TIMEZONE_ID
) {
    val closingHistory: Flow<List<DailyClosingEntity>> = db.closingAndMetaDao().observeClosings()

    /** Non-final live snapshot for the Asia/Yangon business day containing [anchorEpochMs]. */
    suspend fun buildXReport(anchorEpochMs: Long = clock.nowEpochMs()): DailyClosingSnapshot {
        val (start, end) = YangonTimeBounds.dayBounds(anchorEpochMs, timezoneId)
        return computeSnapshot(
            startEpochMs = start,
            endEpochMs = end,
            isFinal = false,
            zReportNo = null,
            countedCashMinor = null,
            varianceNote = ""
        )
    }

    /** Returns true if a Z Report already exists covering the Asia/Yangon business day of [anchorEpochMs]. */
    suspend fun isDateAlreadyClosed(anchorEpochMs: Long): Boolean {
        val (start, end) = YangonTimeBounds.dayBounds(anchorEpochMs, timezoneId)
        val sql = db.openHelper.readableDatabase
        sql.query(
            "SELECT COUNT(*) FROM daily_closings WHERE periodStartEpochMs <= ? AND periodEndEpochMs >= ?",
            arrayOf(end.toString(), start.toString())
        ).use { c ->
            return c.moveToFirst() && c.getLong(0) > 0L
        }
    }

    /**
     * Finalizes and locks the Z Report for the Asia/Yangon business day containing [anchorEpochMs].
     * Strictly prevents duplicate Z-closings for the same business date.
     */
    suspend fun closeZReport(
        clientRequestId: String,
        anchorEpochMs: Long = clock.nowEpochMs(),
        countedCash: MoneyMinor,
        varianceNote: String = ""
    ): NexoraResult<DailyClosingEntity> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("closing.clientRequestId", "required"))
        }
        if (countedCash.value < 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("closing.countedCash", "non_negative"))
        }
        val (start, end) = YangonTimeBounds.dayBounds(anchorEpochMs, timezoneId)
        val deterministicId = "z-req-$cleanReqId"

        return try {
            val saved = db.withTransaction {
                val sql = db.openHelper.readableDatabase
                // Idempotent retry check
                sql.query("SELECT * FROM daily_closings WHERE id = ? LIMIT 1", arrayOf(deterministicId)).use { c ->
                    if (c.moveToFirst()) {
                        return@withTransaction DailyClosingEntity(
                            id = c.getString(c.getColumnIndexOrThrow("id")),
                            zReportNo = c.getString(c.getColumnIndexOrThrow("zReportNo")),
                            timezoneId = c.getString(c.getColumnIndexOrThrow("timezoneId")),
                            periodStartEpochMs = c.getLong(c.getColumnIndexOrThrow("periodStartEpochMs")),
                            periodEndEpochMs = c.getLong(c.getColumnIndexOrThrow("periodEndEpochMs")),
                            currencyCode = c.getString(c.getColumnIndexOrThrow("currencyCode")),
                            totalSalesMinor = c.getLong(c.getColumnIndexOrThrow("totalSalesMinor")),
                            refundsMinor = c.getLong(c.getColumnIndexOrThrow("refundsMinor")),
                            netSalesMinor = c.getLong(c.getColumnIndexOrThrow("netSalesMinor")),
                            cogsMinor = c.getLong(c.getColumnIndexOrThrow("cogsMinor")),
                            grossProfitMinor = c.getLong(c.getColumnIndexOrThrow("grossProfitMinor")),
                            operatingExpensesMinor = c.getLong(c.getColumnIndexOrThrow("operatingExpensesMinor")),
                            otherIncomeMinor = c.getLong(c.getColumnIndexOrThrow("otherIncomeMinor")),
                            shrinkageMinor = c.getLong(c.getColumnIndexOrThrow("shrinkageMinor")),
                            netProfitMinor = c.getLong(c.getColumnIndexOrThrow("netProfitMinor")),
                            expectedCashMinor = c.getLong(c.getColumnIndexOrThrow("expectedCashMinor")),
                            countedCashMinor = c.getLong(c.getColumnIndexOrThrow("countedCashMinor")),
                            varianceMinor = c.getLong(c.getColumnIndexOrThrow("varianceMinor")),
                            salesCount = c.getInt(c.getColumnIndexOrThrow("salesCount")),
                            refundCount = c.getInt(c.getColumnIndexOrThrow("refundCount")),
                            varianceNote = c.getString(c.getColumnIndexOrThrow("varianceNote")),
                            snapshotJson = c.getString(c.getColumnIndexOrThrow("snapshotJson")),
                            closedAtEpochMs = c.getLong(c.getColumnIndexOrThrow("closedAtEpochMs"))
                        )
                    }
                }

                // Duplicate business-date guard
                sql.query(
                    "SELECT COUNT(*) FROM daily_closings WHERE periodStartEpochMs <= ? AND periodEndEpochMs >= ?",
                    arrayOf(end.toString(), start.toString())
                ).use { c ->
                    if (c.moveToFirst() && c.getLong(0) > 0L) {
                        throw ValidationSignal("closing.date", "already_closed")
                    }
                }

                val zNo = DatabaseSupport.nextDocumentNumber(db, DatabaseSupport.SEQ_Z_REPORT, "Z")
                val snap = computeSnapshot(
                    startEpochMs = start,
                    endEpochMs = end,
                    isFinal = true,
                    zReportNo = zNo,
                    countedCashMinor = countedCash.value,
                    varianceNote = varianceNote.trim()
                )
                val now = clock.nowEpochMs()
                val entity = DailyClosingEntity(
                    id = deterministicId,
                    zReportNo = zNo,
                    timezoneId = timezoneId,
                    periodStartEpochMs = start,
                    periodEndEpochMs = end,
                    currencyCode = DEFAULT_CURRENCY_CODE,
                    totalSalesMinor = snap.totalSalesMinor,
                    refundsMinor = snap.refundsMinor,
                    netSalesMinor = snap.netSalesMinor,
                    cogsMinor = snap.cogsMinor,
                    grossProfitMinor = snap.grossProfitMinor,
                    operatingExpensesMinor = snap.operatingExpensesMinor,
                    otherIncomeMinor = snap.otherIncomeMinor,
                    shrinkageMinor = snap.shrinkageMinor,
                    netProfitMinor = snap.netProfitMinor,
                    expectedCashMinor = snap.expectedCashMinor,
                    countedCashMinor = countedCash.value,
                    varianceMinor = snap.varianceMinor ?: 0L,
                    salesCount = snap.salesCount,
                    refundCount = snap.refundCount,
                    varianceNote = varianceNote.trim(),
                    snapshotJson = serializeSnapshot(snap),
                    closedAtEpochMs = now
                )
                db.closingAndMetaDao().insertClosing(entity)
                logger.log(LogLevel.INFO, "CLOSE", "Closed Z Report $zNo for ${snap.businessDate}")
                entity
            }
            NexoraResult.Success(saved)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("closeZReport"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    private suspend fun computeSnapshot(
        startEpochMs: Long,
        endEpochMs: Long,
        isFinal: Boolean,
        zReportNo: String?,
        countedCashMinor: Long?,
        varianceNote: String
    ): DailyClosingSnapshot {
        val accounts = db.financialAccountDao().getAll()
        val sql = db.openHelper.readableDatabase

        // Compute opening & closing balances strictly from openingBalanceMinor + operational txns
        val accountBalances = ArrayList<AccountClosingBalance>(accounts.size)
        var openingCash = 0L
        var cashTotal = 0L
        var kbzTotal = 0L
        var waveTotal = 0L
        var bankTotal = 0L
        var otherTotal = 0L

        for (acct in accounts) {
            val deltaBefore = sumOperationalNetUpTo(sql, acct.id, startEpochMs - 1L)
            val deltaInRange = sumOperationalNetBetween(sql, acct.id, startEpochMs, endEpochMs)
            val opening = Math.addExact(acct.openingBalanceMinor, deltaBefore)
            val closing = Math.addExact(opening, deltaInRange)
            accountBalances.add(
                AccountClosingBalance(
                    accountId = acct.id,
                    accountName = acct.name,
                    accountType = acct.type,
                    openingBalanceMinor = opening,
                    closingBalanceMinor = closing
                )
            )
            when (acct.type) {
                AccountType.CASH.name -> {
                    openingCash = Math.addExact(openingCash, opening)
                    cashTotal = Math.addExact(cashTotal, closing)
                }
                AccountType.KBZ_PAY.name -> kbzTotal = Math.addExact(kbzTotal, closing)
                AccountType.WAVE_PAY.name -> waveTotal = Math.addExact(waveTotal, closing)
                AccountType.BANK.name -> bankTotal = Math.addExact(bankTotal, closing)
                else -> otherTotal = Math.addExact(otherTotal, closing)
            }
        }

        // Strict cash-drawer flow breakdown (classified separately; zero double-counting)
        val cashSales = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.SALE_PAYMENT.name, Direction.IN.name)
        val cashCustCredit = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.CUSTOMER_CREDIT_PAYMENT.name, Direction.IN.name)
        val cashRefunds = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.REFUND_PAYOUT.name, Direction.OUT.name)
        val cashOpExOut = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.OPERATING_EXPENSE.name, Direction.OUT.name)
        val cashOpExIn = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.OPERATING_EXPENSE.name, Direction.IN.name)
        val cashOpExNet = Math.subtractExact(cashOpExOut, cashOpExIn)
        val cashOtherIn = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.OTHER_INCOME.name, Direction.IN.name)
        val cashOtherOut = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.OTHER_INCOME.name, Direction.OUT.name)
        val cashOtherNet = Math.subtractExact(cashOtherIn, cashOtherOut)
        val cashSupPay = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.SUPPLIER_PAYMENT.name, Direction.OUT.name)
        val cashSupRefund = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.SUPPLIER_RETURN_REFUND.name, Direction.IN.name)
        val cashSupNetOut = Math.subtractExact(cashSupPay, cashSupRefund)
        val cashTransIn = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.TRANSFER_IN.name, Direction.IN.name)
        val cashTransOut = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.TRANSFER_OUT.name, Direction.OUT.name)
        val cashReconIn = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.RECONCILIATION_ADJUSTMENT.name, Direction.IN.name)
        val cashReconOut = sumCashTxn(sql, startEpochMs, endEpochMs, AccountTxnType.RECONCILIATION_ADJUSTMENT.name, Direction.OUT.name)
        val cashReconNet = Math.subtractExact(cashReconIn, cashReconOut)

        // Expected cash matches the cash-account ledger balance as of periodEndEpochMs
        var expectedCash = openingCash
        expectedCash = Math.addExact(expectedCash, cashSales)
        expectedCash = Math.addExact(expectedCash, cashCustCredit)
        expectedCash = Math.subtractExact(expectedCash, cashRefunds)
        expectedCash = Math.subtractExact(expectedCash, cashOpExNet)
        expectedCash = Math.addExact(expectedCash, cashOtherNet)
        expectedCash = Math.subtractExact(expectedCash, cashSupNetOut)
        expectedCash = Math.addExact(expectedCash, cashTransIn)
        expectedCash = Math.subtractExact(expectedCash, cashTransOut)
        expectedCash = Math.addExact(expectedCash, cashReconNet)

        // P&L summary strictly isolated from transfers, reconciliations, and supplier payments
        val salesAgg = db.saleDao().aggregateInRange(startEpochMs, endEpochMs)
        val refundAgg = db.refundDao().aggregateInRange(startEpochMs, endEpochMs)
        val opExTotal = db.accountTxnDao().sumNetOperatingExpenses(startEpochMs, endEpochMs)
        val otherIncomeTotal = db.accountTxnDao().sumNetOtherIncome(startEpochMs, endEpochMs)
        val netCogs = Math.subtractExact(salesAgg.grossCogsMinor, refundAgg.cogsReversalMinor)

        val pnl = FinancialEngine.computeProfitLoss(
            totalSales = MoneyMinor(salesAgg.salesTotalMinor),
            refunds = MoneyMinor(refundAgg.refundsMinor),
            cogs = MoneyMinor(netCogs),
            operatingExpenses = MoneyMinor(opExTotal),
            shrinkage = MoneyMinor.ZERO,
            otherIncome = MoneyMinor(otherIncomeTotal)
        )

        val variance = countedCashMinor?.let { Math.subtractExact(it, expectedCash) }

        return DailyClosingSnapshot(
            isFinalZReport = isFinal,
            zReportNo = zReportNo,
            businessDate = formatBusinessDate(startEpochMs, timezoneId),
            timezoneId = timezoneId,
            periodStartEpochMs = startEpochMs,
            periodEndEpochMs = endEpochMs,
            openingCashMinor = openingCash,
            cashSalesMinor = cashSales,
            cashCustomerCreditMinor = cashCustCredit,
            cashRefundsMinor = cashRefunds,
            cashOperatingExpensesMinor = cashOpExNet,
            cashOtherIncomeMinor = cashOtherNet,
            cashSupplierPaymentsMinor = cashSupNetOut,
            cashTransfersInMinor = cashTransIn,
            cashTransfersOutMinor = cashTransOut,
            cashReconciliationAdjustmentMinor = cashReconNet,
            expectedCashMinor = expectedCash,
            countedCashMinor = countedCashMinor,
            varianceMinor = variance,
            accountBalances = accountBalances,
            cashAccountsTotalMinor = cashTotal,
            kbzPayTotalMinor = kbzTotal,
            wavePayTotalMinor = waveTotal,
            bankTotalMinor = bankTotal,
            otherMobileTotalMinor = otherTotal,
            salesCount = salesAgg.salesCount,
            refundCount = refundAgg.refundCount,
            totalSalesMinor = pnl.totalSales.value,
            refundsMinor = pnl.refunds.value,
            netSalesMinor = pnl.netSales.value,
            cogsMinor = pnl.cogs.value,
            grossProfitMinor = pnl.grossProfit.value,
            operatingExpensesMinor = pnl.operatingExpenses.value,
            otherIncomeMinor = pnl.otherIncome.value,
            shrinkageMinor = pnl.shrinkage.value,
            netProfitMinor = pnl.netProfit.value,
            varianceNote = varianceNote
        )
    }

    private fun sumOperationalNetUpTo(
        sql: androidx.sqlite.db.SupportSQLiteDatabase,
        accountId: String,
        maxEpochMs: Long
    ): Long {
        sql.query(
            """
            SELECT COALESCE(SUM(CASE WHEN direction = 'IN' THEN amountMinor ELSE -amountMinor END), 0)
            FROM account_txns
            WHERE accountId = ? AND txnType != 'OPENING_BALANCE' AND occurredAtEpochMs <= ?
            """.trimIndent(),
            arrayOf(accountId, maxEpochMs.toString())
        ).use { c -> return if (c.moveToFirst()) c.getLong(0) else 0L }
    }

    private fun sumOperationalNetBetween(
        sql: androidx.sqlite.db.SupportSQLiteDatabase,
        accountId: String,
        startEpochMs: Long,
        endEpochMs: Long
    ): Long {
        sql.query(
            """
            SELECT COALESCE(SUM(CASE WHEN direction = 'IN' THEN amountMinor ELSE -amountMinor END), 0)
            FROM account_txns
            WHERE accountId = ? AND txnType != 'OPENING_BALANCE' AND occurredAtEpochMs BETWEEN ? AND ?
            """.trimIndent(),
            arrayOf(accountId, startEpochMs.toString(), endEpochMs.toString())
        ).use { c -> return if (c.moveToFirst()) c.getLong(0) else 0L }
    }

    private fun sumCashTxn(
        sql: androidx.sqlite.db.SupportSQLiteDatabase,
        startEpochMs: Long,
        endEpochMs: Long,
        txnType: String,
        direction: String
    ): Long {
        sql.query(
            """
            SELECT COALESCE(SUM(t.amountMinor), 0)
            FROM account_txns t
            INNER JOIN financial_accounts a ON t.accountId = a.id
            WHERE a.type = 'CASH' AND t.txnType = ? AND t.direction = ? AND t.occurredAtEpochMs BETWEEN ? AND ?
            """.trimIndent(),
            arrayOf(txnType, direction, startEpochMs.toString(), endEpochMs.toString())
        ).use { c -> return if (c.moveToFirst()) c.getLong(0) else 0L }
    }

    private fun formatBusinessDate(epochMs: Long, tzId: String): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone(tzId)
        return sdf.format(Date(epochMs))
    }

    private fun serializeSnapshot(s: DailyClosingSnapshot): String {
        val accts = JSONArray()
        for (a in s.accountBalances) {
            accts.put(
                JSONObject()
                    .put("accountId", a.accountId)
                    .put("accountName", a.accountName)
                    .put("accountType", a.accountType)
                    .put("openingBalanceMinor", a.openingBalanceMinor)
                    .put("closingBalanceMinor", a.closingBalanceMinor)
            )
        }
        return JSONObject()
            .put("isFinalZReport", s.isFinalZReport)
            .put("zReportNo", s.zReportNo ?: JSONObject.NULL)
            .put("businessDate", s.businessDate)
            .put("timezoneId", s.timezoneId)
            .put("periodStartEpochMs", s.periodStartEpochMs)
            .put("periodEndEpochMs", s.periodEndEpochMs)
            .put("openingCashMinor", s.openingCashMinor)
            .put("cashSalesMinor", s.cashSalesMinor)
            .put("cashCustomerCreditMinor", s.cashCustomerCreditMinor)
            .put("cashRefundsMinor", s.cashRefundsMinor)
            .put("cashOperatingExpensesMinor", s.cashOperatingExpensesMinor)
            .put("cashOtherIncomeMinor", s.cashOtherIncomeMinor)
            .put("cashSupplierPaymentsMinor", s.cashSupplierPaymentsMinor)
            .put("cashTransfersInMinor", s.cashTransfersInMinor)
            .put("cashTransfersOutMinor", s.cashTransfersOutMinor)
            .put("cashReconciliationAdjustmentMinor", s.cashReconciliationAdjustmentMinor)
            .put("expectedCashMinor", s.expectedCashMinor)
            .put("countedCashMinor", s.countedCashMinor ?: JSONObject.NULL)
            .put("varianceMinor", s.varianceMinor ?: JSONObject.NULL)
            .put("cashAccountsTotalMinor", s.cashAccountsTotalMinor)
            .put("kbzPayTotalMinor", s.kbzPayTotalMinor)
            .put("wavePayTotalMinor", s.wavePayTotalMinor)
            .put("bankTotalMinor", s.bankTotalMinor)
            .put("otherMobileTotalMinor", s.otherMobileTotalMinor)
            .put("salesCount", s.salesCount)
            .put("refundCount", s.refundCount)
            .put("totalSalesMinor", s.totalSalesMinor)
            .put("refundsMinor", s.refundsMinor)
            .put("netSalesMinor", s.netSalesMinor)
            .put("cogsMinor", s.cogsMinor)
            .put("grossProfitMinor", s.grossProfitMinor)
            .put("operatingExpensesMinor", s.operatingExpensesMinor)
            .put("otherIncomeMinor", s.otherIncomeMinor)
            .put("shrinkageMinor", s.shrinkageMinor)
            .put("netProfitMinor", s.netProfitMinor)
            .put("varianceNote", s.varianceNote)
            .put("accountBalances", accts)
            .toString()
    }

    private class ValidationSignal(val field: String, val rule: String) : RuntimeException()

    companion object {
        fun parseSnapshot(entity: DailyClosingEntity): DailyClosingSnapshot? = try {
            val obj = JSONObject(entity.snapshotJson)
            val acctsArr = obj.optJSONArray("accountBalances") ?: JSONArray()
            val accts = ArrayList<AccountClosingBalance>(acctsArr.length())
            for (i in 0 until acctsArr.length()) {
                val a = acctsArr.optJSONObject(i) ?: continue
                accts.add(
                    AccountClosingBalance(
                        accountId = a.optString("accountId"),
                        accountName = a.optString("accountName"),
                        accountType = a.optString("accountType"),
                        openingBalanceMinor = a.optLong("openingBalanceMinor", 0L),
                        closingBalanceMinor = a.optLong("closingBalanceMinor", 0L)
                    )
                )
            }
            DailyClosingSnapshot(
                isFinalZReport = obj.optBoolean("isFinalZReport", true),
                zReportNo = obj.optString("zReportNo").takeIf { it.isNotBlank() && it != "null" } ?: entity.zReportNo,
                businessDate = obj.optString("businessDate", ""),
                timezoneId = obj.optString("timezoneId", entity.timezoneId),
                periodStartEpochMs = obj.optLong("periodStartEpochMs", entity.periodStartEpochMs),
                periodEndEpochMs = obj.optLong("periodEndEpochMs", entity.periodEndEpochMs),
                openingCashMinor = obj.optLong("openingCashMinor", 0L),
                cashSalesMinor = obj.optLong("cashSalesMinor", 0L),
                cashCustomerCreditMinor = obj.optLong("cashCustomerCreditMinor", 0L),
                cashRefundsMinor = obj.optLong("cashRefundsMinor", 0L),
                cashOperatingExpensesMinor = obj.optLong("cashOperatingExpensesMinor", 0L),
                cashOtherIncomeMinor = obj.optLong("cashOtherIncomeMinor", 0L),
                cashSupplierPaymentsMinor = obj.optLong("cashSupplierPaymentsMinor", 0L),
                cashTransfersInMinor = obj.optLong("cashTransfersInMinor", 0L),
                cashTransfersOutMinor = obj.optLong("cashTransfersOutMinor", 0L),
                cashReconciliationAdjustmentMinor = obj.optLong("cashReconciliationAdjustmentMinor", 0L),
                expectedCashMinor = obj.optLong("expectedCashMinor", entity.expectedCashMinor),
                countedCashMinor = if (obj.isNull("countedCashMinor")) entity.countedCashMinor else obj.optLong("countedCashMinor"),
                varianceMinor = if (obj.isNull("varianceMinor")) entity.varianceMinor else obj.optLong("varianceMinor"),
                accountBalances = accts,
                cashAccountsTotalMinor = obj.optLong("cashAccountsTotalMinor", 0L),
                kbzPayTotalMinor = obj.optLong("kbzPayTotalMinor", 0L),
                wavePayTotalMinor = obj.optLong("wavePayTotalMinor", 0L),
                bankTotalMinor = obj.optLong("bankTotalMinor", 0L),
                otherMobileTotalMinor = obj.optLong("otherMobileTotalMinor", 0L),
                salesCount = obj.optInt("salesCount", entity.salesCount),
                refundCount = obj.optInt("refundCount", entity.refundCount),
                totalSalesMinor = obj.optLong("totalSalesMinor", entity.totalSalesMinor),
                refundsMinor = obj.optLong("refundsMinor", entity.refundsMinor),
                netSalesMinor = obj.optLong("netSalesMinor", entity.netSalesMinor),
                cogsMinor = obj.optLong("cogsMinor", entity.cogsMinor),
                grossProfitMinor = obj.optLong("grossProfitMinor", entity.grossProfitMinor),
                operatingExpensesMinor = obj.optLong("operatingExpensesMinor", entity.operatingExpensesMinor),
                otherIncomeMinor = obj.optLong("otherIncomeMinor", entity.otherIncomeMinor),
                shrinkageMinor = obj.optLong("shrinkageMinor", entity.shrinkageMinor),
                netProfitMinor = obj.optLong("netProfitMinor", entity.netProfitMinor),
                varianceNote = obj.optString("varianceNote", entity.varianceNote)
            )
        } catch (_: Exception) {
            null
        }
    }
}
