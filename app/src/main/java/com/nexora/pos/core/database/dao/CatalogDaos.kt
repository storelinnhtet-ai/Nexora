package com.nexora.pos.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.nexora.pos.core.database.entity.AuditItemEntity
import com.nexora.pos.core.database.entity.AuditSessionEntity
import com.nexora.pos.core.database.entity.CategoryEntity
import com.nexora.pos.core.database.entity.ProductEntity
import com.nexora.pos.core.database.entity.ProductUnitEntity
import com.nexora.pos.core.database.entity.PurchaseOrderEntity
import com.nexora.pos.core.database.entity.PurchaseOrderItemEntity
import com.nexora.pos.core.database.entity.StockMovementEntity
import com.nexora.pos.core.database.entity.SupplierEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories WHERE isArchived = 0 ORDER BY sortOrder ASC, name ASC")
    fun observeActive(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY isArchived ASC, sortOrder ASC, name ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CategoryEntity?

    @Query("SELECT * FROM categories WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun getByName(name: String): CategoryEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: CategoryEntity)

    @Update
    suspend fun update(entity: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface SupplierDao {
    @Query("SELECT * FROM suppliers WHERE isArchived = 0 ORDER BY name ASC")
    fun observeActive(): Flow<List<SupplierEntity>>

    @Query("SELECT * FROM suppliers ORDER BY isArchived ASC, name ASC")
    fun observeAll(): Flow<List<SupplierEntity>>

    @Query("SELECT * FROM suppliers WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SupplierEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: SupplierEntity)

    @Update
    suspend fun update(entity: SupplierEntity)

    @Query("SELECT COALESCE(SUM(payableMinor), 0) FROM suppliers")
    fun observeTotalPayable(): Flow<Long>

    @Query("SELECT COALESCE(SUM(payableMinor), 0) FROM suppliers")
    suspend fun sumTotalPayable(): Long

    @Query("SELECT * FROM suppliers WHERE payableMinor > 0 ORDER BY payableMinor DESC, name ASC, id ASC")
    fun observeWithPayable(): Flow<List<SupplierEntity>>

    @Query("UPDATE suppliers SET payableMinor = payableMinor + :deltaMinor, updatedAtEpochMs = :now WHERE id = :supplierId")
    suspend fun adjustPayable(supplierId: String, deltaMinor: Long, now: Long)
}

@Dao
interface ProductDao {
    @Query("SELECT * FROM products WHERE isDeleted = 0 AND isArchived = 0 ORDER BY name ASC")
    fun observeActive(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products ORDER BY isDeleted ASC, isArchived ASC, name ASC")
    fun observeAllIncludingDeleted(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE isDeleted = 0 AND isArchived = 0 AND stockQtyMilli > 0 AND stockQtyMilli <= lowStockThresholdMilli ORDER BY stockQtyMilli ASC, name ASC")
    fun observeLowStock(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE isDeleted = 0 AND isArchived = 0 AND stockQtyMilli <= 0 ORDER BY name ASC")
    fun observeOutOfStock(): Flow<List<ProductEntity>>

    @Query("SELECT COUNT(*) FROM products WHERE isDeleted = 0 AND isArchived = 0 AND stockQtyMilli > 0 AND stockQtyMilli <= lowStockThresholdMilli")
    fun observeLowStockCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM products WHERE isDeleted = 0 AND isArchived = 0 AND stockQtyMilli <= 0")
    fun observeOutOfStockCount(): Flow<Int>

    @Query("SELECT * FROM products WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProductEntity?

    @Query("SELECT * FROM products WHERE productCode = :code LIMIT 1")
    suspend fun getByCode(code: String): ProductEntity?

    @Query("SELECT * FROM products WHERE barcode = :barcode AND isDeleted = 0 LIMIT 1")
    suspend fun getActiveByBarcode(barcode: String): ProductEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ProductEntity)

    @Update
    suspend fun update(entity: ProductEntity)

    @Query("UPDATE products SET stockQtyMilli = stockQtyMilli + :deltaMilli, updatedAtEpochMs = :now WHERE id = :productId")
    suspend fun adjustStock(productId: String, deltaMilli: Long, now: Long)

    @Query("DELETE FROM products WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface ProductUnitDao {
    @Query("SELECT * FROM product_units WHERE productId = :productId ORDER BY conversionFactorMilli ASC")
    fun observeForProduct(productId: String): Flow<List<ProductUnitEntity>>

    @Query("SELECT * FROM product_units WHERE productId = :productId ORDER BY conversionFactorMilli ASC")
    suspend fun getForProduct(productId: String): List<ProductUnitEntity>

    @Query("SELECT * FROM product_units WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProductUnitEntity?

    @Query("SELECT * FROM product_units WHERE productId = :productId AND LOWER(unitName) = LOWER(:unitName) LIMIT 1")
    suspend fun getByProductAndName(productId: String, unitName: String): ProductUnitEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ProductUnitEntity)

    @Update
    suspend fun update(entity: ProductUnitEntity)

    @Query("DELETE FROM product_units WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface PurchaseOrderDao {
    @Query("SELECT * FROM purchase_orders ORDER BY purchasedAtEpochMs DESC, id DESC")
    fun observeAll(): Flow<List<PurchaseOrderEntity>>

    @Query("SELECT * FROM purchase_orders WHERE dueMinor > 0 ORDER BY purchasedAtEpochMs ASC, id ASC")
    fun observeOpenAll(): Flow<List<PurchaseOrderEntity>>

    @Query("SELECT * FROM purchase_orders WHERE purchasedAtEpochMs BETWEEN :startEpochMs AND :endEpochMs ORDER BY purchasedAtEpochMs DESC, id DESC")
    fun observeInRange(startEpochMs: Long, endEpochMs: Long): Flow<List<PurchaseOrderEntity>>

    @Query("SELECT * FROM purchase_orders WHERE supplierId = :supplierId AND dueMinor > 0 ORDER BY purchasedAtEpochMs ASC, id ASC")
    suspend fun getOpenForSupplier(supplierId: String): List<PurchaseOrderEntity>

    @Query("SELECT * FROM purchase_orders WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): PurchaseOrderEntity?

    @Query("SELECT * FROM purchase_order_items WHERE purchaseOrderId = :poId")
    suspend fun getItems(poId: String): List<PurchaseOrderItemEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertHeader(entity: PurchaseOrderEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertItems(items: List<PurchaseOrderItemEntity>)

    @Update
    suspend fun updateHeader(entity: PurchaseOrderEntity)
}

@Dao
interface StockMovementDao {
    @Query("SELECT * FROM stock_movements WHERE productId = :productId ORDER BY createdAtEpochMs DESC, id DESC")
    fun observeForProduct(productId: String): Flow<List<StockMovementEntity>>

    @Query("SELECT * FROM stock_movements WHERE createdAtEpochMs BETWEEN :startEpochMs AND :endEpochMs ORDER BY createdAtEpochMs DESC, id DESC")
    fun observeInRange(startEpochMs: Long, endEpochMs: Long): Flow<List<StockMovementEntity>>

    @Query("SELECT * FROM stock_movements WHERE movementType = 'SUPPLIER_RETURN' AND createdAtEpochMs BETWEEN :startEpochMs AND :endEpochMs ORDER BY createdAtEpochMs DESC, id DESC")
    fun observeSupplierReturnsInRange(startEpochMs: Long, endEpochMs: Long): Flow<List<StockMovementEntity>>

    @Query("SELECT COALESCE(SUM(-qtyDeltaMilli), 0) FROM stock_movements WHERE movementType = 'DAMAGED_WRITE_OFF' AND createdAtEpochMs BETWEEN :startEpochMs AND :endEpochMs")
    suspend fun sumDamagedWriteOffQtyInRange(startEpochMs: Long, endEpochMs: Long): Long

    @Query("SELECT COALESCE(SUM(qtyDeltaMilli), 0) FROM stock_movements WHERE productId = :productId")
    suspend fun sumDeltaForProduct(productId: String): Long

    @Query("SELECT * FROM stock_movements WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): StockMovementEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: StockMovementEntity)
}

@Dao
interface AuditDao {
    @Query("SELECT * FROM audit_sessions ORDER BY auditedAtEpochMs DESC")
    fun observeSessions(): Flow<List<AuditSessionEntity>>

    @Query("SELECT * FROM audit_sessions WHERE id = :id LIMIT 1")
    suspend fun getSessionById(id: String): AuditSessionEntity?

    @Query("SELECT * FROM audit_items WHERE sessionId = :sessionId")
    suspend fun getItemsForSession(sessionId: String): List<AuditItemEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSession(session: AuditSessionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertItems(items: List<AuditItemEntity>)
}
