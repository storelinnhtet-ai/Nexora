package com.nexora.pos.core.data.finance

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.IdentifierKind
import com.nexora.pos.core.common.LogLevel
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraLogger
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.database.DatabaseSupport
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.entity.AccountTxnEntity
import com.nexora.pos.core.database.entity.ExpenseCategoryEntity
import com.nexora.pos.core.database.entity.ExpenseEntity
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.Direction
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.NexoraCurrencyException
import com.nexora.pos.core.domain.model.NexoraOverflowException
import kotlinx.coroutines.flow.Flow
import kotlin.math.abs

/**
 * Clean-rebuild Phase 5 repository managing Operating Expenses & Expense Categories.
 *
 * Guarantees:
 * - Zero Float/Double math.
 * - Operating expenses always post OPERATING_EXPENSE with `affectsOperatingExpense = true`.
 * - Supplier PO payments and inventory purchases are strictly isolated from OpEx.
 * - Historical `account_txns` remain immutable: edits append delta adjustments, cancellations
 *   append compensating IN reversals (never destructive deletion).
 * - Enforces active MMK accounts, sufficient balance, trimmed clientRequestId idempotency,
 *   and closed-period restrictions.
 */
class ExpenseRepository(
    private val db: NexoraDatabase,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val logger: NexoraLogger
) {
    val categories: Flow<List<ExpenseCategoryEntity>> = db.expenseDao().observeCategories()
    val allExpenses: Flow<List<ExpenseEntity>> = db.expenseDao().observeAll()

    suspend fun getExpenseById(expenseId: String): ExpenseEntity? =
        db.expenseDao().getById(expenseId)

    suspend fun isExpenseCancelled(expenseId: String): Boolean =
        db.accountTxnDao().getByReference("EXPENSE_REVERSAL", expenseId).isNotEmpty()

    suspend fun saveCategory(name: String): NexoraResult<String> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("expenseCategory.name", "required"))
        }
        return try {
            val id = db.withTransaction {
                val existing = db.expenseDao().getCategoryByName(cleanName)
                if (existing != null) throw DuplicateNameSignal(cleanName)
                val newId = idGenerator.nextId()
                db.expenseDao().insertCategory(
                    ExpenseCategoryEntity(id = newId, name = cleanName, isSystem = false)
                )
                newId
            }
            NexoraResult.Success(id)
        } catch (d: DuplicateNameSignal) {
            NexoraResult.Failure(NexoraError.DuplicateIdentifier(IdentifierKind.NAME, d.name))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    suspend fun recordExpense(
        clientRequestId: String,
        categoryId: String,
        accountId: String,
        title: String,
        amount: MoneyMinor,
        note: String = "",
        expenseAtEpochMs: Long? = null,
        allowNegativeBalance: Boolean = false
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("expense.clientRequestId", "required"))
        }
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("expense.title", "required"))
        }
        if (amount.value <= 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("expense.amount", "positive"))
        }

        return try {
            val expenseId = db.withTransaction {
                val existing = db.expenseDao().getByRequestId(cleanReqId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                val effectiveTs = expenseAtEpochMs ?: now
                if (DatabaseSupport.isInClosedPeriod(db, now) ||
                    DatabaseSupport.isInClosedPeriod(db, effectiveTs)
                ) {
                    throw ValidationSignal("expense.date", "closed_period")
                }

                val category = db.expenseDao().getCategoryById(categoryId)
                    ?: throw MissingEntitySignal("expense_category")
                val account = db.financialAccountDao().getById(accountId)
                    ?: throw MissingEntitySignal("financial_account")
                if (!account.isActive) {
                    throw ValidationSignal("expense.accountId", "inactive")
                }
                FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, account.currencyCode)

                val nextBalance = Math.subtractExact(account.currentBalanceMinor, amount.value)
                if (!allowNegativeBalance && nextBalance < 0L) {
                    throw ValidationSignal("expense.amount", "insufficient_balance")
                }

                val newExpenseId = idGenerator.nextId()
                db.expenseDao().insert(
                    ExpenseEntity(
                        id = newExpenseId,
                        clientRequestId = cleanReqId,
                        categoryId = category.id,
                        accountId = account.id,
                        currencyCode = DEFAULT_CURRENCY_CODE,
                        title = cleanTitle,
                        amountMinor = amount.value,
                        note = note.trim(),
                        expenseAtEpochMs = effectiveTs
                    )
                )
                db.accountTxnDao().insert(
                    AccountTxnEntity(
                        id = idGenerator.nextId(),
                        clientRequestId = "$cleanReqId-txn",
                        accountId = account.id,
                        txnType = AccountTxnType.OPERATING_EXPENSE.name,
                        direction = Direction.OUT.name,
                        amountMinor = amount.value,
                        affectsOperatingExpense = true,
                        referenceType = "EXPENSE",
                        referenceId = newExpenseId,
                        description = "[${category.name}] $cleanTitle",
                        occurredAtEpochMs = effectiveTs
                    )
                )
                db.financialAccountDao().update(
                    account.copy(currentBalanceMinor = nextBalance, updatedAtEpochMs = now)
                )

                logger.log(LogLevel.INFO, "EXP", "Recorded operating expense on ${account.id}")
                newExpenseId
            }
            NexoraResult.Success(expenseId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (cur: NexoraCurrencyException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(DEFAULT_CURRENCY_CODE, cur.message ?: "unknown"))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("recordExpense"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("recordExpense"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    /**
     * Edits an active operating expense while preserving immutable ledger history.
     * Any amount change appends an immutable delta OPERATING_EXPENSE adjustment entry.
     * Note: Payment account cannot be mutated in place (cancel and re-record instead).
     */
    suspend fun editExpense(
        clientRequestId: String,
        expenseId: String,
        categoryId: String,
        title: String,
        amount: MoneyMinor,
        note: String = "",
        allowNegativeBalance: Boolean = false
    ): NexoraResult<Unit> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("expense.edit.clientRequestId", "required"))
        }
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("expense.title", "required"))
        }
        if (amount.value <= 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("expense.amount", "positive"))
        }

        return try {
            db.withTransaction {
                if (db.accountTxnDao().getByRequestId(cleanReqId) != null) {
                    return@withTransaction
                }

                val now = clock.nowEpochMs()
                val cur = db.expenseDao().getById(expenseId)
                    ?: throw MissingEntitySignal("expense")
                if (DatabaseSupport.isInClosedPeriod(db, now) ||
                    DatabaseSupport.isInClosedPeriod(db, cur.expenseAtEpochMs)
                ) {
                    throw ValidationSignal("expense.date", "closed_period")
                }
                if (db.accountTxnDao().getByReference("EXPENSE_REVERSAL", cur.id).isNotEmpty()) {
                    throw ValidationSignal("expense.edit", "cancelled")
                }
                val category = db.expenseDao().getCategoryById(categoryId)
                    ?: throw MissingEntitySignal("expense_category")
                val account = db.financialAccountDao().getById(cur.accountId)
                    ?: throw MissingEntitySignal("financial_account")
                FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, account.currencyCode)

                val delta = Math.subtractExact(amount.value, cur.amountMinor)
                if (delta == Long.MIN_VALUE) {
                    throw NexoraOverflowException("expense edit delta overflow")
                }
                if (delta != 0L) {
                    val nextBalance = Math.subtractExact(account.currentBalanceMinor, delta)
                    if (!allowNegativeBalance && nextBalance < 0L) {
                        throw ValidationSignal("expense.amount", "insufficient_balance")
                    }
                    db.accountTxnDao().insert(
                        AccountTxnEntity(
                            id = idGenerator.nextId(),
                            clientRequestId = cleanReqId,
                            accountId = account.id,
                            txnType = AccountTxnType.OPERATING_EXPENSE.name,
                            direction = if (delta > 0L) Direction.OUT.name else Direction.IN.name,
                            amountMinor = abs(delta),
                            affectsOperatingExpense = true,
                            referenceType = "EXPENSE_EDIT",
                            referenceId = cur.id,
                            description = "Expense adjustment [${category.name}] $cleanTitle",
                            occurredAtEpochMs = now
                        )
                    )
                    db.financialAccountDao().update(
                        account.copy(currentBalanceMinor = nextBalance, updatedAtEpochMs = now)
                    )
                }

                db.expenseDao().update(
                    cur.copy(
                        categoryId = category.id,
                        title = cleanTitle,
                        amountMinor = amount.value,
                        note = note.trim()
                    )
                )
            }
            NexoraResult.Success(Unit)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (cur: NexoraCurrencyException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(DEFAULT_CURRENCY_CODE, cur.message ?: "unknown"))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("editExpense"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("editExpense"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    /**
     * Cancels an active operating expense using an immutable compensating IN reversal
     * (never deletes the original expense or ledger rows).
     */
    suspend fun cancelExpense(
        clientRequestId: String,
        expenseId: String,
        reason: String = ""
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("expense.cancel.clientRequestId", "required"))
        }

        return try {
            val revId = db.withTransaction {
                val existing = db.accountTxnDao().getByRequestId(cleanReqId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                val cur = db.expenseDao().getById(expenseId)
                    ?: throw MissingEntitySignal("expense")
                if (DatabaseSupport.isInClosedPeriod(db, now) ||
                    DatabaseSupport.isInClosedPeriod(db, cur.expenseAtEpochMs)
                ) {
                    throw ValidationSignal("expense.date", "closed_period")
                }
                if (db.accountTxnDao().getByReference("EXPENSE_REVERSAL", cur.id).isNotEmpty()) {
                    throw ValidationSignal("expense.cancel", "already_cancelled")
                }
                val account = db.financialAccountDao().getById(cur.accountId)
                    ?: throw MissingEntitySignal("financial_account")
                FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, account.currencyCode)

                val nextBalance = Math.addExact(account.currentBalanceMinor, cur.amountMinor)
                val newRevId = idGenerator.nextId()
                val cleanReason = reason.trim()
                val desc = if (cleanReason.isNotEmpty()) {
                    "Expense cancelled (${cur.title}): $cleanReason"
                } else {
                    "Expense cancelled (${cur.title})"
                }
                db.accountTxnDao().insert(
                    AccountTxnEntity(
                        id = newRevId,
                        clientRequestId = cleanReqId,
                        accountId = account.id,
                        txnType = AccountTxnType.OPERATING_EXPENSE.name,
                        direction = Direction.IN.name,
                        amountMinor = cur.amountMinor,
                        affectsOperatingExpense = true,
                        referenceType = "EXPENSE_REVERSAL",
                        referenceId = cur.id,
                        description = desc,
                        occurredAtEpochMs = now
                    )
                )
                db.financialAccountDao().update(
                    account.copy(currentBalanceMinor = nextBalance, updatedAtEpochMs = now)
                )
                val marker = if (cleanReason.isNotEmpty()) "[CANCELLED: $cleanReason]" else "[CANCELLED]"
                val updatedNote = if (cur.note.isBlank()) marker else "${cur.note} | $marker"
                db.expenseDao().update(cur.copy(note = updatedNote))

                logger.log(LogLevel.INFO, "EXP", "Cancelled operating expense ${cur.id}")
                newRevId
            }
            NexoraResult.Success(revId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (cur: NexoraCurrencyException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(DEFAULT_CURRENCY_CODE, cur.message ?: "unknown"))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("cancelExpense"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("cancelExpense"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    suspend fun sumNetOperatingExpenses(startEpochMs: Long, endEpochMs: Long): Long =
        db.accountTxnDao().sumNetOperatingExpenses(startEpochMs, endEpochMs)

    private class DuplicateNameSignal(val name: String) : RuntimeException()
    private class MissingEntitySignal(val entity: String) : RuntimeException()
    private class ValidationSignal(val field: String, val rule: String) : RuntimeException()
}
