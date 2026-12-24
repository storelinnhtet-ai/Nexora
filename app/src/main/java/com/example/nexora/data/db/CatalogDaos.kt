package com.example.nexora.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories WHERE isArchived = 0 ORDER BY sortOrder ASC, name ASC")
    fun observeActive(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY isArchived ASC, sortOrder ASC, name ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY sortOrder ASC, name ASC")
    suspend fun getAll(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CategoryEntity?

    @Query("SELECT * FROM categories WHERE LOWER(name) = LOWER(:name) LIMIT 1")
    suspend fun getByName(name: String): CategoryEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: CategoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<CategoryEntity>)

    @Update
    suspend fun update(entity: CategoryEntity)

    @Query("DELETE FROM categories")
    suspend fun deleteAll()
}

@Dao
interface SupplierDao {
    @Query("SELECT * FROM suppliers WHERE isArchived = 0 ORDER BY name ASC")
    fun observeActive(): Flow<List<SupplierEntity>>

    @Query("SELECT * FROM suppliers ORDER BY isArchived ASC, name ASC")
    fun observeAll(): Flow<List<SupplierEntity>>

    @Query("SELECT * FROM suppliers")
    suspend fun getAll(): List<SupplierEntity>

    @Query("SELECT * FROM suppliers WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): SupplierEntity?

    @Query("SELECT COALESCE(SUM(payableMinor), 0) FROM suppliers WHERE isArchived = 0 AND currencyCode = :currencyCode")
    fun observeTotalPayables(currencyCode: String): Flow<Long>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: SupplierEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<SupplierEntity>)

    @Update
    suspend fun update(entity: SupplierEntity)

    @Query("UPDATE suppliers SET payableMinor = payableMinor + :deltaMinor, updatedAtEpochMs = :now WHERE id = :supplierId")
    suspend fun adjustPayable(supplierId: String, deltaMinor: Long, now: Long)

    @Query("DELETE FROM suppliers")
    suspend fun deleteAll()
}

@Dao
interface ProductDao {
    @Query("SELECT * FROM products WHERE isDeleted = 0 AND isArchived = 0 ORDER BY name ASC")
    fun observeActive(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE isDeleted = 0 ORDER BY isArchived ASC, name ASC")
    fun observeNonDeleted(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products ORDER BY name ASC")
    fun observeAllIncludingDeleted(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products")
    suspend fun getAll(): List<ProductEntity>

    @Query("SELECT * FROM products WHERE isDeleted = 0 AND isArchived = 0 AND stockQtyMilli <= lowStockThresholdMilli ORDER BY stockQtyMilli ASC")
    fun observeLowStock(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM products WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ProductEntity?

    @Query("SELECT * FROM products WHERE productCode = :code LIMIT 1")
    suspend fun getByCode(code: String): ProductEntity?

    @Query("SELECT * FROM products WHERE barcode = :barcode AND isDeleted = 0 LIMIT 1")
    suspend fun getByBarcode(barcode: String): ProductEntity?

    @Query("SELECT COUNT(*) FROM sale_items WHERE productId = :productId")
    suspend fun countSaleReferences(productId: String): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: ProductEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ProductEntity>)

    @Update
    suspend fun update(entity: ProductEntity)

    @Query("UPDATE products SET stockQtyMilli = stockQtyMilli + :deltaMilli, updatedAtEpochMs = :now WHERE id = :productId")
    suspend fun adjustStock(productId: String, deltaMilli: Long, now: Long)

    @Query("DELETE FROM products WHERE id = :productId")
    suspend fun hardDeleteById(productId: String)

    @Query("DELETE FROM products")
    suspend fun deleteAll()
}

@Dao
interface ProductUnitDao {
    @Query("SELECT * FROM product_units WHERE productId = :productId ORDER BY conversionFactorMilli ASC")
    fun observeForProduct(productId: String): Flow<List<ProductUnitEntity>>

    @Query("SELECT * FROM product_units ORDER BY conversionFactorMilli ASC")
    fun observeAll(): Flow<List<ProductUnitEntity>>

    @Query("SELECT * FROM product_units")
    suspend fun getAll(): List<ProductUnitEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ProductUnitEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ProductUnitEntity>)

    @Query("DELETE FROM product_units WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM product_units")
    suspend fun deleteAll()
}

@Dao
interface StockMovementDao {
    @Query("SELECT * FROM stock_movements ORDER BY createdAtEpochMs DESC LIMIT 300")
    fun observeRecent(): Flow<List<StockMovementEntity>>

    @Query("SELECT * FROM stock_movements WHERE productId = :productId ORDER BY createdAtEpochMs DESC")
    fun observeForProduct(productId: String): Flow<List<StockMovementEntity>>

    @Query("SELECT * FROM stock_movements")
    suspend fun getAll(): List<StockMovementEntity>

    @Query("SELECT COALESCE(SUM(qtyDeltaMilli), 0) FROM stock_movements WHERE productId = :productId")
    suspend fun sumDeltaForProduct(productId: String): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: StockMovementEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<StockMovementEntity>)

    @Query("DELETE FROM stock_movements")
    suspend fun deleteAll()
}

@Dao
interface PurchaseOrderDao {
    @Query("SELECT * FROM purchase_orders ORDER BY purchasedAtEpochMs DESC LIMIT 200")
    fun observeRecent(): Flow<List<PurchaseOrderEntity>>

    @Query("SELECT * FROM purchase_orders")
    suspend fun getAll(): List<PurchaseOrderEntity>

    @Query("SELECT * FROM purchase_orders WHERE clientRequestId = :reqId LIMIT 1")
    suspend fun getByRequestId(reqId: String): PurchaseOrderEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entity: PurchaseOrderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<PurchaseOrderEntity>)

    @Query("DELETE FROM purchase_orders")
    suspend fun deleteAll()
}

@Dao
interface AuditDao {
    @Query("SELECT * FROM audit_sessions ORDER BY auditedAtEpochMs DESC")
    fun observeSessions(): Flow<List<AuditSessionEntity>>

    @Query("SELECT * FROM audit_items WHERE sessionId = :sessionId")
    suspend fun getItemsForSession(sessionId: String): List<AuditItemEntity>

    @Query("SELECT * FROM audit_sessions")
    suspend fun getAllSessions(): List<AuditSessionEntity>

    @Query("SELECT * FROM audit_items")
    suspend fun getAllItems(): List<AuditItemEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSession(session: AuditSessionEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertItems(items: List<AuditItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSessions(sessions: List<AuditSessionEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertItems(items: List<AuditItemEntity>)

    @Query("DELETE FROM audit_items")
    suspend fun deleteAllItems()

    @Query("DELETE FROM audit_sessions")
    suspend fun deleteAllSessions()
}
