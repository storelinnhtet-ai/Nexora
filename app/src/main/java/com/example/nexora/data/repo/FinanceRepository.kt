package com.example.nexora.data.repo

import androidx.room.withTransaction
import com.example.nexora.data.db.AccountTransactionEntity
import com.example.nexora.data.db.AccountTransactionType
import com.example.nexora.data.db.DailyClosingEntity
import com.example.nexora.data.db.DocumentSequenceEntity
import com.example.nexora.data.db.ExpenseCategoryEntity
import com.example.nexora.data.db.FinancialAccountEntity
import com.example.nexora.data.db.NexoraDatabase
import com.example.nexora.data.db.OperatingExpenseEntity
import com.example.nexora.data.db.TransactionDirection
import com.example.nexora.domain.FinancialOverflowException
import com.example.nexora.domain.MoneyEngine
import com.example.nexora.domain.NexoraError
import com.example.nexora.domain.NexoraResult
import com.example.nexora.domain.ProfitLossSummary
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class PeriodFinancialReport(
    val periodStartEpochMs: Long,
    val periodEndEpochMs: Long,
    val currencyCode: String,
    val salesCount: Int,
    val refundCount: Int,
    val profitLoss: ProfitLossSummary,
    val cashInflowMinor: Long,
    val cashOutflowMinor: Long,
    val supplierPaymentsMinor: Long,
    val netCashFlowMinor: Long,
    val totalReceivablesMinor: Long,
    val totalPayablesMinor: Long
)

data class XReportSnapshot(
    val periodStartEpochMs: Long,
    val generatedAtEpochMs: Long,
    val report: PeriodFinancialReport,
    val expectedCashMinor: Long,
    val accountBalances: List<FinancialAccountEntity>
)

class FinanceRepository(private val db: NexoraDatabase) {

    val activeAccounts: Flow<List<FinancialAccountEntity>> = db.financialAccountDao().observeActive()
    val allAccounts: Flow<List<FinancialAccountEntity>> = db.financialAccountDao().observeAll()
    val totalBalance: Flow<Long> =
        db.financialAccountDao().observeTotalBalance(MoneyEngine.DEFAULT_CURRENCY_CODE)
    val recentTransactions: Flow<List<AccountTransactionEntity>> =
        db.accountTransactionDao().observeRecent()
    val expenseCategories: Flow<List<ExpenseCategoryEntity>> = db.expenseDao().observeCategories()
    val recentExpenses: Flow<List<OperatingExpenseEntity>> = db.expenseDao().observeRecent()
    val dailyClosings: Flow<List<DailyClosingEntity>> = db.dailyClosingDao().observeAll()

    fun observeTransactionsForAccount(accountId: String): Flow<List<AccountTransactionEntity>> =
        db.accountTransactionDao().observeForAccount(accountId)

