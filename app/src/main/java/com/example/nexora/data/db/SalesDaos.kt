package com.example.nexora.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CustomerDao {
    @Query("SELECT * FROM customers WHERE isArchived = 0 ORDER BY name ASC")
    fun observeActive(): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers ORDER BY isArchived ASC, name ASC")
    fun observeAll(): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers")
    suspend fun getAll(): List<CustomerEntity>

    @Query("SELECT * FROM customers WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CustomerEntity?

    @Query("SELECT COALESCE(SUM(receivableMinor), 0) FROM customers WHERE isArchived = 0 AND currencyCode = :currencyCode")
    fun observeTotalReceivables(currencyCode: String): Flow<Long>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: CustomerEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CustomerEntity>)

    @Update
    suspend fun update(entity: CustomerEntity)

    @Query("UPDATE customers SET receivableMinor = receivableMinor + :deltaMinor, updatedAtEpochMs = :now WHERE id = :customerId")
    suspend fun adjustReceivable(customerId: String, deltaMinor: Long, now: Long)

    @Query("DELETE FROM customers")
    suspend fun deleteAll()
}

@Dao
interface SaleDao {
    @Query("SELECT * FROM sales ORDER BY soldAtEpochMs DESC")
    fun observeAll(): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE soldAtEpochMs >= :startMs AND soldAtEpochMs <= :endMs ORDER BY soldAtEpochMs DESC")
    fun observeInRange(startMs: Long, endMs: Long): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE soldAtEpochMs >= :startMs AND soldAtEpochMs <= :endMs ORDER BY soldAtEpochMs DESC")
    suspend fun getInRange(startMs: Long, endMs: Long): List<SaleEntity>

    @Query("SELECT * FROM sales")
    suspend fun getAll(): List<SaleEntity>

    @Query("SELECT * FROM sales WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SaleEntity?

    @Query("SELECT * FROM sales WHERE clientRequestId = :requestId LIMIT 1")
    suspend fun getByRequestId(requestId: String): SaleEntity?

    @Query("SELECT * FROM sales WHERE customerId = :customerId ORDER BY soldAtEpochMs DESC")
    fun observeForCustomer(customerId: String): Flow<List<SaleEntity>>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: SaleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<SaleEntity>)

    @Update
    suspend fun update(entity: SaleEntity)

    @Query("DELETE FROM sales")
    suspend fun deleteAll()
}

@Dao
interface SaleItemDao {
    @Query("SELECT * FROM sale_items WHERE saleId = :saleId")
    suspend fun getForSale(saleId: String): List<SaleItemEntity>

    @Query("SELECT * FROM sale_items WHERE saleId = :saleId")
    fun observeForSale(saleId: String): Flow<List<SaleItemEntity>>

    @Query("SELECT * FROM sale_items")
    suspend fun getAll(): List<SaleItemEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<SaleItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<SaleItemEntity>)

    @Query("UPDATE sale_items SET refundedBaseQtyMilli = refundedBaseQtyMilli + :deltaMilli WHERE id = :saleItemId")
    suspend fun addRefundedQty(saleItemId: String, deltaMilli: Long)

    @Query("DELETE FROM sale_items")
    suspend fun deleteAll()
}

@Dao
interface SalePaymentDao {
    @Query("SELECT * FROM sale_payments WHERE saleId = :saleId")
    suspend fun getForSale(saleId: String): List<SalePaymentEntity>

    @Query("SELECT * FROM sale_payments WHERE saleId = :saleId")
    fun observeForSale(saleId: String): Flow<List<SalePaymentEntity>>

    @Query("SELECT * FROM sale_payments")
    suspend fun getAll(): List<SalePaymentEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAll(entities: List<SalePaymentEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<SalePaymentEntity>)

    @Query("DELETE FROM sale_payments")
    suspend fun deleteAll()
}

@Dao
interface CustomerPaymentDao {
    @Query("SELECT * FROM customer_payments ORDER BY paidAtEpochMs DESC LIMIT 200")
    fun observeRecent(): Flow<List<CustomerPaymentEntity>>

    @Query("SELECT * FROM customer_payments WHERE customerId = :customerId ORDER BY paidAtEpochMs DESC")
    fun observeForCustomer(customerId: String): Flow<List<CustomerPaymentEntity>>

    @Query("SELECT * FROM customer_payments")
    suspend fun getAll(): List<CustomerPaymentEntity>

    @Query("SELECT * FROM customer_payments WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): CustomerPaymentEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: CustomerPaymentEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CustomerPaymentEntity>)

    @Query("DELETE FROM customer_payments")
    suspend fun deleteAll()
}

@Dao
interface RefundDao {
    @Query("SELECT * FROM refunds ORDER BY refundedAtEpochMs DESC")
    fun observeAll(): Flow<List<RefundEntity>>

    @Query("SELECT * FROM refunds WHERE saleId = :saleId ORDER BY refundedAtEpochMs DESC")
    fun observeForSale(saleId: String): Flow<List<RefundEntity>>

    @Query("SELECT * FROM refunds WHERE refundedAtEpochMs >= :startMs AND refundedAtEpochMs <= :endMs")
    suspend fun getInRange(startMs: Long, endMs: Long): List<RefundEntity>

    @Query("SELECT * FROM refunds WHERE refundedAtEpochMs >= :startMs AND refundedAtEpochMs <= :endMs")
    fun observeInRange(startMs: Long, endMs: Long): Flow<List<RefundEntity>>

    @Query("SELECT * FROM refunds")
    suspend fun getAll(): List<RefundEntity>

    @Query("SELECT * FROM refunds WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): RefundEntity?

    @Query("SELECT * FROM refund_items")
    suspend fun getAllItems(): List<RefundItemEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: RefundEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertItems(items: List<RefundItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<RefundEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAllItems(items: List<RefundItemEntity>)

    @Query("DELETE FROM refund_items")
    suspend fun deleteAllItems()

    @Query("DELETE FROM refunds")
    suspend fun deleteAll()
}
