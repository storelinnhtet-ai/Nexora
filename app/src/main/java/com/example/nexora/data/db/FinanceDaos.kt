package com.example.nexora.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface FinancialAccountDao {
    @Query("SELECT * FROM financial_accounts WHERE isActive = 1 ORDER BY isSystem DESC, name ASC")
    fun observeActive(): Flow<List<FinancialAccountEntity>>

    @Query("SELECT * FROM financial_accounts ORDER BY isActive DESC, isSystem DESC, name ASC")
    fun observeAll(): Flow<List<FinancialAccountEntity>>

    @Query("SELECT * FROM financial_accounts")
    suspend fun getAll(): List<FinancialAccountEntity>

    @Query("SELECT * FROM financial_accounts WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): FinancialAccountEntity?

    @Query("SELECT * FROM financial_accounts WHERE type = :type AND isActive = 1 LIMIT 1")
    suspend fun getFirstByType(type: String): FinancialAccountEntity?

    @Query("SELECT COALESCE(SUM(currentBalanceMinor), 0) FROM financial_accounts WHERE isActive = 1 AND currencyCode = :currencyCode")
    fun observeTotalBalance(currencyCode: String): Flow<Long>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: FinancialAccountEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<FinancialAccountEntity>)

    @Update
    suspend fun update(entity: FinancialAccountEntity)

    @Query("UPDATE financial_accounts SET currentBalanceMinor = currentBalanceMinor + :deltaMinor, updatedAtEpochMs = :now WHERE id = :accountId")
    suspend fun adjustBalance(accountId: String, deltaMinor: Long, now: Long)

    @Query("DELETE FROM financial_accounts")
    suspend fun deleteAll()
}

@Dao
interface AccountTransactionDao {
    @Query("SELECT * FROM account_txns ORDER BY occurredAtEpochMs DESC LIMIT 300")
    fun observeRecent(): Flow<List<AccountTransactionEntity>>

    @Query("SELECT * FROM account_txns WHERE accountId = :accountId ORDER BY occurredAtEpochMs DESC LIMIT 300")
    fun observeForAccount(accountId: String): Flow<List<AccountTransactionEntity>>

    @Query("SELECT * FROM account_txns WHERE occurredAtEpochMs >= :startMs AND occurredAtEpochMs <= :endMs ORDER BY occurredAtEpochMs DESC")
    suspend fun getInRange(startMs: Long, endMs: Long): List<AccountTransactionEntity>

    @Query("SELECT * FROM account_txns WHERE occurredAtEpochMs >= :startMs AND occurredAtEpochMs <= :endMs ORDER BY occurredAtEpochMs DESC")
    fun observeInRange(startMs: Long, endMs: Long): Flow<List<AccountTransactionEntity>>

    @Query("SELECT * FROM account_txns")
    suspend fun getAll(): List<AccountTransactionEntity>

    @Query("SELECT * FROM account_txns WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): AccountTransactionEntity?

    @Query("SELECT COALESCE(SUM(CASE WHEN direction = 'IN' THEN amountMinor ELSE -amountMinor END), 0) FROM account_txns WHERE accountId = :accountId")
    suspend fun sumNetForAccount(accountId: String): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: AccountTransactionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<AccountTransactionEntity>)

    @Query("DELETE FROM account_txns")
    suspend fun deleteAll()
}

@Dao
interface ExpenseDao {
    @Query("SELECT * FROM expense_categories ORDER BY isSystem DESC, name ASC")
    fun observeCategories(): Flow<List<ExpenseCategoryEntity>>

    @Query("SELECT * FROM expense_categories")
    suspend fun getAllCategories(): List<ExpenseCategoryEntity>

    @Query("SELECT * FROM operating_expenses ORDER BY expenseAtEpochMs DESC LIMIT 200")
    fun observeRecent(): Flow<List<OperatingExpenseEntity>>

    @Query("SELECT * FROM operating_expenses WHERE expenseAtEpochMs >= :startMs AND expenseAtEpochMs <= :endMs ORDER BY expenseAtEpochMs DESC")
    suspend fun getInRange(startMs: Long, endMs: Long): List<OperatingExpenseEntity>

    @Query("SELECT * FROM operating_expenses WHERE expenseAtEpochMs >= :startMs AND expenseAtEpochMs <= :endMs ORDER BY expenseAtEpochMs DESC")
    fun observeInRange(startMs: Long, endMs: Long): Flow<List<OperatingExpenseEntity>>

    @Query("SELECT * FROM operating_expenses")
    suspend fun getAll(): List<OperatingExpenseEntity>

    @Query("SELECT * FROM operating_expenses WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): OperatingExpenseEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategory(entity: ExpenseCategoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAllCategories(entities: List<ExpenseCategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: OperatingExpenseEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<OperatingExpenseEntity>)

    @Query("DELETE FROM operating_expenses")
    suspend fun deleteAll()

    @Query("DELETE FROM expense_categories")
    suspend fun deleteAllCategories()
}

@Dao
interface DailyClosingDao {
    @Query("SELECT * FROM daily_closings ORDER BY closedAtEpochMs DESC")
    fun observeAll(): Flow<List<DailyClosingEntity>>

    @Query("SELECT * FROM daily_closings ORDER BY periodEndEpochMs DESC LIMIT 1")
    suspend fun getLatest(): DailyClosingEntity?

    @Query("SELECT * FROM daily_closings")
    suspend fun getAll(): List<DailyClosingEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: DailyClosingEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<DailyClosingEntity>)

    @Query("DELETE FROM daily_closings")
    suspend fun deleteAll()
}

@Dao
interface DocumentSequenceDao {
    @Query("SELECT * FROM document_sequences WHERE sequenceKey = :key LIMIT 1")
    suspend fun get(key: String): DocumentSequenceEntity?

    @Query("SELECT * FROM document_sequences")
    suspend fun getAll(): List<DocumentSequenceEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: DocumentSequenceEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<DocumentSequenceEntity>)

    @Query("DELETE FROM document_sequences")
    suspend fun deleteAll()
}
