package com.nexora.pos.core.data.inventory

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
import com.nexora.pos.core.database.entity.AuditItemEntity
import com.nexora.pos.core.database.entity.AuditSessionEntity
import com.nexora.pos.core.database.entity.CategoryEntity
import com.nexora.pos.core.database.entity.PaymentEntity
import com.nexora.pos.core.database.entity.ProductEntity
import com.nexora.pos.core.database.entity.ProductUnitEntity
import com.nexora.pos.core.database.entity.PurchaseOrderEntity
import com.nexora.pos.core.database.entity.PurchaseOrderItemEntity
import com.nexora.pos.core.database.entity.StockMovementEntity
import com.nexora.pos.core.database.entity.SupplierEntity
import com.nexora.pos.core.database.entity.SupplierPaymentAllocationEntity
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.engine.OpenInvoice
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.Direction
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.NexoraCurrencyException
import com.nexora.pos.core.domain.model.NexoraOverflowException
import com.nexora.pos.core.domain.model.PaymentPurpose
import com.nexora.pos.core.domain.model.PurchaseStatus
import com.nexora.pos.core.domain.model.QTY_SCALE_MILLI
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.StockMovementType
import com.nexora.pos.core.domain.repository.PurchaseLineRequest
import kotlinx.coroutines.flow.Flow

data class AuditCountInput(
    val productId: String,
    val countedQty: QtyMilli,
    val reason: String
)

/**
 * Clean-rebuild Phase 3 repository handling Catalog, Suppliers, Units, Multi-item Purchase Orders,
 * Supplier Returns, Stock Ledger movements, and Physical Inventory Audits on NexoraDatabase v1.
 *
 * Guarantees:
 * - Zero Float/Double calculations.
 * - All cross-table mutations execute inside Room withTransaction (BEGIN IMMEDIATE serialization).
 * - Strict idempotency via trimmed unique clientRequestId across POs, stock movements, returns, and audits.
 * - Supplier payments strictly set affectsOperatingExpense = false (never double-counted as OpEx).
 * - Supplier returns FIFO-allocate payable reductions across open POs and record cash-back as
 *   AccountTxnType.SUPPLIER_RETURN_REFUND (never Other Income or OpEx).
 * - Active-only barcode uniqueness enforced both pre-flight and by SQLite partial unique index.
 */