    suspend fun saveAccount(
        id: String?,
        name: String,
        type: String,
        accountNumber: String,
        openingBalanceMinor: Long
    ): NexoraResult<FinancialAccountEntity> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return NexoraResult.Failure(NexoraError.Validation("name", "Required"))
        val now = System.currentTimeMillis()
        return try {
            db.withTransaction {
                val saved = if (id == null) {
                    val acctId = UUID.randomUUID().toString()
                    val acct = FinancialAccountEntity(
                        id = acctId,
                        name = cleanName,
                        type = type,
                        accountNumber = accountNumber.trim(),
                        openingBalanceMinor = openingBalanceMinor,
                        currentBalanceMinor = openingBalanceMinor,
                        isSystem = false,
                        isActive = true,
                        createdAtEpochMs = now,
                        updatedAtEpochMs = now
                    )
                    db.financialAccountDao().insert(acct)
                    acct
                } else {
                    val old = db.financialAccountDao().getById(id)
                        ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Account"))
                    val delta = MoneyEngine.subtractExact(openingBalanceMinor, old.openingBalanceMinor)
                    val updated = old.copy(
                        name = cleanName,
                        accountNumber = accountNumber.trim(),
                        openingBalanceMinor = openingBalanceMinor,
                        currentBalanceMinor = MoneyEngine.addExact(old.currentBalanceMinor, delta),
                        updatedAtEpochMs = now
                    )
                    db.financialAccountDao().update(updated)
                    updated
                }
                NexoraResult.Success(saved)
            }
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Account save failed"))
        }
    }

    suspend fun recordAccountIncome(
        accountId: String,
        amountMinor: Long,
        description: String,
        clientRequestId: String = UUID.randomUUID().toString()
    ): NexoraResult<Unit> {
        if (amountMinor <= 0L) return NexoraResult.Failure(NexoraError.Validation("amount", "Must be positive"))
        return try {
            db.withTransaction {
                if (db.accountTransactionDao().getByRequestId(clientRequestId) != null) {
                    return@withTransaction NexoraResult.Success(Unit)
                }
                val acct = db.financialAccountDao().getById(accountId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Account"))
                val now = System.currentTimeMillis()
                db.financialAccountDao().adjustBalance(accountId, amountMinor, now)
                db.accountTransactionDao().insert(
                    AccountTransactionEntity(
                        id = UUID.randomUUID().toString(),
                        accountId = accountId,
                        txnType = AccountTransactionType.OTHER_INCOME,
                        direction = TransactionDirection.IN,
                        amountMinor = amountMinor,
                        currencyCode = acct.currencyCode,
                        referenceType = "INCOME",
                        affectsOperatingExpense = false,
                        description = description.trim().ifBlank { "Other Income" },
                        clientRequestId = clientRequestId,
                        occurredAtEpochMs = now
                    )
                )
                NexoraResult.Success(Unit)
            }
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Income post failed"))
        }
    }

    /**
     * Atomic account transfer.
     * Inserts paired TRANSFER_OUT and TRANSFER_IN rows sharing transferGroupId.
     * Conservation Law: Sum of all account balances before == after.
     */
    suspend fun transferBetweenAccounts(
        fromAccountId: String,
        toAccountId: String,
        amountMinor: Long,
        note: String,
        clientRequestId: String = UUID.randomUUID().toString()
    ): NexoraResult<Unit> {
        if (fromAccountId == toAccountId) {
            return NexoraResult.Failure(NexoraError.Validation("account", "Source and destination must differ"))
        }
        if (amountMinor <= 0L) {
            return NexoraResult.Failure(NexoraError.Validation("amount", "Must be positive"))
        }
        return try {
            db.withTransaction {
                if (db.accountTransactionDao().getByRequestId("${clientRequestId}_out") != null) {
                    return@withTransaction NexoraResult.Success(Unit)
                }
                val from = db.financialAccountDao().getById(fromAccountId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Source account"))
                val to = db.financialAccountDao().getById(toAccountId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Destination account"))
                MoneyEngine.assertSameCurrency(from.currencyCode, to.currencyCode)
                val now = System.currentTimeMillis()
                val groupId = UUID.randomUUID().toString()
                db.financialAccountDao().adjustBalance(fromAccountId, -amountMinor, now)
                db.financialAccountDao().adjustBalance(toAccountId, amountMinor, now)
                val desc = note.trim().ifBlank { "${from.name} → ${to.name}" }
                db.accountTransactionDao().insert(
                    AccountTransactionEntity(
                        id = UUID.randomUUID().toString(),
                        accountId = fromAccountId,
                        txnType = AccountTransactionType.TRANSFER_OUT,
                        direction = TransactionDirection.OUT,
                        amountMinor = amountMinor,
                        currencyCode = from.currencyCode,
                        transferGroupId = groupId,
                        referenceType = "TRANSFER",
                        referenceId = groupId,
                        affectsOperatingExpense = false,
                        description = desc,
                        clientRequestId = "${clientRequestId}_out",
                        occurredAtEpochMs = now
                    )
                )
                db.accountTransactionDao().insert(
                    AccountTransactionEntity(
                        id = UUID.randomUUID().toString(),
                        accountId = toAccountId,
                        txnType = AccountTransactionType.TRANSFER_IN,
                        direction = TransactionDirection.IN,
                        amountMinor = amountMinor,
                        currencyCode = to.currencyCode,
                        transferGroupId = groupId,
                        referenceType = "TRANSFER",
                        referenceId = groupId,
                        affectsOperatingExpense = false,
                        description = desc,
                        clientRequestId = "${clientRequestId}_in",
                        occurredAtEpochMs = now
                    )
                )
                NexoraResult.Success(Unit)
            }
        } catch (e: FinancialOverflowException) {
            NexoraResult.Failure(NexoraError.Overflow(e.message ?: "Overflow"))
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Transfer failed"))
        }
    }

    suspend fun reconcileAccount(
        accountId: String,
        statementBalanceMinor: Long,
        reason: String,
        clientRequestId: String = UUID.randomUUID().toString()
    ): NexoraResult<Long> {
        return try {
            db.withTransaction {
                val acct = db.financialAccountDao().getById(accountId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Account"))
                val diff = MoneyEngine.subtractExact(statementBalanceMinor, acct.currentBalanceMinor)
                if (diff == 0L) return@withTransaction NexoraResult.Success(0L)
                val now = System.currentTimeMillis()
                val direction = if (diff > 0L) TransactionDirection.IN else TransactionDirection.OUT
                val absAmount = kotlin.math.abs(diff)
                db.financialAccountDao().adjustBalance(accountId, diff, now)
                db.accountTransactionDao().insert(
                    AccountTransactionEntity(
                        id = UUID.randomUUID().toString(),
                        accountId = accountId,
                        txnType = AccountTransactionType.RECONCILIATION_ADJUSTMENT,
                        direction = direction,
                        amountMinor = absAmount,
                        currencyCode = acct.currencyCode,
                        referenceType = "RECONCILE",
                        affectsOperatingExpense = false,
                        description = reason.trim().ifBlank { "Account Reconciliation" },
                        clientRequestId = clientRequestId,
                        occurredAtEpochMs = now
                    )
                )
                NexoraResult.Success(diff)
            }
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Reconciliation failed"))
        }
    }

    suspend fun recordOperatingExpense(
        categoryId: String,
        accountId: String,
        title: String,
        amountMinor: Long,
        note: String,
        clientRequestId: String = UUID.randomUUID().toString()
    ): NexoraResult<OperatingExpenseEntity> {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) return NexoraResult.Failure(NexoraError.Validation("title", "Required"))
        if (amountMinor <= 0L) return NexoraResult.Failure(NexoraError.Validation("amount", "Must be positive"))
        return try {
            db.withTransaction {
                val existing = db.expenseDao().getByRequestId(clientRequestId)
                if (existing != null) return@withTransaction NexoraResult.Success(existing)
                val acct = db.financialAccountDao().getById(accountId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Account"))
                val now = System.currentTimeMillis()
                val expenseId = UUID.randomUUID().toString()
                val entity = OperatingExpenseEntity(
                    id = expenseId,
                    categoryId = categoryId,
                    accountId = accountId,
                    title = cleanTitle,
                    amountMinor = amountMinor,
                    currencyCode = acct.currencyCode,
                    note = note.trim(),
                    clientRequestId = clientRequestId,
                    expenseAtEpochMs = now
                )
                db.expenseDao().insert(entity)
                db.financialAccountDao().adjustBalance(accountId, -amountMinor, now)
                db.accountTransactionDao().insert(
                    AccountTransactionEntity(
                        id = UUID.randomUUID().toString(),
                        accountId = accountId,
                        txnType = AccountTransactionType.OPERATING_EXPENSE,
                        direction = TransactionDirection.OUT,
                        amountMinor = amountMinor,
                        currencyCode = acct.currencyCode,
                        referenceType = "EXPENSE",
                        referenceId = expenseId,
                        affectsOperatingExpense = true,
                        description = cleanTitle,
                        clientRequestId = "exp_txn_$clientRequestId",
                        occurredAtEpochMs = now
                    )
                )
                NexoraResult.Success(entity)
            }
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Expense post failed"))
        }
    }

    suspend fun addExpenseCategory(name: String): NexoraResult<ExpenseCategoryEntity> {
        val clean = name.trim()
        if (clean.isEmpty()) return NexoraResult.Failure(NexoraError.Validation("name", "Required"))
        val entity = ExpenseCategoryEntity(id = UUID.randomUUID().toString(), name = clean, isSystem = false)
        return runCatching {
            db.expenseDao().insertCategory(entity)
            NexoraResult.Success(entity)
        }.getOrElse { NexoraResult.Failure(NexoraError.DuplicateCode(clean)) }
    }

    suspend fun computePeriodReport(startMs: Long, endMs: Long): PeriodFinancialReport {
        val currency = MoneyEngine.DEFAULT_CURRENCY_CODE
        val sales = db.saleDao().getInRange(startMs, endMs).filter { it.currencyCode == currency }
        val refunds = db.refundDao().getInRange(startMs, endMs).filter { it.currencyCode == currency }
        val expenses = db.expenseDao().getInRange(startMs, endMs).filter { it.currencyCode == currency }
        val txns = db.accountTransactionDao().getInRange(startMs, endMs).filter { it.currencyCode == currency }

        var totalSales = 0L
        var saleCogs = 0L
        for (s in sales) {
            totalSales = MoneyEngine.addExact(totalSales, s.totalMinor)
            saleCogs = MoneyEngine.addExact(saleCogs, s.totalCostSnapshotMinor)
        }
        var totalRefunds = 0L
        var cogsReversal = 0L
        for (r in refunds) {
            totalRefunds = MoneyEngine.addExact(totalRefunds, r.refundTotalMinor)
            cogsReversal = MoneyEngine.addExact(cogsReversal, r.costReversalMinor)
        }
        val netCogs = MoneyEngine.subtractExact(saleCogs, cogsReversal)

        var opEx = 0L
        for (e in expenses) {
            opEx = MoneyEngine.addExact(opEx, e.amountMinor)
        }

        // Strict cash-flow tracking excluding internal transfers
        var cashIn = 0L
        var cashOut = 0L
        var supplierPay = 0L
        for (t in txns) {
            if (t.txnType == AccountTransactionType.TRANSFER_IN || t.txnType == AccountTransactionType.TRANSFER_OUT) {
                continue
            }
            if (t.direction == TransactionDirection.IN) {
                cashIn = MoneyEngine.addExact(cashIn, t.amountMinor)
            } else {
                cashOut = MoneyEngine.addExact(cashOut, t.amountMinor)
                if (t.txnType == AccountTransactionType.SUPPLIER_PAYMENT) {
                    supplierPay = MoneyEngine.addExact(supplierPay, t.amountMinor)
                }
            }
        }

        val receivables = db.customerDao().getAll()
            .filter { !it.isArchived && it.currencyCode == currency }
            .fold(0L) { acc, c -> MoneyEngine.addExact(acc, c.receivableMinor) }
        val payables = db.supplierDao().getAll()
            .filter { !it.isArchived && it.currencyCode == currency }
            .fold(0L) { acc, s -> MoneyEngine.addExact(acc, s.payableMinor) }

        return PeriodFinancialReport(
            periodStartEpochMs = startMs,
            periodEndEpochMs = endMs,
            currencyCode = currency,
            salesCount = sales.size,
            refundCount = refunds.size,
            profitLoss = MoneyEngine.computeProfitLoss(totalSales, totalRefunds, netCogs, opEx),
            cashInflowMinor = cashIn,
            cashOutflowMinor = cashOut,
            supplierPaymentsMinor = supplierPay,
            netCashFlowMinor = MoneyEngine.subtractExact(cashIn, cashOut),
            totalReceivablesMinor = receivables,
            totalPayablesMinor = payables
        )
    }

    /** Generates a live X Report (non-closing mid-shift readout since last Z Report). */
    suspend fun generateXReport(): XReportSnapshot {
        val now = System.currentTimeMillis()
        val lastZ = db.dailyClosingDao().getLatest()
        val start = lastZ?.periodEndEpochMs?.plus(1L) ?: 0L
        val report = computePeriodReport(start, now)
        val accounts = db.financialAccountDao().getAll().filter { it.isActive }
        val expectedCash = db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_ID_CASH)
            ?.currentBalanceMinor ?: 0L
        return XReportSnapshot(
            periodStartEpochMs = start,
            generatedAtEpochMs = now,
            report = report,
            expectedCashMinor = expectedCash,
            accountBalances = accounts
        )
    }

    /** Commits an immutable Z Report closing snapshot atomically. */
    suspend fun commitZReport(countedCashMinor: Long, varianceNote: String): NexoraResult<DailyClosingEntity> {
        if (countedCashMinor < 0L) {
            return NexoraResult.Failure(NexoraError.Validation("countedCash", "Cannot be negative"))
        }
        return try {
            db.withTransaction {
                val x = generateXReport()
                val now = x.generatedAtEpochMs
                val seq = db.documentSequenceDao().get("Z_REPORT")?.nextNumber ?: 1L
                db.documentSequenceDao().upsert(DocumentSequenceEntity("Z_REPORT", seq + 1L))
                val dateStr = SimpleDateFormat("yyMMdd", Locale.US).format(Date(now))
                val zNo = "Z-$dateStr-${seq.toString().padStart(3, '0')}"
                val variance = MoneyEngine.subtractExact(countedCashMinor, x.expectedCashMinor)

                val jsonSnap = JSONObject().apply {
                    put("zReportNo", zNo)
                    put("periodStart", x.periodStartEpochMs)
                    put("periodEnd", now)
                    put("currency", x.report.currencyCode)
                    put("totalSales", x.report.profitLoss.totalSalesMinor)
                    put("refunds", x.report.profitLoss.refundsMinor)
                    put("netSales", x.report.profitLoss.netSalesMinor)
                    put("cogs", x.report.profitLoss.cogsMinor)
                    put("grossProfit", x.report.profitLoss.grossProfitMinor)
                    put("operatingExpenses", x.report.profitLoss.operatingExpensesMinor)
                    put("netProfit", x.report.profitLoss.netProfitMinor)
                    put("expectedCash", x.expectedCashMinor)
                    put("countedCash", countedCashMinor)
                    put("variance", variance)
                }.toString()

                val entity = DailyClosingEntity(
                    id = UUID.randomUUID().toString(),
                    zReportNo = zNo,
                    periodStartEpochMs = x.periodStartEpochMs,
                    periodEndEpochMs = now,
                    currencyCode = x.report.currencyCode,
                    totalSalesMinor = x.report.profitLoss.totalSalesMinor,
                    refundsMinor = x.report.profitLoss.refundsMinor,
                    netSalesMinor = x.report.profitLoss.netSalesMinor,
                    cogsMinor = x.report.profitLoss.cogsMinor,
                    grossProfitMinor = x.report.profitLoss.grossProfitMinor,
                    operatingExpensesMinor = x.report.profitLoss.operatingExpensesMinor,
                    netProfitMinor = x.report.profitLoss.netProfitMinor,
                    expectedCashMinor = x.expectedCashMinor,
                    countedCashMinor = countedCashMinor,
                    varianceMinor = variance,
                    salesCount = x.report.salesCount,
                    refundCount = x.report.refundCount,
                    varianceNote = varianceNote.trim(),
                    snapshotJson = jsonSnap,
                    closedAtEpochMs = now
                )
                db.dailyClosingDao().insert(entity)
                NexoraResult.Success(entity)
            }
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Z Report closing failed"))
        }
    }
}
