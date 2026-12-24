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
import com.nexora.pos.core.database.entity.FinancialAccountEntity
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.AccountType
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.Direction
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.NexoraCurrencyException
import com.nexora.pos.core.domain.model.NexoraOverflowException
import kotlinx.coroutines.flow.Flow
import kotlin.math.abs

data class ReconciliationResult(
    val accountId: String,
    val adjustmentTxnId: String?,
    val expectedBalanceMinor: Long,
    val actualBalanceMinor: Long,
    val differenceMinor: Long,
    val reconciledAtEpochMs: Long
)

data class AccountBalanceCheck(
    val accountId: String,
    val accountName: String,
    val openingBalanceMinor: Long,
    val operationalLedgerNetMinor: Long,
    val allLedgerNetMinor: Long,
    val expectedBalanceMinor: Long,
    val currentBalanceMinor: Long,
    val balanced: Boolean
)

/**
 * Clean-rebuild Phase 5 repository managing financial accounts, atomic transfers,
 * unified ledger reads, and auditable balance reconciliations.
 *
 * Room Schema v1 notes:
 * - Multiple accounts of the same AccountType (CASH, KBZ_PAY, WAVE_PAY, BANK, OTHER_MOBILE) are supported.
 * - Optional account reference/number/notes are stored in `accountNumber` (no separate description column in v1).
 * - Opening balance is stored directly on `financial_accounts.openingBalanceMinor` and is NOT duplicated
 *   as an OPENING_BALANCE row in `account_txns`, so the invariant holds identically:
 *     `currentBalanceMinor == openingBalanceMinor + SUM(account_txns WHERE txnType != 'OPENING_BALANCE')`.
 * - Transfers and reconciliation adjustments always set `affectsOperatingExpense = false` and are never
 *   classified as income or operating expenses.
 */
