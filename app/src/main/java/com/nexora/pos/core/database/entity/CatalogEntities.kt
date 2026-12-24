package com.nexora.pos.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.QTY_SCALE_MILLI

@Entity(
    tableName = "categories",
    indices = [
        Index(value = ["name"], unique = true),
        Index(value = ["isArchived"])
    ]
)
data class CategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val description: String = "",
    val imagePath: String? = null,
    val sortOrder: Int = 0,
    val isArchived: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "suppliers",
    indices = [
        Index(value = ["name"]),
        Index(value = ["isArchived"])
    ]
)
data class SupplierEntity(
    @PrimaryKey val id: String,
    val name: String,
    val phone: String = "",
    val address: String = "",
    val note: String = "",
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val payableMinor: Long = 0L,
    val isArchived: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "products",
    foreignKeys = [
        ForeignKey(
            entity = CategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = SupplierEntity::class,
            parentColumns = ["id"],
            childColumns = ["supplierId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["productCode"], unique = true),
        Index(value = ["barcode"]),
        Index(value = ["categoryId"]),
        Index(value = ["supplierId"]),
        Index(value = ["isArchived", "isDeleted"]),
        Index(value = ["name"])
    ]
)
data class ProductEntity(
    @PrimaryKey val id: String,
    val productCode: String,
    val barcode: String? = null,
    val name: String,
    val categoryId: String,
    val supplierId: String? = null,
    val baseUnitName: String,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val lastPurchaseCostMinor: Long = 0L,
    val avgCostMinor: Long = 0L,
    val retailPriceMinor: Long = 0L,
    val wholesalePriceMinor: Long = 0L,
    val stockQtyMilli: Long = 0L,
    val lowStockThresholdMilli: Long = 5_000L,
    val imagePath: String? = null,
    val note: String = "",
    val isArchived: Boolean = false,
    val isDeleted: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "product_units",
    foreignKeys = [
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["productId", "unitName"], unique = true)
    ]
)
data class ProductUnitEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val unitName: String,
    val conversionFactorMilli: Long = QTY_SCALE_MILLI,
    val retailPriceMinor: Long,
    val wholesalePriceMinor: Long
)

@Entity(
    tableName = "purchase_orders",
    foreignKeys = [
        ForeignKey(
            entity = SupplierEntity::class,
            parentColumns = ["id"],
            childColumns = ["supplierId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["poNumber"], unique = true),
        Index(value = ["clientRequestId"], unique = true),
        Index(value = ["supplierId", "purchasedAtEpochMs"])
    ]
)
data class PurchaseOrderEntity(
    @PrimaryKey val id: String,
    val poNumber: String,
    val clientRequestId: String,
    val supplierId: String,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val totalMinor: Long,
    val paidMinor: Long,
    val dueMinor: Long,
    val status: String, // UNPAID, PARTIAL, PAID
    val note: String = "",
    val purchasedAtEpochMs: Long
)

@Entity(
    tableName = "purchase_order_items",
    foreignKeys = [
        ForeignKey(
            entity = PurchaseOrderEntity::class,
            parentColumns = ["id"],
            childColumns = ["purchaseOrderId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["purchaseOrderId"]),
        Index(value = ["productId"])
    ]
)
data class PurchaseOrderItemEntity(
    @PrimaryKey val id: String,
    val purchaseOrderId: String,
    val productId: String,
    val unitName: String,
    val factorMilli: Long = QTY_SCALE_MILLI,
    val qtyMilli: Long,
    val baseQtyMilli: Long,
    val unitCostMinor: Long,
    val lineTotalMinor: Long
)

@Entity(
    tableName = "stock_movements",
    foreignKeys = [
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["productId", "createdAtEpochMs"]),
        Index(value = ["clientRequestId"], unique = true),
        Index(value = ["referenceId"])
    ]
)
data class StockMovementEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val movementType: String,
    val qtyDeltaMilli: Long,
    val unitCostSnapshotMinor: Long,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val referenceType: String = "",
    val referenceId: String? = null,
    val reason: String = "",
    val clientRequestId: String,
    val createdAtEpochMs: Long
)

@Entity(
    tableName = "audit_sessions",
    indices = [Index(value = ["auditedAtEpochMs"])]
)
data class AuditSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val note: String = "",
    val checkedCount: Int,
    val totalVarianceMilli: Long,
    val auditedAtEpochMs: Long
)

@Entity(
    tableName = "audit_items",
    foreignKeys = [
        ForeignKey(
            entity = AuditSessionEntity::class,
            parentColumns = ["id"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["sessionId"]),
        Index(value = ["productId"])
    ]
)
data class AuditItemEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val productId: String,
    val systemQtyMilli: Long,
    val countedQtyMilli: Long,
    val varianceQtyMilli: Long,
    val reason: String = ""
)