class CatalogAndInventoryRepository(
    private val db: NexoraDatabase,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val logger: NexoraLogger
) {
    val activeCategories: Flow<List<CategoryEntity>> = db.categoryDao().observeActive()
    val allCategories: Flow<List<CategoryEntity>> = db.categoryDao().observeAll()
    val activeSuppliers: Flow<List<SupplierEntity>> = db.supplierDao().observeActive()
    val allSuppliers: Flow<List<SupplierEntity>> = db.supplierDao().observeAll()
    val activeProducts: Flow<List<ProductEntity>> = db.productDao().observeActive()
    val allProductsIncludingDeleted: Flow<List<ProductEntity>> = db.productDao().observeAllIncludingDeleted()
    val lowStockProducts: Flow<List<ProductEntity>> = db.productDao().observeLowStock()
    val auditSessions: Flow<List<AuditSessionEntity>> = db.auditDao().observeSessions()

    fun observeUnitsForProduct(productId: String): Flow<List<ProductUnitEntity>> =
        db.productUnitDao().observeForProduct(productId)

    fun observeMovementsForProduct(productId: String): Flow<List<StockMovementEntity>> =
        db.stockMovementDao().observeForProduct(productId)

    // ─── Categories (D6: race-safe in-transaction case-insensitive check) ────

    suspend fun saveCategory(
        existingId: String?,
        name: String,
        description: String = "",
        imagePath: String? = null,
        sortOrder: Int = 0
    ): NexoraResult<String> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("category.name", "required"))
        }
        return try {
            val id = db.withTransaction {
                val dup = db.categoryDao().getByName(cleanName)
                if (dup != null && dup.id != existingId) {
                    throw DuplicateSignal(IdentifierKind.NAME, cleanName)
                }
                val now = clock.nowEpochMs()
                if (existingId == null) {
                    val newId = idGenerator.nextId()
                    db.categoryDao().insert(
                        CategoryEntity(
                            id = newId,
                            name = cleanName,
                            description = description.trim(),
                            imagePath = imagePath,
                            sortOrder = sortOrder,
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now
                        )
                    )
                    newId
                } else {
                    val cur = db.categoryDao().getById(existingId)
                        ?: throw MissingEntitySignal("category")
                    db.categoryDao().update(
                        cur.copy(
                            name = cleanName,
                            description = description.trim(),
                            imagePath = imagePath,
                            sortOrder = sortOrder,
                            updatedAtEpochMs = now
                        )
                    )
                    existingId
                }
            }
            NexoraResult.Success(id)
        } catch (d: DuplicateSignal) {
            NexoraResult.Failure(NexoraError.DuplicateIdentifier(d.kind, d.value))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (_: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DuplicateIdentifier(IdentifierKind.NAME, cleanName))
        }
    }

    suspend fun setCategoryArchived(categoryId: String, archived: Boolean): NexoraResult<Unit> {
        val cur = db.categoryDao().getById(categoryId)
            ?: return NexoraResult.Failure(NexoraError.NotFound("category"))
        db.categoryDao().update(cur.copy(isArchived = archived, updatedAtEpochMs = clock.nowEpochMs()))
        return NexoraResult.Success(Unit)
    }

    suspend fun deleteCategory(categoryId: String): NexoraResult<Unit> = try {
        db.categoryDao().deleteById(categoryId)
        NexoraResult.Success(Unit)
    } catch (_: SQLiteConstraintException) {
        NexoraResult.Failure(NexoraError.ReferentialIntegrityViolation("category"))
    }

    // ─── Suppliers ───────────────────────────────────────────────────────────

    suspend fun saveSupplier(
        existingId: String?,
        name: String,
        phone: String = "",
        address: String = "",
        note: String = ""
    ): NexoraResult<String> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("supplier.name", "required"))
        }
        return try {
            val id = db.withTransaction {
                val now = clock.nowEpochMs()
                if (existingId == null) {
                    val newId = idGenerator.nextId()
                    db.supplierDao().insert(
                        SupplierEntity(
                            id = newId,
                            name = cleanName,
                            phone = phone.trim(),
                            address = address.trim(),
                            note = note.trim(),
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now
                        )
                    )
                    newId
                } else {
                    val cur = db.supplierDao().getById(existingId)
                        ?: throw MissingEntitySignal("supplier")
                    db.supplierDao().update(
                        cur.copy(
                            name = cleanName,
                            phone = phone.trim(),
                            address = address.trim(),
                            note = note.trim(),
                            updatedAtEpochMs = now
                        )
                    )
                    existingId
                }
            }
            NexoraResult.Success(id)
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    suspend fun setSupplierArchived(supplierId: String, archived: Boolean): NexoraResult<Unit> {
        val cur = db.supplierDao().getById(supplierId)
            ?: return NexoraResult.Failure(NexoraError.NotFound("supplier"))
        db.supplierDao().update(cur.copy(isArchived = archived, updatedAtEpochMs = clock.nowEpochMs()))
        return NexoraResult.Success(Unit)
    }

    // ─── Products & Alternate Units (D3: safe ABORT/update inside tx) ───────

    suspend fun saveProduct(
        existingId: String?,
        productCode: String,
        barcode: String?,
        name: String,
        categoryId: String,
        supplierId: String?,
        baseUnitName: String,
        lastPurchaseCost: MoneyMinor,
        retailPrice: MoneyMinor,
        wholesalePrice: MoneyMinor,
        lowStockThreshold: QtyMilli,
        openingStock: QtyMilli = QtyMilli.ZERO,
        imagePath: String? = null,
        note: String = ""
    ): NexoraResult<String> {
        val cleanCode = productCode.trim()
        val cleanBarcode = barcode?.trim()?.ifEmpty { null }
        val cleanName = name.trim()
        val cleanUnit = baseUnitName.trim().ifEmpty { "pcs" }
        if (cleanCode.isEmpty()) return NexoraResult.Failure(NexoraError.ValidationError("product.code", "required"))
        if (cleanName.isEmpty()) return NexoraResult.Failure(NexoraError.ValidationError("product.name", "required"))
        if (lastPurchaseCost.value < 0L || retailPrice.value < 0L || wholesalePrice.value < 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("product.price", "non_negative"))
        }
        if (openingStock.value < 0L || lowStockThreshold.value < 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("product.qty", "non_negative"))
        }

        return try {
            val id = db.withTransaction {
                val now = clock.nowEpochMs()
                val existingCode = db.productDao().getByCode(cleanCode)
                if (existingCode != null && existingCode.id != existingId) {
                    throw DuplicateSignal(IdentifierKind.SKU, cleanCode)
                }
                if (cleanBarcode != null) {
                    val existingBarcode = db.productDao().getActiveByBarcode(cleanBarcode)
                    if (existingBarcode != null && existingBarcode.id != existingId) {
                        throw DuplicateSignal(IdentifierKind.BARCODE, cleanBarcode)
                    }
                }
                if (db.categoryDao().getById(categoryId) == null) {
                    throw MissingEntitySignal("category")
                }
                if (supplierId != null && db.supplierDao().getById(supplierId) == null) {
                    throw MissingEntitySignal("supplier")
                }

                if (existingId == null) {
                    val newId = idGenerator.nextId()
                    db.productDao().insert(
                        ProductEntity(
                            id = newId,
                            productCode = cleanCode,
                            barcode = cleanBarcode,
                            name = cleanName,
                            categoryId = categoryId,
                            supplierId = supplierId,
                            baseUnitName = cleanUnit,
                            lastPurchaseCostMinor = lastPurchaseCost.value,
                            avgCostMinor = lastPurchaseCost.value,
                            retailPriceMinor = retailPrice.value,
                            wholesalePriceMinor = wholesalePrice.value,
                            stockQtyMilli = openingStock.value,
                            lowStockThresholdMilli = lowStockThreshold.value,
                            imagePath = imagePath,
                            note = note.trim(),
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now
                        )
                    )
                    if (openingStock.value > 0L) {
                        db.stockMovementDao().insert(
                            StockMovementEntity(
                                id = idGenerator.nextId(),
                                productId = newId,
                                movementType = StockMovementType.OPENING_STOCK.name,
                                qtyDeltaMilli = openingStock.value,
                                unitCostSnapshotMinor = lastPurchaseCost.value,
                                referenceType = "OPENING",
                                referenceId = newId,
                                reason = "Opening stock",
                                clientRequestId = "opening-$newId",
                                createdAtEpochMs = now
                            )
                        )
                    }
                    newId
                } else {
                    val cur = db.productDao().getById(existingId)
                        ?: throw MissingEntitySignal("product")
                    db.productDao().update(
                        cur.copy(
                            productCode = cleanCode,
                            barcode = cleanBarcode,
                            name = cleanName,
                            categoryId = categoryId,
                            supplierId = supplierId,
                            baseUnitName = cleanUnit,
                            lastPurchaseCostMinor = lastPurchaseCost.value,
                            retailPriceMinor = retailPrice.value,
                            wholesalePriceMinor = wholesalePrice.value,
                            lowStockThresholdMilli = lowStockThreshold.value,
                            imagePath = imagePath,
                            note = note.trim(),
                            updatedAtEpochMs = now
                        )
                    )
                    existingId
                }
            }
            NexoraResult.Success(id)
        } catch (d: DuplicateSignal) {
            NexoraResult.Failure(NexoraError.DuplicateIdentifier(d.kind, d.value))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    suspend fun saveProductUnit(
        existingId: String?,
        productId: String,
        unitName: String,
        conversionFactorMilli: Long,
        retailPrice: MoneyMinor,
        wholesalePrice: MoneyMinor
    ): NexoraResult<String> {
        val cleanName = unitName.trim()
        if (cleanName.isEmpty()) return NexoraResult.Failure(NexoraError.ValidationError("unit.name", "required"))
        if (conversionFactorMilli <= 0L) return NexoraResult.Failure(NexoraError.ValidationError("unit.factor", "positive"))
        if (retailPrice.value < 0L || wholesalePrice.value < 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("unit.price", "non_negative"))
        }
        return try {
            val id = db.withTransaction {
                val product = db.productDao().getById(productId)
                    ?: throw MissingEntitySignal("product")
                if (product.isDeleted) {
                    throw ValidationSignal("unit.product", "deleted")
                }
                val dup = db.productUnitDao().getByProductAndName(productId, cleanName)
                if (dup != null && dup.id != existingId) {
                    throw DuplicateSignal(IdentifierKind.NAME, cleanName)
                }
                if (existingId == null) {
                    val newId = idGenerator.nextId()
                    db.productUnitDao().insert(
                        ProductUnitEntity(
                            id = newId,
                            productId = productId,
                            unitName = cleanName,
                            conversionFactorMilli = conversionFactorMilli,
                            retailPriceMinor = retailPrice.value,
                            wholesalePriceMinor = wholesalePrice.value
                        )
                    )
                    newId
                } else {
                    val cur = db.productUnitDao().getById(existingId)
                        ?: throw MissingEntitySignal("product_unit")
                    if (cur.productId != productId) {
                        throw ValidationSignal("unit.productId", "mismatch")
                    }
                    db.productUnitDao().update(
                        cur.copy(
                            unitName = cleanName,
                            conversionFactorMilli = conversionFactorMilli,
                            retailPriceMinor = retailPrice.value,
                            wholesalePriceMinor = wholesalePrice.value
                        )
                    )
                    existingId
                }
            }
            NexoraResult.Success(id)
        } catch (d: DuplicateSignal) {
            NexoraResult.Failure(NexoraError.DuplicateIdentifier(d.kind, d.value))
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    suspend fun setProductArchived(productId: String, archived: Boolean): NexoraResult<Unit> {
        val cur = db.productDao().getById(productId)
            ?: return NexoraResult.Failure(NexoraError.NotFound("product"))
        db.productDao().update(cur.copy(isArchived = archived, updatedAtEpochMs = clock.nowEpochMs()))
        return NexoraResult.Success(Unit)
    }

    suspend fun softDeleteProduct(productId: String): NexoraResult<Unit> {
        val cur = db.productDao().getById(productId)
            ?: return NexoraResult.Failure(NexoraError.NotFound("product"))
        db.productDao().update(cur.copy(isDeleted = true, updatedAtEpochMs = clock.nowEpochMs()))
        return NexoraResult.Success(Unit)
    }

    /** Restores a soft-deleted product, explicitly surfacing active barcode collisions. */
    suspend fun restoreProduct(productId: String): NexoraResult<Unit> {
        val cur = db.productDao().getById(productId)
            ?: return NexoraResult.Failure(NexoraError.NotFound("product"))
        val barcode = cur.barcode
        if (barcode != null) {
            val conflict = db.productDao().getActiveByBarcode(barcode)
            if (conflict != null && conflict.id != cur.id) {
                return NexoraResult.Failure(NexoraError.DuplicateIdentifier(IdentifierKind.BARCODE, barcode))
            }
        }
        return try {
            db.productDao().update(cur.copy(isDeleted = false, updatedAtEpochMs = clock.nowEpochMs()))
            NexoraResult.Success(Unit)
        } catch (_: SQLiteConstraintException) {
            NexoraResult.Failure(
                NexoraError.DuplicateIdentifier(IdentifierKind.BARCODE, barcode ?: cur.productCode)
            )
        }
    }

    // ─── Multi-Item Purchase Order (D5: trimmed key, deleted/currency/balance guards) ─

    suspend fun receivePurchaseOrder(
        clientRequestId: String,
        supplierId: String,
        lines: List<PurchaseLineRequest>,
        paidNow: MoneyMinor,
        paymentAccountId: String?,
        costingPolicy: CostingPolicy,
        note: String = "",
        allowNegativeAccountBalance: Boolean = false
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("po.clientRequestId", "required"))
        }
        if (lines.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("po.lines", "empty"))
        }
        if (paidNow.value < 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("po.paidNow", "non_negative"))
        }
        if (paidNow.value > 0L && paymentAccountId.isNullOrBlank()) {
            return NexoraResult.Failure(NexoraError.ValidationError("po.paymentAccountId", "required"))
        }

        return try {
            val poId = db.withTransaction {
                val existing = db.purchaseOrderDao().getByRequestId(cleanReqId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                if (DatabaseSupport.isInClosedPeriod(db, now)) {
                    throw ValidationSignal("po.date", "closed_period")
                }
                val supplier = db.supplierDao().getById(supplierId)
                    ?: throw MissingEntitySignal("supplier")
                if (supplier.currencyCode != DEFAULT_CURRENCY_CODE) {
                    throw CurrencyMismatchSignal(DEFAULT_CURRENCY_CODE, supplier.currencyCode)
                }

                val paymentAccount = if (paidNow.value > 0L) {
                    val acct = db.financialAccountDao().getById(paymentAccountId!!)
                        ?: throw MissingEntitySignal("financial_account")
                    if (acct.currencyCode != DEFAULT_CURRENCY_CODE) {
                        throw CurrencyMismatchSignal(DEFAULT_CURRENCY_CODE, acct.currencyCode)
                    }
                    if (!allowNegativeAccountBalance && paidNow.value > acct.currentBalanceMinor) {
                        throw ValidationSignal("po.paidNow", "insufficient_account_balance")
                    }
                    acct
                } else null

                val poNumber = DatabaseSupport.nextDocumentNumber(db, DatabaseSupport.SEQ_PO, "PO")
                val newPoId = idGenerator.nextId()

                var totalMinor = MoneyMinor.ZERO
                val itemEntities = ArrayList<PurchaseOrderItemEntity>(lines.size)

                for ((idx, line) in lines.withIndex()) {
                    if (line.factorMilli <= 0L) throw ValidationSignal("po.factor", "positive")
                    if (line.qty.value <= 0L) throw ValidationSignal("po.qty", "positive")
                    if (line.unitCost.value < 0L) throw ValidationSignal("po.unitCost", "non_negative")

                    val product = db.productDao().getById(line.productId)
                        ?: throw MissingEntitySignal("product")
                    if (product.isDeleted) {
                        throw ValidationSignal("po.product", "deleted")
                    }
                    FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, product.currencyCode)

                    val baseQtyMilli = QtyMilli(
                        FinancialEngine.mulDivHalfUp(line.qty.value, line.factorMilli, QTY_SCALE_MILLI)
                    )
                    if (baseQtyMilli.value <= 0L) throw ValidationSignal("po.baseQty", "positive")

                    val lineTotal = FinancialEngine.lineAmount(line.unitCost, line.qty)
                    totalMinor += lineTotal

                    val baseUnitCost = MoneyMinor(
                        FinancialEngine.mulDivHalfUp(lineTotal.value, QTY_SCALE_MILLI, baseQtyMilli.value)
                    )

                    val newAvgCost = FinancialEngine.computeWeightedAverageCost(
                        existingQty = QtyMilli(product.stockQtyMilli),
                        existingAvgCost = MoneyMinor(product.avgCostMinor),
                        receivedQty = baseQtyMilli,
                        receivedUnitCost = baseUnitCost
                    )

                    val newStockMilli = Math.addExact(product.stockQtyMilli, baseQtyMilli.value)
                    db.productDao().update(
                        product.copy(
                            stockQtyMilli = newStockMilli,
                            avgCostMinor = newAvgCost.value,
                            lastPurchaseCostMinor = baseUnitCost.value,
                            updatedAtEpochMs = now
                        )
                    )

                    itemEntities.add(
                        PurchaseOrderItemEntity(
                            id = idGenerator.nextId(),
                            purchaseOrderId = newPoId,
                            productId = product.id,
                            unitName = line.unitName.trim().ifEmpty { product.baseUnitName },
                            factorMilli = line.factorMilli,
                            qtyMilli = line.qty.value,
                            baseQtyMilli = baseQtyMilli.value,
                            unitCostMinor = line.unitCost.value,
                            lineTotalMinor = lineTotal.value
                        )
                    )

                    val snapshotCost = when (costingPolicy) {
                        CostingPolicy.WAC -> newAvgCost.value
                        CostingPolicy.LAST_PURCHASE_COST -> baseUnitCost.value
                    }
                    db.stockMovementDao().insert(
                        StockMovementEntity(
                            id = idGenerator.nextId(),
                            productId = product.id,
                            movementType = StockMovementType.PURCHASE_IN.name,
                            qtyDeltaMilli = baseQtyMilli.value,
                            unitCostSnapshotMinor = snapshotCost,
                            referenceType = "PO",
                            referenceId = newPoId,
                            reason = "PO $poNumber",
                            clientRequestId = "$cleanReqId-line-$idx",
                            createdAtEpochMs = now
                        )
                    )
                }

                if (paidNow > totalMinor) {
                    throw ValidationSignal("po.paidNow", "exceeds_total")
                }

                val dueMinor = totalMinor - paidNow
                val status = when {
                    dueMinor.value == 0L -> PurchaseStatus.PAID
                    paidNow.value > 0L -> PurchaseStatus.PARTIAL
                    else -> PurchaseStatus.UNPAID
                }

                db.purchaseOrderDao().insertHeader(
                    PurchaseOrderEntity(
                        id = newPoId,
                        poNumber = poNumber,
                        clientRequestId = cleanReqId,
                        supplierId = supplier.id,
                        totalMinor = totalMinor.value,
                        paidMinor = paidNow.value,
                        dueMinor = dueMinor.value,
                        status = status.name,
                        note = note.trim(),
                        purchasedAtEpochMs = now
                    )
                )
                db.purchaseOrderDao().insertItems(itemEntities)

                if (dueMinor.value > 0L) {
                    db.supplierDao().adjustPayable(supplier.id, dueMinor.value, now)
                }

                if (paidNow.value > 0L && paymentAccount != null) {
                    val payId = idGenerator.nextId()
                    db.paymentDao().insert(
                        PaymentEntity(
                            id = payId,
                            clientRequestId = "$cleanReqId-pay",
                            purpose = PaymentPurpose.SUPPLIER.name,
                            accountId = paymentAccount.id,
                            direction = Direction.OUT.name,
                            amountMinor = paidNow.value,
                            supplierId = supplier.id,
                            note = "PO $poNumber upfront payment",
                            paidAtEpochMs = now
                        )
                    )
                    db.paymentDao().insertSupplierAllocations(
                        listOf(
                            SupplierPaymentAllocationEntity(
                                id = idGenerator.nextId(),
                                paymentId = payId,
                                purchaseOrderId = newPoId,
                                allocatedMinor = paidNow.value
                            )
                        )
                    )
                    // STRICT ANTI-DOUBLE-COUNTING: affectsOperatingExpense = false
                    db.accountTxnDao().insert(
                        AccountTxnEntity(
                            id = idGenerator.nextId(),
                            clientRequestId = "$cleanReqId-txn",
                            accountId = paymentAccount.id,
                            txnType = AccountTxnType.SUPPLIER_PAYMENT.name,
                            direction = Direction.OUT.name,
                            amountMinor = paidNow.value,
                            affectsOperatingExpense = false,
                            referenceType = "PO",
                            referenceId = newPoId,
                            description = "PO $poNumber supplier payment",
                            occurredAtEpochMs = now
                        )
                    )
                    db.financialAccountDao().adjustBalance(paymentAccount.id, -paidNow.value, now)
                }

                logger.log(LogLevel.INFO, "INV", "Received PO $poNumber (${lines.size} items)")
                newPoId
            }
            NexoraResult.Success(poId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (c: CurrencyMismatchSignal) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(c.expected, c.actual))
        } catch (_: NexoraCurrencyException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(DEFAULT_CURRENCY_CODE, "UNKNOWN"))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("receivePurchaseOrder"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("receivePurchaseOrder"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    // ─── Manual Stock Movement & Damaged Write-Off (D4: sign & period guards) ─

    suspend fun recordStockMovement(
        clientRequestId: String,
        productId: String,
        movementType: StockMovementType,
        qtyDelta: QtyMilli,
        reason: String,
        allowNegativeStock: Boolean = false
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("stock.clientRequestId", "required"))
        }
        if (qtyDelta.value == 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("stock.delta", "non_zero"))
        }
        if (!isSignValidForMovement(movementType, qtyDelta.value)) {
            return NexoraResult.Failure(NexoraError.ValidationError("stock.delta", "invalid_sign_for_${movementType.name}"))
        }

        return try {
            val movId = db.withTransaction {
                val existing = db.stockMovementDao().getByRequestId(cleanReqId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                if (DatabaseSupport.isInClosedPeriod(db, now)) {
                    throw ValidationSignal("stock.date", "closed_period")
                }
                val product = db.productDao().getById(productId)
                    ?: throw MissingEntitySignal("product")
                if (product.isDeleted) {
                    throw ValidationSignal("stock.product", "deleted")
                }
                val nextStock = Math.addExact(product.stockQtyMilli, qtyDelta.value)
                if (!allowNegativeStock && nextStock < 0L) {
                    throw InsufficientStockSignal(product.name, product.stockQtyMilli, kotlin.math.abs(qtyDelta.value))
                }
                db.productDao().update(product.copy(stockQtyMilli = nextStock, updatedAtEpochMs = now))
                val newId = idGenerator.nextId()
                db.stockMovementDao().insert(
                    StockMovementEntity(
                        id = newId,
                        productId = product.id,
                        movementType = movementType.name,
                        qtyDeltaMilli = qtyDelta.value,
                        unitCostSnapshotMinor = product.avgCostMinor,
                        referenceType = "MANUAL",
                        referenceId = newId,
                        reason = reason.trim(),
                        clientRequestId = cleanReqId,
                        createdAtEpochMs = now
                    )
                )
                newId
            }
            NexoraResult.Success(movId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (s: InsufficientStockSignal) {
            NexoraResult.Failure(NexoraError.InsufficientStock(s.name, s.available, s.requested))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("recordStockMovement"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    private fun isSignValidForMovement(type: StockMovementType, deltaMilli: Long): Boolean = when (type) {
        StockMovementType.MANUAL_IN,
        StockMovementType.PURCHASE_IN,
        StockMovementType.OPENING_STOCK,
        StockMovementType.REFUND_RESTOCK -> deltaMilli > 0L

        StockMovementType.MANUAL_OUT,
        StockMovementType.SALE_OUT,
        StockMovementType.DAMAGED_WRITE_OFF,
        StockMovementType.SUPPLIER_RETURN -> deltaMilli < 0L

        StockMovementType.ADJUSTMENT,
        StockMovementType.AUDIT_ADJUSTMENT -> deltaMilli != 0L
    }

    // ─── Return Goods to Supplier (D1: FIFO PO allocation & SUPPLIER_RETURN_REFUND) ─

    suspend fun returnGoodsToSupplier(
        clientRequestId: String,
        supplierId: String,
        productId: String,
        baseQty: QtyMilli,
        unitCost: MoneyMinor,
        refundAccountId: String?,
        reason: String
    ): NexoraResult<Unit> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("return.clientRequestId", "required"))
        }
        if (baseQty.value <= 0L) return NexoraResult.Failure(NexoraError.ValidationError("return.qty", "positive"))
        if (unitCost.value < 0L) return NexoraResult.Failure(NexoraError.ValidationError("return.cost", "non_negative"))

        return try {
            db.withTransaction {
                if (db.stockMovementDao().getByRequestId(cleanReqId) != null) return@withTransaction

                val now = clock.nowEpochMs()
                if (DatabaseSupport.isInClosedPeriod(db, now)) {
                    throw ValidationSignal("return.date", "closed_period")
                }
                val supplier = db.supplierDao().getById(supplierId)
                    ?: throw MissingEntitySignal("supplier")
                if (supplier.currencyCode != DEFAULT_CURRENCY_CODE) {
                    throw CurrencyMismatchSignal(DEFAULT_CURRENCY_CODE, supplier.currencyCode)
                }

                val product = db.productDao().getById(productId)
                    ?: throw MissingEntitySignal("product")
                if (product.isDeleted) {
                    throw ValidationSignal("return.product", "deleted")
                }
                FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, product.currencyCode)

                if (product.stockQtyMilli < baseQty.value) {
                    throw InsufficientStockSignal(product.name, product.stockQtyMilli, baseQty.value)
                }
                val valueMinor = FinancialEngine.lineAmount(unitCost, baseQty)

                // FIFO-allocate payable reduction across open purchase orders so payableMinor == Σ(open PO dueMinor)
                val openPos = db.purchaseOrderDao().getOpenForSupplier(supplier.id)
                    .filter { it.currencyCode == DEFAULT_CURRENCY_CODE && it.dueMinor > 0L }
                val totalPayableReduction = if (valueMinor.value > 0L && openPos.isNotEmpty() && supplier.payableMinor > 0L) {
                    val allocations = FinancialEngine.allocateFifo(
                        paymentAmount = valueMinor,
                        openInvoices = openPos.map { OpenInvoice(it.id, it.purchasedAtEpochMs, MoneyMinor(it.dueMinor)) }
                    )
                    val poById = openPos.associateBy { it.id }
                    var reduced = 0L
                    for (alloc in allocations) {
                        val po = poById[alloc.invoiceId] ?: continue
                        val nextDue = Math.subtractExact(po.dueMinor, alloc.allocated.value)
                        val nextStatus = when {
                            nextDue == 0L -> PurchaseStatus.PAID.name
                            po.paidMinor > 0L -> PurchaseStatus.PARTIAL.name
                            else -> PurchaseStatus.UNPAID.name
                        }
                        db.purchaseOrderDao().updateHeader(po.copy(dueMinor = nextDue, status = nextStatus))
                        reduced = Math.addExact(reduced, alloc.allocated.value)
                    }
                    reduced
                } else 0L

                val cashBack = Math.subtractExact(valueMinor.value, totalPayableReduction)
                val refundAccount = if (cashBack > 0L) {
                    if (refundAccountId.isNullOrBlank()) {
                        throw ValidationSignal("return.refundAccountId", "required")
                    }
                    val acct = db.financialAccountDao().getById(refundAccountId)
                        ?: throw MissingEntitySignal("financial_account")
                    if (acct.currencyCode != DEFAULT_CURRENCY_CODE) {
                        throw CurrencyMismatchSignal(DEFAULT_CURRENCY_CODE, acct.currencyCode)
                    }
                    acct
                } else null

                db.productDao().adjustStock(product.id, -baseQty.value, now)
                db.stockMovementDao().insert(
                    StockMovementEntity(
                        id = idGenerator.nextId(),
                        productId = product.id,
                        movementType = StockMovementType.SUPPLIER_RETURN.name,
                        qtyDeltaMilli = -baseQty.value,
                        unitCostSnapshotMinor = unitCost.value,
                        referenceType = "SUPPLIER_RETURN",
                        referenceId = supplier.id,
                        reason = reason.trim(),
                        clientRequestId = cleanReqId,
                        createdAtEpochMs = now
                    )
                )

                if (totalPayableReduction > 0L) {
                    db.supplierDao().adjustPayable(supplier.id, -totalPayableReduction, now)
                }
                if (cashBack > 0L && refundAccount != null) {
                    // Dedicated non-OpEx / non-Other-Income transaction type for balance-sheet inventory return refund
                    db.accountTxnDao().insert(
                        AccountTxnEntity(
                            id = idGenerator.nextId(),
                            clientRequestId = "$cleanReqId-in",
                            accountId = refundAccount.id,
                            txnType = AccountTxnType.SUPPLIER_RETURN_REFUND.name,
                            direction = Direction.IN.name,
                            amountMinor = cashBack,
                            affectsOperatingExpense = false,
                            referenceType = "SUPPLIER_RETURN",
                            referenceId = supplier.id,
                            description = "Supplier return refund: ${product.name}",
                            occurredAtEpochMs = now
                        )
                    )
                    db.financialAccountDao().adjustBalance(refundAccount.id, cashBack, now)
                }
            }
            NexoraResult.Success(Unit)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (s: InsufficientStockSignal) {
            NexoraResult.Failure(NexoraError.InsufficientStock(s.name, s.available, s.requested))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (c: CurrencyMismatchSignal) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(c.expected, c.actual))
        } catch (_: NexoraCurrencyException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(DEFAULT_CURRENCY_CODE, "UNKNOWN"))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("returnGoodsToSupplier"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("returnGoodsToSupplier"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    // ─── Physical Inventory Audit (D2: dedup, idempotency, closed-period guard) ─

    suspend fun commitAuditSession(
        clientRequestId: String,
        title: String,
        note: String,
        counts: List<AuditCountInput>
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("audit.clientRequestId", "required"))
        }
        if (counts.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("audit.counts", "empty"))
        }
        val seenProducts = HashSet<String>(counts.size)
        for (entry in counts) {
            if (!seenProducts.add(entry.productId)) {
                return NexoraResult.Failure(NexoraError.ValidationError("audit.counts", "duplicate_product:${entry.productId}"))
            }
            if (entry.countedQty.value < 0L) {
                return NexoraResult.Failure(NexoraError.ValidationError("audit.countedQty", "non_negative"))
            }
        }

        // Deterministic PK enforces idempotency with zero Room Schema v1 modification
        val sessionId = "audit-req-$cleanReqId"
        return try {
            val resultId = db.withTransaction {
                val existing = db.auditDao().getSessionById(sessionId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                if (DatabaseSupport.isInClosedPeriod(db, now)) {
                    throw ValidationSignal("audit.date", "closed_period")
                }

                var totalVariance = 0L
                val auditItems = ArrayList<AuditItemEntity>(counts.size)

                for (entry in counts) {
                    val product = db.productDao().getById(entry.productId)
                        ?: throw MissingEntitySignal("product")
                    if (product.isDeleted) {
                        throw ValidationSignal("audit.product", "deleted")
                    }
                    val variance = Math.subtractExact(entry.countedQty.value, product.stockQtyMilli)
                    totalVariance = Math.addExact(totalVariance, variance)

                    auditItems.add(
                        AuditItemEntity(
                            id = idGenerator.nextId(),
                            sessionId = sessionId,
                            productId = product.id,
                            systemQtyMilli = product.stockQtyMilli,
                            countedQtyMilli = entry.countedQty.value,
                            varianceQtyMilli = variance,
                            reason = entry.reason.trim()
                        )
                    )

                    if (variance != 0L) {
                        db.productDao().update(
                            product.copy(stockQtyMilli = entry.countedQty.value, updatedAtEpochMs = now)
                        )
                        db.stockMovementDao().insert(
                            StockMovementEntity(
                                id = idGenerator.nextId(),
                                productId = product.id,
                                movementType = StockMovementType.AUDIT_ADJUSTMENT.name,
                                qtyDeltaMilli = variance,
                                unitCostSnapshotMinor = product.avgCostMinor,
                                referenceType = "AUDIT",
                                referenceId = sessionId,
                                reason = entry.reason.trim().ifEmpty { title.trim() },
                                clientRequestId = "audit-$sessionId-${product.id}",
                                createdAtEpochMs = now
                            )
                        )
                    }
                }

                db.auditDao().insertSession(
                    AuditSessionEntity(
                        id = sessionId,
                        title = title.trim().ifEmpty { "Inventory Audit" },
                        note = note.trim(),
                        checkedCount = counts.size,
                        totalVarianceMilli = totalVariance,
                        auditedAtEpochMs = now
                    )
                )
                db.auditDao().insertItems(auditItems)
                sessionId
            }
            NexoraResult.Success(resultId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("commitAuditSession"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    // ─── Supplier Payment (FIFO allocation, strictly non-OpEx) ──────────────

    suspend fun paySupplier(
        clientRequestId: String,
        supplierId: String,
        accountId: String,
        amount: MoneyMinor,
        note: String = "",
        allowNegativeAccountBalance: Boolean = false
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("supplierPayment.clientRequestId", "required"))
        }
        if (amount.value <= 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("supplierPayment.amount", "positive"))
        }
        return try {
            val payId = db.withTransaction {
                val existing = db.paymentDao().getByRequestId(cleanReqId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                if (DatabaseSupport.isInClosedPeriod(db, now)) {
                    throw ValidationSignal("supplierPayment.date", "closed_period")
                }

                val supplier = db.supplierDao().getById(supplierId)
                    ?: throw MissingEntitySignal("supplier")
                if (supplier.currencyCode != DEFAULT_CURRENCY_CODE) {
                    throw CurrencyMismatchSignal(DEFAULT_CURRENCY_CODE, supplier.currencyCode)
                }

                val account = db.financialAccountDao().getById(accountId)
                    ?: throw MissingEntitySignal("financial_account")
                if (!account.isActive) {
                    throw ValidationSignal("supplierPayment.accountId", "inactive")
                }
                if (account.currencyCode != DEFAULT_CURRENCY_CODE) {
                    throw CurrencyMismatchSignal(DEFAULT_CURRENCY_CODE, account.currencyCode)
                }
                if (!allowNegativeAccountBalance && amount.value > account.currentBalanceMinor) {
                    throw ValidationSignal("supplierPayment.amount", "insufficient_account_balance")
                }

                val openPos = db.purchaseOrderDao().getOpenForSupplier(supplier.id)
                    .filter { it.currencyCode == DEFAULT_CURRENCY_CODE && it.dueMinor > 0L }
                    .sortedWith(compareBy<PurchaseOrderEntity> { it.purchasedAtEpochMs }.thenBy { it.id })
                val totalOpenDue = openPos.fold(0L) { acc, po -> Math.addExact(acc, po.dueMinor) }
                if (openPos.isEmpty() || amount.value > totalOpenDue) {
                    throw ValidationSignal("supplierPayment.amount", "exceeds_payable:$totalOpenDue")
                }

                val allocations = FinancialEngine.allocateFifo(
                    paymentAmount = amount,
                    openInvoices = openPos.mapIndexed { idx, po ->
                        OpenInvoice(po.id, idx.toLong(), MoneyMinor(po.dueMinor))
                    }
                )
                val poById = openPos.associateBy { it.id }
                val newPayId = idGenerator.nextId()
                val cleanNote = note.trim()

                db.paymentDao().insert(
                    PaymentEntity(
                        id = newPayId,
                        clientRequestId = cleanReqId,
                        purpose = PaymentPurpose.SUPPLIER.name,
                        accountId = account.id,
                        direction = Direction.OUT.name,
                        amountMinor = amount.value,
                        supplierId = supplier.id,
                        note = if (cleanNote.isNotEmpty()) cleanNote else "Supplier payment: ${supplier.name}",
                        paidAtEpochMs = now
                    )
                )

                val allocEntities = ArrayList<SupplierPaymentAllocationEntity>(allocations.size)
                for (alloc in allocations) {
                    val po = poById[alloc.invoiceId] ?: continue
                    val nextPaid = Math.addExact(po.paidMinor, alloc.allocated.value)
                    val nextDue = Math.subtractExact(po.dueMinor, alloc.allocated.value)
                    val nextStatus = when {
                        nextDue == 0L -> PurchaseStatus.PAID.name
                        nextPaid > 0L -> PurchaseStatus.PARTIAL.name
                        else -> PurchaseStatus.UNPAID.name
                    }
                    db.purchaseOrderDao().updateHeader(
                        po.copy(paidMinor = nextPaid, dueMinor = nextDue, status = nextStatus)
                    )
                    allocEntities.add(
                        SupplierPaymentAllocationEntity(
                            id = idGenerator.nextId(),
                            paymentId = newPayId,
                            purchaseOrderId = po.id,
                            allocatedMinor = alloc.allocated.value
                        )
                    )
                }
                db.paymentDao().insertSupplierAllocations(allocEntities)
                db.supplierDao().adjustPayable(supplier.id, -amount.value, now)

                // STRICT ANTI-DOUBLE-COUNTING: affectsOperatingExpense = false
                db.accountTxnDao().insert(
                    AccountTxnEntity(
                        id = idGenerator.nextId(),
                        clientRequestId = "$cleanReqId-txn",
                        accountId = account.id,
                        txnType = AccountTxnType.SUPPLIER_PAYMENT.name,
                        direction = Direction.OUT.name,
                        amountMinor = amount.value,
                        affectsOperatingExpense = false,
                        referenceType = "PAYMENT",
                        referenceId = newPayId,
                        description = if (cleanNote.isNotEmpty()) "Supplier payment (${supplier.name}): $cleanNote" else "Supplier payment: ${supplier.name}",
                        occurredAtEpochMs = now
                    )
                )
                db.financialAccountDao().adjustBalance(account.id, -amount.value, now)
                logger.log(LogLevel.INFO, "INV", "Recorded supplier payment for ${supplier.id}")
                newPayId
            }
            NexoraResult.Success(payId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (c: CurrencyMismatchSignal) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(c.expected, c.actual))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("paySupplier"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("paySupplier"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    private class DuplicateSignal(val kind: IdentifierKind, val value: String) : RuntimeException()
    private class MissingEntitySignal(val entity: String) : RuntimeException()
    private class ValidationSignal(val field: String, val rule: String) : RuntimeException()
    private class CurrencyMismatchSignal(val expected: String, val actual: String) : RuntimeException()
    private class InsufficientStockSignal(val name: String, val available: Long, val requested: Long) : RuntimeException()
}
