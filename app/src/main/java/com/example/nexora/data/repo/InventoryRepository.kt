package com.example.nexora.data.repo

import androidx.room.withTransaction
import com.example.nexora.data.db.AccountTransactionEntity
import com.example.nexora.data.db.AccountTransactionType
import com.example.nexora.data.db.AuditItemEntity
import com.example.nexora.data.db.AuditSessionEntity
import com.example.nexora.data.db.CategoryEntity
import com.example.nexora.data.db.NexoraDatabase
import com.example.nexora.data.db.ProductEntity
import com.example.nexora.data.db.ProductUnitEntity
import com.example.nexora.data.db.PurchaseOrderEntity
import com.example.nexora.data.db.StockMovementEntity
import com.example.nexora.data.db.StockMovementType
import com.example.nexora.data.db.SupplierEntity
import com.example.nexora.data.db.TransactionDirection
import com.example.nexora.domain.FinancialOverflowException
import com.example.nexora.domain.MoneyEngine
import com.example.nexora.domain.NexoraError
import com.example.nexora.domain.NexoraResult
import kotlinx.coroutines.flow.Flow
import java.util.UUID

data class AuditDraftEntry(
    val productId: String,
    val countedQtyMilli: Long,
    val reason: String
)

class InventoryRepository(private val db: NexoraDatabase) {

    val activeCategories: Flow<List<CategoryEntity>> = db.categoryDao().observeActive()
    val allCategories: Flow<List<CategoryEntity>> = db.categoryDao().observeAll()
    val activeSuppliers: Flow<List<SupplierEntity>> = db.supplierDao().observeActive()
    val allSuppliers: Flow<List<SupplierEntity>> = db.supplierDao().observeAll()
    val totalSupplierPayables: Flow<Long> =
        db.supplierDao().observeTotalPayables(MoneyEngine.DEFAULT_CURRENCY_CODE)

    val activeProducts: Flow<List<ProductEntity>> = db.productDao().observeActive()
    val nonDeletedProducts: Flow<List<ProductEntity>> = db.productDao().observeNonDeleted()
    val allProductsIncludingDeleted: Flow<List<ProductEntity>> =
        db.productDao().observeAllIncludingDeleted()
    val lowStockProducts: Flow<List<ProductEntity>> = db.productDao().observeLowStock()
    val allProductUnits: Flow<List<ProductUnitEntity>> = db.productUnitDao().observeAll()
    val recentMovements: Flow<List<StockMovementEntity>> = db.stockMovementDao().observeRecent()
    val recentPurchases: Flow<List<PurchaseOrderEntity>> = db.purchaseOrderDao().observeRecent()
    val auditSessions: Flow<List<AuditSessionEntity>> = db.auditDao().observeSessions()

    fun observeUnitsForProduct(productId: String): Flow<List<ProductUnitEntity>> =
        db.productUnitDao().observeForProduct(productId)

    fun observeMovementsForProduct(productId: String): Flow<List<StockMovementEntity>> =
        db.stockMovementDao().observeForProduct(productId)

