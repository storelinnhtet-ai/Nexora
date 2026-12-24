package com.nexora.pos.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.nexora.pos.core.database.entity.AccountTxnEntity
import com.nexora.pos.core.database.entity.DailyClosingEntity
import com.nexora.pos.core.database.entity.DocumentSequenceEntity
import com.nexora.pos.core.database.entity.ExpenseCategoryEntity
import com.nexora.pos.core.database.entity.ExpenseEntity
import com.nexora.pos.core.database.entity.FinancialAccountEntity
import com.nexora.pos.core.database.entity.SchemaMetaEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface FinancialAccountDao {
    @Query("SELECT * FROM financial_accounts WHERE isActive = 1 ORDER BY isSystem DESC, name ASC, id ASC")
    fun observeActive(): Flow<List<FinancialAccountEntity>>

    @Query("SELECT * FROM financial_accounts ORDER BY isActive DESC, isSystem DESC, name ASC, id ASC")
    fun observeAll(): Flow<List<FinancialAccountEntity>>

    @Query("SELECT * FROM financial_accounts ORDER BY isActive DESC, isSystem DESC, name ASC, id ASC")
    suspend fun getAll(): List<FinancialAccountEntity>

    @Query("SELECT * FROM financial_accounts WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): FinancialAccountEntity?

    @Query("SELECT * FROM financial_accounts WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun getByName(name: String): FinancialAccountEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: FinancialAccountEntity)

    @Update
    suspend fun update(entity: FinancialAccountEntity)

    @Query("UPDATE financial_accounts SET currentBalanceMinor = currentBalanceMinor + :deltaMinor, updatedAtEpochMs = :now WHERE id = :accountId")
    suspend fun adjustBalance(accountId: String, deltaMinor: Long, now: Long)
}

@Dao
interface AccountTxnDao {
    @Query("SELECT * FROM account_txns WHERE accountId = :accountId ORDER BY occurredAtEpochMs DESC, id DESC")
    fun observeForAccount(accountId: String): Flow<List<AccountTxnEntity>>

    @Query("SELECT * FROM account_txns ORDER BY occurredAtEpochMs DESC, id DESC")
    fun observeAll(): Flow<List<AccountTxnEntity>>

    @Query("SELECT * FROM account_txns WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): AccountTxnEntity?

    @Query("SELECT * FROM account_txns WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): AccountTxnEntity?

    @Query("SELECT * FROM account_txns WHERE referenceType = :referenceType AND referenceId = :referenceId ORDER BY occurredAtEpochMs ASC, id ASC")
    suspend fun getByReference(referenceType: String, referenceId: String): List<AccountTxnEntity>

    @Query("SELECT * FROM account_txns WHERE transferGroupId = :groupId ORDER BY direction DESC, id ASC")
    suspend fun getByTransferGroup(groupId: String): List<AccountTxnEntity>

    @Query("SELECT COALESCE(SUM(CASE WHEN direction = 'IN' THEN amountMinor ELSE -amountMinor END), 0) FROM account_txns WHERE accountId = :accountId")
    suspend fun sumNetForAccount(accountId: String): Long

    @Query("SELECT COALESCE(SUM(CASE WHEN direction = 'IN' THEN amountMinor ELSE -amountMinor END), 0) FROM account_txns WHERE accountId = :accountId AND txnType != 'OPENING_BALANCE'")
    suspend fun sumOperationalNetForAccount(accountId: String): Long

    @Query("SELECT COALESCE(SUM(CASE WHEN direction = 'IN' THEN amountMinor ELSE -amountMinor END), 0) FROM account_txns WHERE txnType = 'OTHER_INCOME' AND occurredAtEpochMs BETWEEN :startEpochMs AND :endEpochMs")
    suspend fun sumNetOtherIncome(startEpochMs: Long, endEpochMs: Long): Long

    @Query("SELECT COALESCE(SUM(CASE WHEN direction = 'IN' THEN amountMinor ELSE -amountMinor END), 0) FROM account_txns WHERE txnType = 'OTHER_INCOME' AND occurredAtEpochMs BETWEEN :startEpochMs AND :endEpochMs")
    fun observeNetOtherIncome(startEpochMs: Long, endEpochMs: Long): Flow<Long>

    @Query("SELECT COALESCE(SUM(CASE WHEN direction = 'OUT' THEN amountMinor ELSE -amountMinor END), 0) FROM account_txns WHERE txnType = 'OPERATING_EXPENSE' AND affectsOperatingExpense = 1 AND occurredAtEpochMs BETWEEN :startEpochMs AND :endEpochMs")
    suspend fun sumNetOperatingExpenses(startEpochMs: Long, endEpochMs: Long): Long

    @Query("SELECT COALESCE(SUM(CASE WHEN direction = 'OUT' THEN amountMinor ELSE -amountMinor END), 0) FROM account_txns WHERE txnType = 'OPERATING_EXPENSE' AND affectsOperatingExpense = 1 AND occurredAtEpochMs BETWEEN :startEpochMs AND :endEpochMs")
    fun observeNetOperatingExpenses(startEpochMs: Long, endEpochMs: Long): Flow<Long>

    @Query(
        """
        SELECT COALESCE(SUM(t.amountMinor), 0)
        FROM account_txns t
        INNER JOIN financial_accounts a ON t.accountId = a.id
        WHERE t.txnType IN ('SALE_PAYMENT', 'CUSTOMER_CREDIT_PAYMENT')
          AND t.direction = 'IN'
          AND a.type = 'CASH'
          AND t.occurredAtEpochMs BETWEEN :startEpochMs AND :endEpochMs
        """
    )
    suspend fun sumCashCustomerReceiptsInRange(startEpochMs: Long, endEpochMs: Long): Long

    @Query(
        """
        SELECT COALESCE(SUM(t.amountMinor), 0)
        FROM account_txns t
        INNER JOIN financial_accounts a ON t.accountId = a.id
        WHERE t.txnType IN ('SALE_PAYMENT', 'CUSTOMER_CREDIT_PAYMENT')
          AND t.direction = 'IN'
          AND a.type != 'CASH'
          AND t.occurredAtEpochMs BETWEEN :startEpochMs AND :endEpochMs
        """
    )
    suspend fun sumNonCashCustomerReceiptsInRange(startEpochMs: Long, endEpochMs: Long): Long

    @Query("SELECT * FROM account_txns WHERE txnType = 'RECONCILIATION_ADJUSTMENT' AND occurredAtEpochMs BETWEEN :startEpochMs AND :endEpochMs ORDER BY occurredAtEpochMs DESC, id DESC")
    fun observeReconciliationsInRange(startEpochMs: Long, endEpochMs: Long): Flow<List<AccountTxnEntity>>

    @Query("SELECT * FROM account_txns WHERE txnType = 'OTHER_INCOME' AND occurredAtEpochMs BETWEEN :startEpochMs AND :endEpochMs ORDER BY occurredAtEpochMs DESC, id DESC")
    fun observeOtherIncomeInRange(startEpochMs: Long, endEpochMs: Long): Flow<List<AccountTxnEntity>>

    @Query("SELECT * FROM account_txns WHERE txnType = 'OPERATING_EXPENSE' AND affectsOperatingExpense = 1 AND occurredAtEpochMs BETWEEN :startEpochMs AND :endEpochMs ORDER BY occurredAtEpochMs DESC, id DESC")
    fun observeOperatingExpensesInRange(startEpochMs: Long, endEpochMs: Long): Flow<List<AccountTxnEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: AccountTxnEntity)
}

@Dao
interface ExpenseDao {
    @Query("SELECT * FROM expense_categories ORDER BY isSystem DESC, name ASC, id ASC")
    fun observeCategories(): Flow<List<ExpenseCategoryEntity>>

    @Query("SELECT * FROM expense_categories WHERE id = :id LIMIT 1")
    suspend fun getCategoryById(id: String): ExpenseCategoryEntity?

    @Query("SELECT * FROM expense_categories WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun getCategoryByName(name: String): ExpenseCategoryEntity?

    @Query("SELECT * FROM expenses ORDER BY expenseAtEpochMs DESC, id DESC")
    fun observeAll(): Flow<List<ExpenseEntity>>

    @Query("SELECT * FROM expenses WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ExpenseEntity?

    @Query("SELECT * FROM expenses WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): ExpenseEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategory(entity: ExpenseCategoryEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ExpenseEntity)

    @Update
    suspend fun update(entity: ExpenseEntity)
}

@Dao
interface ClosingAndMetaDao {
    @Query("SELECT * FROM daily_closings ORDER BY closedAtEpochMs DESC")
    fun observeClosings(): Flow<List<DailyClosingEntity>>

    @Query("SELECT * FROM daily_closings ORDER BY periodEndEpochMs DESC LIMIT 1")
    suspend fun getLatestClosing(): DailyClosingEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertClosing(entity: DailyClosingEntity)

    @Query("SELECT * FROM document_sequences WHERE sequenceKey = :key LIMIT 1")
    suspend fun getSequence(key: String): DocumentSequenceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSequence(entity: DocumentSequenceEntity)

    @Query("SELECT metaValue FROM schema_meta WHERE metaKey = :key LIMIT 1")
    suspend fun getMeta(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMeta(entity: SchemaMetaEntity)
}
