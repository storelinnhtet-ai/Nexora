package com.nexora.pos.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.nexora.pos.core.database.entity.CustomerEntity
import com.nexora.pos.core.database.entity.CustomerPaymentAllocationEntity
import com.nexora.pos.core.database.entity.PaymentEntity
import com.nexora.pos.core.database.entity.RefundEntity
import com.nexora.pos.core.database.entity.RefundItemEntity
import com.nexora.pos.core.database.entity.SaleEntity
import com.nexora.pos.core.database.entity.SaleLineItemEntity
import com.nexora.pos.core.database.entity.SupplierPaymentAllocationEntity
import kotlinx.coroutines.flow.Flow

data class SalePeriodAgg(
    val salesCount: Int,
    val subtotalMinor: Long,
    val orderDiscountMinor: Long,
    val taxCollectedMinor: Long,
    val salesTotalMinor: Long,
    val grossCogsMinor: Long
)

data class RefundPeriodAgg(
    val refundCount: Int,
    val refundsMinor: Long,
    val taxReversedMinor: Long,
    val cogsReversalMinor: Long
)

@Dao
interface CustomerDao {
    @Query("SELECT * FROM customers WHERE isArchived = 0 ORDER BY name ASC")
    fun observeActive(): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers ORDER BY isArchived ASC, name ASC")
    fun observeAll(): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers WHERE receivableMinor > 0 ORDER BY receivableMinor DESC, name ASC, id ASC")
    fun observeWithOutstanding(): Flow<List<CustomerEntity>>

    @Query("SELECT COALESCE(SUM(receivableMinor), 0) FROM customers")
    fun observeTotalReceivable(): Flow<Long>

    @Query("SELECT COALESCE(SUM(receivableMinor), 0) FROM customers")
    suspend fun sumTotalReceivable(): Long

    @Query("SELECT * FROM customers WHERE isArchived = 0 AND (name LIKE '%' || :query || '%' OR phone LIKE '%' || :query || '%') ORDER BY name ASC")
    fun searchActive(query: String): Flow<List<CustomerEntity>>