    suspend fun saveCategory(
        id: String?,
        name: String,
        description: String,
        imagePath: String?,
        isArchived: Boolean = false
    ): NexoraResult<CategoryEntity> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return NexoraResult.Failure(NexoraError.Validation("name", "Required"))
        val now = System.currentTimeMillis()
        val existingByName = db.categoryDao().getByName(cleanName)
        if (existingByName != null && existingByName.id != id) {
            return NexoraResult.Failure(NexoraError.DuplicateCode(cleanName))
        }
        return runCatching {
            val entity = if (id == null) {
                CategoryEntity(
                    id = UUID.randomUUID().toString(),
                    name = cleanName,
                    description = description.trim(),
                    imagePath = imagePath,
                    isArchived = false,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                ).also { db.categoryDao().insert(it) }
            } else {
                val old = db.categoryDao().getById(id)
                    ?: return NexoraResult.Failure(NexoraError.NotFound("Category"))
                old.copy(
                    name = cleanName,
                    description = description.trim(),
                    imagePath = imagePath ?: old.imagePath,
                    isArchived = isArchived,
                    updatedAtEpochMs = now
                ).also { db.categoryDao().update(it) }
            }
            NexoraResult.Success(entity)
        }.getOrElse { NexoraResult.Failure(NexoraError.StorageError(it.message ?: "Category save failed")) }
    }

    suspend fun setCategoryArchived(id: String, archived: Boolean): NexoraResult<Unit> {
        val old = db.categoryDao().getById(id)
            ?: return NexoraResult.Failure(NexoraError.NotFound("Category"))
        db.categoryDao().update(old.copy(isArchived = archived, updatedAtEpochMs = System.currentTimeMillis()))
        return NexoraResult.Success(Unit)
    }

    suspend fun saveSupplier(
        id: String?,
        name: String,
        phone: String,
        address: String,
        note: String,
        openingPayableMinor: Long = 0L
    ): NexoraResult<SupplierEntity> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return NexoraResult.Failure(NexoraError.Validation("name", "Required"))
        if (openingPayableMinor < 0L) return NexoraResult.Failure(NexoraError.Validation("payable", "Cannot be negative"))
        val now = System.currentTimeMillis()
        return runCatching {
            val entity = if (id == null) {
                SupplierEntity(
                    id = UUID.randomUUID().toString(),
                    name = cleanName,
                    phone = phone.trim(),
                    address = address.trim(),
                    note = note.trim(),
                    payableMinor = openingPayableMinor,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                ).also { db.supplierDao().insert(it) }
            } else {
                val old = db.supplierDao().getById(id)
                    ?: return NexoraResult.Failure(NexoraError.NotFound("Supplier"))
                old.copy(
                    name = cleanName,
                    phone = phone.trim(),
                    address = address.trim(),
                    note = note.trim(),
                    updatedAtEpochMs = now
                ).also { db.supplierDao().update(it) }
            }
            NexoraResult.Success(entity)
        }.getOrElse { NexoraResult.Failure(NexoraError.StorageError(it.message ?: "Supplier save failed")) }
    }

    suspend fun paySupplier(
        supplierId: String,
        accountId: String,
        amountMinor: Long,
        note: String,
        clientRequestId: String = UUID.randomUUID().toString()
    ): NexoraResult<Unit> {
        if (amountMinor <= 0L) return NexoraResult.Failure(NexoraError.Validation("amount", "Must be positive"))
        return try {
            db.withTransaction {
                if (db.accountTransactionDao().getByRequestId(clientRequestId) != null) {
                    return@withTransaction NexoraResult.Success(Unit)
                }
                val supplier = db.supplierDao().getById(supplierId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Supplier"))
                val account = db.financialAccountDao().getById(accountId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Account"))
                MoneyEngine.assertSameCurrency(supplier.currencyCode, account.currencyCode)
                if (amountMinor > supplier.payableMinor) {
                    return@withTransaction NexoraResult.Failure(
                        NexoraError.Validation("amount", "Exceeds payable balance")
                    )
                }
                val now = System.currentTimeMillis()
                db.supplierDao().adjustPayable(supplierId, -amountMinor, now)
                db.financialAccountDao().adjustBalance(accountId, -amountMinor, now)
                // Explicitly affectsOperatingExpense = false so COGS is never double-counted
                db.accountTransactionDao().insert(
                    AccountTransactionEntity(
                        id = UUID.randomUUID().toString(),
                        accountId = accountId,
                        txnType = AccountTransactionType.SUPPLIER_PAYMENT,
                        direction = TransactionDirection.OUT,
                        amountMinor = amountMinor,
                        currencyCode = account.currencyCode,
                        referenceType = "SUPPLIER",
                        referenceId = supplierId,
                        affectsOperatingExpense = false,
                        description = note.ifBlank { "Supplier payment: ${supplier.name}" },
                        clientRequestId = clientRequestId,
                        occurredAtEpochMs = now
                    )
                )
                NexoraResult.Success(Unit)
            }
        } catch (e: FinancialOverflowException) {
            NexoraResult.Failure(NexoraError.Overflow(e.message ?: "Overflow"))
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Supplier payment failed"))
        }
    }

    suspend fun saveProduct(
        id: String?,
        productCode: String,
        barcode: String?,
        name: String,
        categoryId: String,
        supplierId: String?,
        baseUnitName: String,
        purchasePriceMinor: Long,
        retailPriceMinor: Long,
        wholesalePriceMinor: Long,
        openingStockMilli: Long,
        lowStockThresholdMilli: Long,
        imagePath: String?,
        note: String,
        extraUnits: List<ProductUnitEntity> = emptyList()
    ): NexoraResult<ProductEntity> {
        val cleanCode = productCode.trim().uppercase()
        val cleanBarcode = barcode?.trim()?.takeIf { it.isNotEmpty() }
        val cleanName = name.trim()
        val cleanUnit = baseUnitName.trim().ifEmpty { "pcs" }
        if (cleanName.isEmpty()) return NexoraResult.Failure(NexoraError.Validation("name", "Required"))
        if (cleanCode.isEmpty()) return NexoraResult.Failure(NexoraError.Validation("code", "Required"))
        if (purchasePriceMinor < 0L || retailPriceMinor < 0L || wholesalePriceMinor < 0L) {
            return NexoraResult.Failure(NexoraError.Validation("price", "Cannot be negative"))
        }
        if (lowStockThresholdMilli < 0L) {
            return NexoraResult.Failure(NexoraError.Validation("lowStock", "Cannot be negative"))
        }
        return try {
            db.withTransaction {
                val existingCode = db.productDao().getByCode(cleanCode)
                if (existingCode != null && existingCode.id != id) {
                    return@withTransaction NexoraResult.Failure(NexoraError.DuplicateCode(cleanCode))
                }
                if (cleanBarcode != null) {
                    val existingBarcode = db.productDao().getByBarcode(cleanBarcode)
                    if (existingBarcode != null && existingBarcode.id != id) {
                        return@withTransaction NexoraResult.Failure(NexoraError.DuplicateBarcode(cleanBarcode))
                    }
                }
                val now = System.currentTimeMillis()
                val saved = if (id == null) {
                    if (openingStockMilli < 0L) {
                        return@withTransaction NexoraResult.Failure(NexoraError.Validation("stock", "Cannot be negative"))
                    }
                    val prodId = UUID.randomUUID().toString()
                    val entity = ProductEntity(
                        id = prodId,
                        productCode = cleanCode,
                        barcode = cleanBarcode,
                        name = cleanName,
                        categoryId = categoryId,
                        supplierId = supplierId,
                        baseUnitName = cleanUnit,
                        purchasePriceMinor = purchasePriceMinor,
                        retailPriceMinor = retailPriceMinor,
                        wholesalePriceMinor = wholesalePriceMinor,
                        stockQtyMilli = openingStockMilli,
                        lowStockThresholdMilli = lowStockThresholdMilli,
                        imagePath = imagePath,
                        note = note.trim(),
                        createdAtEpochMs = now,
                        updatedAtEpochMs = now
                    )
                    db.productDao().insert(entity)
                    if (openingStockMilli > 0L) {
                        db.stockMovementDao().insert(
                            StockMovementEntity(
                                id = UUID.randomUUID().toString(),
                                productId = prodId,
                                movementType = StockMovementType.OPENING_STOCK,
                                qtyDeltaMilli = openingStockMilli,
                                unitCostSnapshotMinor = purchasePriceMinor,
                                referenceType = "OPENING",
                                referenceId = prodId,
                                reason = "Opening stock",
                                clientRequestId = "open_$prodId",
                                createdAtEpochMs = now
                            )
                        )
                    }
                    entity
                } else {
                    val old = db.productDao().getById(id)
                        ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Product"))
                    old.copy(
                        productCode = cleanCode,
                        barcode = cleanBarcode,
                        name = cleanName,
                        categoryId = categoryId,
                        supplierId = supplierId,
                        baseUnitName = cleanUnit,
                        purchasePriceMinor = purchasePriceMinor,
                        retailPriceMinor = retailPriceMinor,
                        wholesalePriceMinor = wholesalePriceMinor,
                        lowStockThresholdMilli = lowStockThresholdMilli,
                        imagePath = imagePath ?: old.imagePath,
                        note = note.trim(),
                        updatedAtEpochMs = now
                    ).also { db.productDao().update(it) }
                }
                if (extraUnits.isNotEmpty()) {
                    db.productUnitDao().upsertAll(extraUnits.map { it.copy(productId = saved.id) })
                }
                NexoraResult.Success(saved)
            }
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Product save failed"))
        }
    }

    suspend fun archiveProduct(id: String, archived: Boolean): NexoraResult<Unit> {
        val old = db.productDao().getById(id)
            ?: return NexoraResult.Failure(NexoraError.NotFound("Product"))
        db.productDao().update(old.copy(isArchived = archived, updatedAtEpochMs = System.currentTimeMillis()))
        return NexoraResult.Success(Unit)
    }

    suspend fun deleteProduct(id: String): NexoraResult<Unit> {
        val old = db.productDao().getById(id)
            ?: return NexoraResult.Failure(NexoraError.NotFound("Product"))
        // Soft-delete preserves historical sales, stock logs, and foreign-key integrity
        db.productDao().update(
            old.copy(isDeleted = true, isArchived = true, updatedAtEpochMs = System.currentTimeMillis())
        )
        return NexoraResult.Success(Unit)
    }

    suspend fun restoreProduct(id: String): NexoraResult<Unit> {
        val old = db.productDao().getById(id)
            ?: return NexoraResult.Failure(NexoraError.NotFound("Product"))
        db.productDao().update(
            old.copy(isDeleted = false, isArchived = false, updatedAtEpochMs = System.currentTimeMillis())
        )
        return NexoraResult.Success(Unit)
    }

    suspend fun saveUnit(unit: ProductUnitEntity): NexoraResult<Unit> {
        if (unit.unitName.isBlank() || unit.conversionFactorMilli <= 0L) {
            return NexoraResult.Failure(NexoraError.Validation("unit", "Invalid unit or conversion factor"))
        }
        db.productUnitDao().upsert(unit)
        return NexoraResult.Success(Unit)
    }

    suspend fun deleteUnit(unitId: String) {
        db.productUnitDao().deleteById(unitId)
    }

    /**
     * Records a stock-in from a supplier purchase.
     * Supplier payment posts as SUPPLIER_PAYMENT (affectsOperatingExpense = false)
     * so cost is recognized strictly through COGS when items are sold.
     */
    suspend fun recordPurchaseStockIn(
        productId: String,
        supplierId: String?,
        qtyMilli: Long,
        unitCostMinor: Long,
        paidMinor: Long,
        accountId: String?,
        note: String,
        clientRequestId: String = UUID.randomUUID().toString()
    ): NexoraResult<Unit> {
        if (qtyMilli <= 0L) return NexoraResult.Failure(NexoraError.Validation("qty", "Must be positive"))
        if (unitCostMinor < 0L) return NexoraResult.Failure(NexoraError.Validation("cost", "Cannot be negative"))
        if (paidMinor < 0L) return NexoraResult.Failure(NexoraError.Validation("paid", "Cannot be negative"))
        return try {
            db.withTransaction {
                if (db.stockMovementDao().sumDeltaForProduct(productId) == Long.MIN_VALUE) {
                    throw FinancialOverflowException("Invalid state")
                }
                if (db.purchaseOrderDao().getByRequestId(clientRequestId) != null) {
                    return@withTransaction NexoraResult.Success(Unit)
                }
                val product = db.productDao().getById(productId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Product"))
                val totalMinor = MoneyEngine.lineGrossMinor(unitCostMinor, qtyMilli)
                if (paidMinor > totalMinor) {
                    return@withTransaction NexoraResult.Failure(
                        NexoraError.Validation("paid", "Cannot exceed purchase total")
                    )
                }
                val payableMinor = MoneyEngine.subtractExact(totalMinor, paidMinor)
                if (paidMinor > 0L && accountId == null) {
                    return@withTransaction NexoraResult.Failure(
                        NexoraError.Validation("account", "Account required when paid > 0")
                    )
                }
                if (payableMinor > 0L && supplierId == null) {
                    return@withTransaction NexoraResult.Failure(
                        NexoraError.Validation("supplier", "Supplier required for credit purchase")
                    )
                }
                val now = System.currentTimeMillis()
                val poId = UUID.randomUUID().toString()

                if (supplierId != null) {
                    db.purchaseOrderDao().insert(
                        PurchaseOrderEntity(
                            id = poId,
                            supplierId = supplierId,
                            productId = productId,
                            qtyMilli = qtyMilli,
                            unitCostMinor = unitCostMinor,
                            totalMinor = totalMinor,
                            paidMinor = paidMinor,
                            payableMinor = payableMinor,
                            accountId = accountId,
                            currencyCode = product.currencyCode,
                            note = note.trim(),
                            clientRequestId = clientRequestId,
                            purchasedAtEpochMs = now
                        )
                    )
                    if (payableMinor > 0L) {
                        db.supplierDao().adjustPayable(supplierId, payableMinor, now)
                    }
                }

                if (paidMinor > 0L && accountId != null) {
                    val acct = db.financialAccountDao().getById(accountId)
                        ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Account"))
                    MoneyEngine.assertSameCurrency(product.currencyCode, acct.currencyCode)
                    db.financialAccountDao().adjustBalance(accountId, -paidMinor, now)
                    db.accountTransactionDao().insert(
                        AccountTransactionEntity(
                            id = UUID.randomUUID().toString(),
                            accountId = accountId,
                            txnType = AccountTransactionType.SUPPLIER_PAYMENT,
                            direction = TransactionDirection.OUT,
                            amountMinor = paidMinor,
                            currencyCode = acct.currencyCode,
                            referenceType = "PURCHASE",
                            referenceId = poId,
                            affectsOperatingExpense = false,
                            description = note.ifBlank { "Stock purchase: ${product.name}" },
                            clientRequestId = "po_txn_$clientRequestId",
                            occurredAtEpochMs = now
                        )
                    )
                }

                db.productDao().update(
                    product.copy(
                        stockQtyMilli = MoneyEngine.addExact(product.stockQtyMilli, qtyMilli),
                        purchasePriceMinor = unitCostMinor,
                        supplierId = supplierId ?: product.supplierId,
                        updatedAtEpochMs = now
                    )
                )
                db.stockMovementDao().insert(
                    StockMovementEntity(
                        id = UUID.randomUUID().toString(),
                        productId = productId,
                        movementType = if (supplierId != null) StockMovementType.PURCHASE_IN else StockMovementType.MANUAL_IN,
                        qtyDeltaMilli = qtyMilli,
                        unitCostSnapshotMinor = unitCostMinor,
                        currencyCode = product.currencyCode,
                        referenceType = if (supplierId != null) "PURCHASE" else "MANUAL",
                        referenceId = poId,
                        reason = note.ifBlank { "Stock In" },
                        clientRequestId = "po_mv_$clientRequestId",
                        createdAtEpochMs = now
                    )
                )
                NexoraResult.Success(Unit)
            }
        } catch (e: FinancialOverflowException) {
            NexoraResult.Failure(NexoraError.Overflow(e.message ?: "Overflow"))
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Stock-in failed"))
        }
    }

    suspend fun recordStockAdjustment(
        productId: String,
        qtyDeltaMilli: Long,
        movementType: String,
        reason: String,
        clientRequestId: String = UUID.randomUUID().toString()
    ): NexoraResult<Unit> {
        if (qtyDeltaMilli == 0L) {
            return NexoraResult.Failure(NexoraError.Validation("qty", "Delta cannot be zero"))
        }
        return try {
            db.withTransaction {
                val product = db.productDao().getById(productId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Product"))
                val nextStock = MoneyEngine.addExact(product.stockQtyMilli, qtyDeltaMilli)
                if (nextStock < 0L) {
                    return@withTransaction NexoraResult.Failure(
                        NexoraError.InsufficientStock(product.name, product.stockQtyMilli, -qtyDeltaMilli)
                    )
                }
                val now = System.currentTimeMillis()
                db.productDao().adjustStock(productId, qtyDeltaMilli, now)
                db.stockMovementDao().insert(
                    StockMovementEntity(
                        id = UUID.randomUUID().toString(),
                        productId = productId,
                        movementType = movementType,
                        qtyDeltaMilli = qtyDeltaMilli,
                        unitCostSnapshotMinor = product.purchasePriceMinor,
                        currencyCode = product.currencyCode,
                        referenceType = "ADJUSTMENT",
                        referenceId = null,
                        reason = reason.trim().ifBlank { movementType },
                        clientRequestId = clientRequestId,
                        createdAtEpochMs = now
                    )
                )
                NexoraResult.Success(Unit)
            }
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Adjustment failed"))
        }
    }

    suspend fun commitInventoryAudit(
        title: String,
        note: String,
        entries: List<AuditDraftEntry>
    ): NexoraResult<AuditSessionEntity> {
        if (entries.isEmpty()) return NexoraResult.Failure(NexoraError.Validation("audit", "No items"))
        return try {
            db.withTransaction {
                val now = System.currentTimeMillis()
                val sessionId = UUID.randomUUID().toString()
                var totalVariance = 0L
                val auditItems = mutableListOf<AuditItemEntity>()
                for (entry in entries) {
                    if (entry.countedQtyMilli < 0L) {
                        return@withTransaction NexoraResult.Failure(
                            NexoraError.Validation("countedQty", "Cannot be negative")
                        )
                    }
                    val product = db.productDao().getById(entry.productId) ?: continue
                    val variance = MoneyEngine.subtractExact(entry.countedQtyMilli, product.stockQtyMilli)
                    totalVariance = MoneyEngine.addExact(totalVariance, variance)
                    auditItems.add(
                        AuditItemEntity(
                            id = UUID.randomUUID().toString(),
                            sessionId = sessionId,
                            productId = product.id,
                            systemQtyMilli = product.stockQtyMilli,
                            countedQtyMilli = entry.countedQtyMilli,
                            varianceQtyMilli = variance,
                            reason = entry.reason.trim()
                        )
                    )
                    if (variance != 0L) {
                        db.productDao().adjustStock(product.id, variance, now)
                        db.stockMovementDao().insert(
                            StockMovementEntity(
                                id = UUID.randomUUID().toString(),
                                productId = product.id,
                                movementType = StockMovementType.AUDIT_ADJUSTMENT,
                                qtyDeltaMilli = variance,
                                unitCostSnapshotMinor = product.purchasePriceMinor,
                                currencyCode = product.currencyCode,
                                referenceType = "AUDIT",
                                referenceId = sessionId,
                                reason = entry.reason.ifBlank { title.ifBlank { "Inventory Audit" } },
                                clientRequestId = "audit_${sessionId}_${product.id}",
                                createdAtEpochMs = now
                            )
                        )
                    }
                }
                val session = AuditSessionEntity(
                    id = sessionId,
                    title = title.trim().ifBlank { "Inventory Audit" },
                    note = note.trim(),
                    totalItemsChecked = auditItems.size,
                    totalVarianceMilli = totalVariance,
                    auditedAtEpochMs = now
                )
                db.auditDao().insertSession(session)
                db.auditDao().insertItems(auditItems)
                NexoraResult.Success(session)
            }
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Audit failed"))
        }
    }
}