class FinanceAccountRepository(
    private val db: NexoraDatabase,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val logger: NexoraLogger
) {
    val activeAccounts: Flow<List<FinancialAccountEntity>> = db.financialAccountDao().observeActive()
    val allAccounts: Flow<List<FinancialAccountEntity>> = db.financialAccountDao().observeAll()

    fun observeTransactionsForAccount(accountId: String): Flow<List<AccountTxnEntity>> =
        db.accountTxnDao().observeForAccount(accountId)

    fun observeAllTransactions(): Flow<List<AccountTxnEntity>> =
        db.accountTxnDao().observeAll()

    suspend fun getById(accountId: String): FinancialAccountEntity? =
        db.financialAccountDao().getById(accountId)

    suspend fun getAll(): List<FinancialAccountEntity> =
        db.financialAccountDao().getAll()

    suspend fun getTransactionsByTransferGroup(transferGroupId: String): List<AccountTxnEntity> =
        db.accountTxnDao().getByTransferGroup(transferGroupId)

    suspend fun saveAccount(
        existingId: String?,
        name: String,
        type: AccountType,
        accountNumber: String = "",
        openingBalance: MoneyMinor = MoneyMinor.ZERO
    ): NexoraResult<String> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("account.name", "required"))
        }
        if (existingId == null && openingBalance.value < 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("account.openingBalance", "non_negative"))
        }

        return try {
            val id = db.withTransaction {
                val now = clock.nowEpochMs()
                val dup = db.financialAccountDao().getByName(cleanName)
                if (dup != null && dup.id != existingId) {
                    throw DuplicateNameSignal(cleanName)
                }

                if (existingId == null) {
                    val newId = idGenerator.nextId()
                    db.financialAccountDao().insert(
                        FinancialAccountEntity(
                            id = newId,
                            name = cleanName,
                            type = type.name,
                            accountNumber = accountNumber.trim(),
                            currencyCode = DEFAULT_CURRENCY_CODE,
                            openingBalanceMinor = openingBalance.value,
                            currentBalanceMinor = openingBalance.value,
                            isSystem = false,
                            isActive = true,
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now
                        )
                    )
                    newId
                } else {
                    val cur = db.financialAccountDao().getById(existingId)
                        ?: throw MissingEntitySignal("financial_account")
                    // Never silently overwrite openingBalanceMinor or currentBalanceMinor on edit
                    db.financialAccountDao().update(
                        cur.copy(
                            name = cleanName,
                            type = if (cur.isSystem) cur.type else type.name,
                            accountNumber = accountNumber.trim(),
                            updatedAtEpochMs = now
                        )
                    )
                    existingId
                }
            }
            NexoraResult.Success(id)
        } catch (d: DuplicateNameSignal) {
            NexoraResult.Failure(NexoraError.DuplicateIdentifier(IdentifierKind.NAME, d.name))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    suspend fun setAccountActive(accountId: String, active: Boolean): NexoraResult<Unit> = try {
        db.withTransaction {
            val cur = db.financialAccountDao().getById(accountId)
                ?: throw MissingEntitySignal("financial_account")
            db.financialAccountDao().update(
                cur.copy(isActive = active, updatedAtEpochMs = clock.nowEpochMs())
            )
        }
        NexoraResult.Success(Unit)
    } catch (m: MissingEntitySignal) {
        NexoraResult.Failure(NexoraError.NotFound(m.entity))
    }

    /**
     * Atomically transfers [amount] from [fromAccountId] to [toAccountId].
     * Returns the stable `transferGroupId` linking the debit and credit legs.
     */
    suspend fun transferBetweenAccounts(
        clientRequestId: String,
        fromAccountId: String,
        toAccountId: String,
        amount: MoneyMinor,
        note: String = "",
        allowNegativeBalance: Boolean = false
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("transfer.clientRequestId", "required"))
        }
        if (fromAccountId == toAccountId) {
            return NexoraResult.Failure(NexoraError.ValidationError("transfer.accounts", "same_account"))
        }
        if (amount.value <= 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("transfer.amount", "positive"))
        }

        return try {
            val groupId = db.withTransaction {
                val existingOut = db.accountTxnDao().getByRequestId("$cleanReqId-out")
                if (existingOut != null) {
                    return@withTransaction existingOut.transferGroupId ?: existingOut.id
                }

                val now = clock.nowEpochMs()
                if (DatabaseSupport.isInClosedPeriod(db, now)) {
                    throw ValidationSignal("transfer.date", "closed_period")
                }

                val source = db.financialAccountDao().getById(fromAccountId)
                    ?: throw MissingEntitySignal("source_account")
                val dest = db.financialAccountDao().getById(toAccountId)
                    ?: throw MissingEntitySignal("destination_account")

                if (!source.isActive) {
                    throw ValidationSignal("transfer.fromAccountId", "inactive")
                }
                if (!dest.isActive) {
                    throw ValidationSignal("transfer.toAccountId", "inactive")
                }
                FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, source.currencyCode)
                FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, dest.currencyCode)

                val nextSourceBalance = Math.subtractExact(source.currentBalanceMinor, amount.value)
                val nextDestBalance = Math.addExact(dest.currentBalanceMinor, amount.value)
                if (!allowNegativeBalance && nextSourceBalance < 0L) {
                    throw ValidationSignal("transfer.amount", "insufficient_balance")
                }

                val transferGroupId = idGenerator.nextId()
                val cleanNote = note.trim()
                val outDesc = if (cleanNote.isNotEmpty()) "Transfer to ${dest.name}: $cleanNote" else "Transfer to ${dest.name}"
                val inDesc = if (cleanNote.isNotEmpty()) "Transfer from ${source.name}: $cleanNote" else "Transfer from ${source.name}"

                db.accountTxnDao().insert(
                    AccountTxnEntity(
                        id = idGenerator.nextId(),
                        clientRequestId = "$cleanReqId-out",
                        accountId = source.id,
                        txnType = AccountTxnType.TRANSFER_OUT.name,
                        direction = Direction.OUT.name,
                        amountMinor = amount.value,
                        transferGroupId = transferGroupId,
                        affectsOperatingExpense = false,
                        referenceType = "TRANSFER",
                        referenceId = transferGroupId,
                        description = outDesc,
                        occurredAtEpochMs = now
                    )
                )
                db.accountTxnDao().insert(
                    AccountTxnEntity(
                        id = idGenerator.nextId(),
                        clientRequestId = "$cleanReqId-in",
                        accountId = dest.id,
                        txnType = AccountTxnType.TRANSFER_IN.name,
                        direction = Direction.IN.name,
                        amountMinor = amount.value,
                        transferGroupId = transferGroupId,
                        affectsOperatingExpense = false,
                        referenceType = "TRANSFER",
                        referenceId = transferGroupId,
                        description = inDesc,
                        occurredAtEpochMs = now
                    )
                )
                db.financialAccountDao().update(source.copy(currentBalanceMinor = nextSourceBalance, updatedAtEpochMs = now))
                db.financialAccountDao().update(dest.copy(currentBalanceMinor = nextDestBalance, updatedAtEpochMs = now))

                logger.log(LogLevel.INFO, "FIN", "Completed account transfer $transferGroupId")
                transferGroupId
            }
            NexoraResult.Success(groupId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (cur: NexoraCurrencyException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(DEFAULT_CURRENCY_CODE, cur.message ?: "unknown"))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("transferBetweenAccounts"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("transferBetweenAccounts"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    /**
     * Reconciles an account against a manually counted [actualBalance] without ever
     * silently overwriting `currentBalanceMinor`.
     * Posts an immutable RECONCILIATION_ADJUSTMENT ledger entry if difference != 0.
     */
    suspend fun reconcileAccount(
        clientRequestId: String,
        accountId: String,
        actualBalance: MoneyMinor,
        notes: String = "",
        reconciledAtEpochMs: Long? = null
    ): NexoraResult<ReconciliationResult> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("reconciliation.clientRequestId", "required"))
        }
        if (actualBalance.value < 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("reconciliation.actualBalance", "non_negative"))
        }

        return try {
            val result = db.withTransaction {
                val existing = db.accountTxnDao().getByRequestId(cleanReqId)
                if (existing != null) {
                    val account = db.financialAccountDao().getById(existing.accountId)
                        ?: throw MissingEntitySignal("financial_account")
                    val signedDelta = if (existing.direction == Direction.IN.name) {
                        existing.amountMinor
                    } else {
                        Math.negateExact(existing.amountMinor)
                    }
                    val expected = Math.subtractExact(account.currentBalanceMinor, signedDelta)
                    return@withTransaction ReconciliationResult(
                        accountId = existing.accountId,
                        adjustmentTxnId = existing.id,
                        expectedBalanceMinor = expected,
                        actualBalanceMinor = account.currentBalanceMinor,
                        differenceMinor = signedDelta,
                        reconciledAtEpochMs = existing.occurredAtEpochMs
                    )
                }

                val now = clock.nowEpochMs()
                val effectiveTs = reconciledAtEpochMs ?: now
                if (DatabaseSupport.isInClosedPeriod(db, now) ||
                    DatabaseSupport.isInClosedPeriod(db, effectiveTs)
                ) {
                    throw ValidationSignal("reconciliation.date", "closed_period")
                }

                val account = db.financialAccountDao().getById(accountId)
                    ?: throw MissingEntitySignal("financial_account")
                FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, account.currencyCode)

                val expected = account.currentBalanceMinor
                val diff = Math.subtractExact(actualBalance.value, expected)
                if (diff == Long.MIN_VALUE) {
                    throw NexoraOverflowException("reconciliation diff overflow")
                }

                val txnId = if (diff != 0L) {
                    val newId = idGenerator.nextId()
                    val cleanNote = notes.trim()
                    val desc = if (cleanNote.isNotEmpty()) {
                        "Reconciliation adjustment (expected=$expected, actual=${actualBalance.value}): $cleanNote"
                    } else {
                        "Reconciliation adjustment (expected=$expected, actual=${actualBalance.value})"
                    }
                    db.accountTxnDao().insert(
                        AccountTxnEntity(
                            id = newId,
                            clientRequestId = cleanReqId,
                            accountId = account.id,
                            txnType = AccountTxnType.RECONCILIATION_ADJUSTMENT.name,
                            direction = if (diff > 0L) Direction.IN.name else Direction.OUT.name,
                            amountMinor = abs(diff),
                            affectsOperatingExpense = false,
                            referenceType = "RECONCILIATION",
                            referenceId = account.id,
                            description = desc,
                            occurredAtEpochMs = effectiveTs
                        )
                    )
                    db.financialAccountDao().adjustBalance(account.id, diff, now)
                    newId
                } else {
                    null
                }

                logger.log(LogLevel.INFO, "FIN", "Reconciled account ${account.id} (adjusted=${txnId != null})")
                ReconciliationResult(
                    accountId = account.id,
                    adjustmentTxnId = txnId,
                    expectedBalanceMinor = expected,
                    actualBalanceMinor = actualBalance.value,
                    differenceMinor = diff,
                    reconciledAtEpochMs = effectiveTs
                )
            }
            NexoraResult.Success(result)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (cur: NexoraCurrencyException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(DEFAULT_CURRENCY_CODE, cur.message ?: "unknown"))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("reconcileAccount"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("reconcileAccount"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    suspend fun verifyAccountBalanceInvariant(accountId: String): AccountBalanceCheck? {
        val account = db.financialAccountDao().getById(accountId) ?: return null
        val operationalNet = db.accountTxnDao().sumOperationalNetForAccount(account.id)
        val allNet = db.accountTxnDao().sumNetForAccount(account.id)
        val expected = Math.addExact(account.openingBalanceMinor, operationalNet)
        return AccountBalanceCheck(
            accountId = account.id,
            accountName = account.name,
            openingBalanceMinor = account.openingBalanceMinor,
            operationalLedgerNetMinor = operationalNet,
            allLedgerNetMinor = allNet,
            expectedBalanceMinor = expected,
            currentBalanceMinor = account.currentBalanceMinor,
            balanced = expected == account.currentBalanceMinor
        )
    }

    suspend fun verifyAllAccountBalances(): List<AccountBalanceCheck> =
        db.financialAccountDao().getAll().mapNotNull { verifyAccountBalanceInvariant(it.id) }

    private class DuplicateNameSignal(val name: String) : RuntimeException()
    private class MissingEntitySignal(val entity: String) : RuntimeException()
    private class ValidationSignal(val field: String, val rule: String) : RuntimeException()
}
