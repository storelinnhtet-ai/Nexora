package com.nexora.pos.core.data.finance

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
import com.nexora.pos.core.database.entity.AccountTxnEntity
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.Direction
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.NexoraCurrencyException
import com.nexora.pos.core.domain.model.NexoraOverflowException

/**
 * Clean-rebuild Phase 5 repository for genuine non-sales business income (OTHER_INCOME).
 *
 * Guarantees:
 * - Zero Float/Double math.
 * - Never classifies sales receipts, customer credit settlements, supplier return refunds,
 *   or account transfers as OTHER_INCOME.
 * - Immutable ledger entries; reversals post compensating OUT entries instead of deleting rows.
 * - Enforces active MMK account, trimmed clientRequestId idempotency, and closed-period locks.
 */
class IncomeRepository(
    private val db: NexoraDatabase,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val logger: NexoraLogger
) {
    suspend fun recordOtherIncome(
        clientRequestId: String,
        accountId: String,
        amount: MoneyMinor,
        description: String,
        categoryLabel: String = "Other Income",
        occurredAtEpochMs: Long? = null
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("income.clientRequestId", "required"))
        }
        if (amount.value <= 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("income.amount", "positive"))
        }
        val cleanDesc = description.trim()
        if (cleanDesc.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("income.description", "required"))
        }
        val cleanCategory = categoryLabel.trim().ifEmpty { "Other Income" }

        return try {
            val txnId = db.withTransaction {
                val existing = db.accountTxnDao().getByRequestId(cleanReqId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                val effectiveTs = occurredAtEpochMs ?: now
                if (DatabaseSupport.isInClosedPeriod(db, now) ||
                    DatabaseSupport.isInClosedPeriod(db, effectiveTs)
                ) {
                    throw ValidationSignal("income.date", "closed_period")
                }

                val account = db.financialAccountDao().getById(accountId)
                    ?: throw MissingEntitySignal("financial_account")
                if (!account.isActive) {
                    throw ValidationSignal("income.accountId", "inactive")
                }
                FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, account.currencyCode)

                val nextBalance = Math.addExact(account.currentBalanceMinor, amount.value)
                val newTxnId = idGenerator.nextId()
                db.accountTxnDao().insert(
                    AccountTxnEntity(
                        id = newTxnId,
                        clientRequestId = cleanReqId,
                        accountId = account.id,
                        txnType = AccountTxnType.OTHER_INCOME.name,
                        direction = Direction.IN.name,
                        amountMinor = amount.value,
                        affectsOperatingExpense = false,
                        referenceType = "OTHER_INCOME",
                        referenceId = cleanCategory,
                        description = "[$cleanCategory] $cleanDesc",
                        occurredAtEpochMs = effectiveTs
                    )
                )
                db.financialAccountDao().update(
                    account.copy(currentBalanceMinor = nextBalance, updatedAtEpochMs = now)
                )

                logger.log(LogLevel.INFO, "INC", "Recorded other income on ${account.id}")
                newTxnId
            }
            NexoraResult.Success(txnId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (cur: NexoraCurrencyException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(DEFAULT_CURRENCY_CODE, cur.message ?: "unknown"))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("recordOtherIncome"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("recordOtherIncome"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    /** Posts an immutable compensating OUT entry reversing a prior OTHER_INCOME transaction. */
    suspend fun reverseOtherIncome(
        clientRequestId: String,
        originalTxnId: String,
        reason: String = "",
        allowNegativeBalance: Boolean = false
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("income.reversal.clientRequestId", "required"))
        }

        return try {
            val revId = db.withTransaction {
                val existing = db.accountTxnDao().getByRequestId(cleanReqId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                val orig = db.accountTxnDao().getById(originalTxnId)
                    ?: throw MissingEntitySignal("account_txn")
                if (orig.txnType != AccountTxnType.OTHER_INCOME.name || orig.direction != Direction.IN.name) {
                    throw ValidationSignal("income.reversal.originalTxnId", "not_other_income")
                }
                if (DatabaseSupport.isInClosedPeriod(db, now) ||
                    DatabaseSupport.isInClosedPeriod(db, orig.occurredAtEpochMs)
                ) {
                    throw ValidationSignal("income.reversal.date", "closed_period")
                }
                val priorReversals = db.accountTxnDao().getByReference("OTHER_INCOME_REVERSAL", orig.id)
                if (priorReversals.isNotEmpty()) {
                    throw ValidationSignal("income.reversal.originalTxnId", "already_reversed")
                }

                val account = db.financialAccountDao().getById(orig.accountId)
                    ?: throw MissingEntitySignal("financial_account")
                FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, account.currencyCode)

                val nextBalance = Math.subtractExact(account.currentBalanceMinor, orig.amountMinor)
                if (!allowNegativeBalance && nextBalance < 0L) {
                    throw ValidationSignal("income.reversal.amount", "insufficient_balance")
                }

                val newRevId = idGenerator.nextId()
                val cleanReason = reason.trim()
                val desc = if (cleanReason.isNotEmpty()) {
                    "Reversal of other income: $cleanReason"
                } else {
                    "Reversal of other income"
                }
                db.accountTxnDao().insert(
                    AccountTxnEntity(
                        id = newRevId,
                        clientRequestId = cleanReqId,
                        accountId = account.id,
                        txnType = AccountTxnType.OTHER_INCOME.name,
                        direction = Direction.OUT.name,
                        amountMinor = orig.amountMinor,
                        affectsOperatingExpense = false,
                        referenceType = "OTHER_INCOME_REVERSAL",
                        referenceId = orig.id,
                        description = desc,
                        occurredAtEpochMs = now
                    )
                )
                db.financialAccountDao().update(
                    account.copy(currentBalanceMinor = nextBalance, updatedAtEpochMs = now)
                )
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
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("reverseOtherIncome"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("reverseOtherIncome"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    suspend fun sumNetOtherIncome(startEpochMs: Long, endEpochMs: Long): Long =
        db.accountTxnDao().sumNetOtherIncome(startEpochMs, endEpochMs)

    private class MissingEntitySignal(val entity: String) : RuntimeException()
    private class ValidationSignal(val field: String, val rule: String) : RuntimeException()
}