    @Query("SELECT * FROM customers WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CustomerEntity?

    @Query("SELECT COUNT(*) FROM sales WHERE customerId = :customerId")
    suspend fun countLinkedSales(customerId: String): Int

    @Query("SELECT COUNT(*) FROM payments WHERE customerId = :customerId")
    suspend fun countLinkedPayments(customerId: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: CustomerEntity)

    @Update
    suspend fun update(entity: CustomerEntity)

    @Query("UPDATE customers SET receivableMinor = receivableMinor + :deltaMinor, updatedAtEpochMs = :now WHERE id = :customerId")
    suspend fun adjustReceivable(customerId: String, deltaMinor: Long, now: Long)

    @Query("DELETE FROM customers WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface SaleDao {
    @Query("SELECT * FROM sales ORDER BY soldAtEpochMs DESC, id DESC")
    fun observeAll(): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE soldAtEpochMs BETWEEN :startEpochMs AND :endEpochMs ORDER BY soldAtEpochMs DESC, id DESC")
    fun observeInRange(startEpochMs: Long, endEpochMs: Long): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE customerId = :customerId ORDER BY soldAtEpochMs DESC, id DESC")
    fun observeForCustomer(customerId: String): Flow<List<SaleEntity>>

    @Query("SELECT * FROM sales WHERE customerId = :customerId AND dueMinor > 0 ORDER BY soldAtEpochMs ASC, id ASC")
    suspend fun getOpenForCustomer(customerId: String): List<SaleEntity>

    @Query(
        """
        SELECT
            COUNT(*) AS salesCount,
            COALESCE(SUM(subtotalMinor), 0) AS subtotalMinor,
            COALESCE(SUM(orderDiscountMinor), 0) AS orderDiscountMinor,
            COALESCE(SUM(taxMinor), 0) AS taxCollectedMinor,
            COALESCE(SUM(totalMinor), 0) AS salesTotalMinor,
            COALESCE(SUM(totalCogsSnapshotMinor), 0) AS grossCogsMinor
        FROM sales
        WHERE soldAtEpochMs BETWEEN :startEpochMs AND :endEpochMs
        """
    )
    suspend fun aggregateInRange(startEpochMs: Long, endEpochMs: Long): SalePeriodAgg

    @Query(
        """
        SELECT
            COUNT(*) AS salesCount,
            COALESCE(SUM(subtotalMinor), 0) AS subtotalMinor,
            COALESCE(SUM(orderDiscountMinor), 0) AS orderDiscountMinor,
            COALESCE(SUM(taxMinor), 0) AS taxCollectedMinor,
            COALESCE(SUM(totalMinor), 0) AS salesTotalMinor,
            COALESCE(SUM(totalCogsSnapshotMinor), 0) AS grossCogsMinor
        FROM sales
        WHERE soldAtEpochMs BETWEEN :startEpochMs AND :endEpochMs
        """
    )
    fun observeAggregateInRange(startEpochMs: Long, endEpochMs: Long): Flow<SalePeriodAgg>

    @Query(
        """
        SELECT COALESCE(SUM(li.lineDiscountMinor), 0)
        FROM sale_line_items li
        INNER JOIN sales s ON li.saleId = s.id
        WHERE s.soldAtEpochMs BETWEEN :startEpochMs AND :endEpochMs
        """
    )
    suspend fun sumLineDiscountsInRange(startEpochMs: Long, endEpochMs: Long): Long

    @Query("SELECT * FROM sales WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SaleEntity?

    @Query("SELECT * FROM sales WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): SaleEntity?

    @Query("SELECT * FROM sale_line_items WHERE saleId = :saleId ORDER BY id ASC")
    suspend fun getLineItems(saleId: String): List<SaleLineItemEntity>

    @Query("SELECT * FROM sale_line_items WHERE id = :id LIMIT 1")
    suspend fun getLineItemById(id: String): SaleLineItemEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: SaleEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertLineItems(items: List<SaleLineItemEntity>)

    @Update
    suspend fun update(entity: SaleEntity)

    @Update
    suspend fun updateLineItem(item: SaleLineItemEntity)
}

@Dao
interface RefundDao {
    @Query("SELECT * FROM refunds WHERE saleId = :saleId ORDER BY refundedAtEpochMs DESC, id DESC")
    fun observeForSale(saleId: String): Flow<List<RefundEntity>>

    @Query("SELECT * FROM refunds WHERE refundedAtEpochMs BETWEEN :startEpochMs AND :endEpochMs ORDER BY refundedAtEpochMs DESC, id DESC")
    fun observeInRange(startEpochMs: Long, endEpochMs: Long): Flow<List<RefundEntity>>

    @Query("SELECT * FROM refunds WHERE creditReducedMinor > 0 ORDER BY refundedAtEpochMs DESC, id DESC")
    fun observeCreditReductions(): Flow<List<RefundEntity>>

    @Query(
        """
        SELECT
            COUNT(*) AS refundCount,
            COALESCE(SUM(refundTotalMinor), 0) AS refundsMinor,
            COALESCE(SUM(taxReversedMinor), 0) AS taxReversedMinor,
            COALESCE(SUM(cogsReversalMinor), 0) AS cogsReversalMinor
        FROM refunds
        WHERE refundedAtEpochMs BETWEEN :startEpochMs AND :endEpochMs
        """
    )
    suspend fun aggregateInRange(startEpochMs: Long, endEpochMs: Long): RefundPeriodAgg

    @Query(
        """
        SELECT
            COUNT(*) AS refundCount,
            COALESCE(SUM(refundTotalMinor), 0) AS refundsMinor,
            COALESCE(SUM(taxReversedMinor), 0) AS taxReversedMinor,
            COALESCE(SUM(cogsReversalMinor), 0) AS cogsReversalMinor
        FROM refunds
        WHERE refundedAtEpochMs BETWEEN :startEpochMs AND :endEpochMs
        """
    )
    fun observeAggregateInRange(startEpochMs: Long, endEpochMs: Long): Flow<RefundPeriodAgg>

    @Query("SELECT * FROM refunds WHERE saleId = :saleId ORDER BY refundedAtEpochMs ASC, id ASC")
    suspend fun getForSale(saleId: String): List<RefundEntity>

    @Query("SELECT * FROM refunds WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): RefundEntity?

    @Query("SELECT * FROM refunds WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): RefundEntity?

    @Query("SELECT * FROM refund_items WHERE refundId = :refundId")
    suspend fun getItemsForRefund(refundId: String): List<RefundItemEntity>

    @Query("SELECT * FROM refund_items WHERE saleItemId = :saleItemId")
    suspend fun getItemsForSaleItem(saleItemId: String): List<RefundItemEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: RefundEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertItems(items: List<RefundItemEntity>)
}

@Dao
interface PaymentDao {
    @Query("SELECT * FROM payments WHERE accountId = :accountId ORDER BY paidAtEpochMs DESC, id DESC")
    fun observeForAccount(accountId: String): Flow<List<PaymentEntity>>

    @Query("SELECT * FROM payments WHERE customerId = :customerId ORDER BY paidAtEpochMs DESC, id DESC")
    fun observeForCustomer(customerId: String): Flow<List<PaymentEntity>>

    @Query("SELECT * FROM payments WHERE saleId = :saleId ORDER BY paidAtEpochMs ASC, id ASC")
    suspend fun getForSale(saleId: String): List<PaymentEntity>

    @Query("SELECT * FROM payments WHERE refundId = :refundId ORDER BY paidAtEpochMs ASC, id ASC")
    suspend fun getForRefund(refundId: String): List<PaymentEntity>

    @Query("SELECT * FROM payments WHERE purpose = 'CUSTOMER_CREDIT' ORDER BY paidAtEpochMs DESC, id DESC")
    fun observeAllCustomerCreditPayments(): Flow<List<PaymentEntity>>

    @Query("SELECT * FROM payments WHERE purpose = 'SUPPLIER' ORDER BY paidAtEpochMs DESC, id DESC")
    fun observeAllSupplierPayments(): Flow<List<PaymentEntity>>

    @Query(
        """
        SELECT COALESCE(SUM(p.amountMinor), 0)
        FROM payments p
        INNER JOIN sales s ON p.saleId = s.id
        WHERE p.purpose = 'SALE' AND p.direction = 'IN'
          AND s.soldAtEpochMs BETWEEN :startEpochMs AND :endEpochMs
        """
    )
    suspend fun sumSalePaymentsAtCheckoutInRange(startEpochMs: Long, endEpochMs: Long): Long

    @Query("SELECT * FROM payments WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): PaymentEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: PaymentEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCustomerAllocations(items: List<CustomerPaymentAllocationEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSupplierAllocations(items: List<SupplierPaymentAllocationEntity>)

    @Query("SELECT * FROM customer_payment_allocations WHERE paymentId = :paymentId")
    suspend fun getCustomerAllocations(paymentId: String): List<CustomerPaymentAllocationEntity>

    @Query("SELECT * FROM customer_payment_allocations WHERE saleId = :saleId")
    suspend fun getCustomerAllocationsForSale(saleId: String): List<CustomerPaymentAllocationEntity>

    @Query("SELECT * FROM customer_payment_allocations ORDER BY saleId ASC, id ASC")
    fun observeAllCustomerAllocations(): Flow<List<CustomerPaymentAllocationEntity>>

    @Query("SELECT * FROM supplier_payment_allocations WHERE paymentId = :paymentId")
    suspend fun getSupplierAllocations(paymentId: String): List<SupplierPaymentAllocationEntity>
}
