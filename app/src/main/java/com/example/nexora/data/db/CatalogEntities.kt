package com.example.nexora.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.nexora.domain.MoneyEngine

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
    val isArchived: Boolean = false,
    val sortOrder: Int = 0,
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
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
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
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val purchasePriceMinor: Long,
    val retailPriceMinor: Long,
    val wholesalePriceMinor: Long,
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
    val conversionFactorMilli: Long, // 12_000L means 1 dozen = 12 base units
    val retailPriceMinor: Long,
    val wholesalePriceMinor: Long
)

object StockMovementType {
    const val OPENING_STOCK = "OPENING_STOCK"
    const val PURCHASE_IN = "PURCHASE_IN"
    const val SALE_OUT = "SALE_OUT"
    const val REFUND_RESTOCK = "REFUND_RESTOCK"
    const val MANUAL_IN = "MANUAL_IN"
    const val MANUAL_OUT = "MANUAL_OUT"
    const val ADJUSTMENT = "ADJUSTMENT"
    const val AUDIT_ADJUSTMENT = "AUDIT_ADJUSTMENT"
    const val DAMAGED_WRITE_OFF = "DAMAGED_WRITE_OFF"
}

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
        Index(value = ["referenceId"]),
        Index(value = ["clientRequestId"], unique = true)
    ]
)
data class StockMovementEntity(
    @PrimaryKey val id: String,
    val productId: String,
    val movementType: String,
    val qtyDeltaMilli: Long,
    val unitCostSnapshotMinor: Long,
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val referenceType: String = "",
    val referenceId: String? = null,
    val reason: String = "",
    val clientRequestId: String,
    val createdAtEpochMs: Long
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
        Index(value = ["supplierId", "purchasedAtEpochMs"]),
        Index(value = ["clientRequestId"], unique = true)
    ]
)
data class PurchaseOrderEntity(
    @PrimaryKey val id: String,
    val supplierId: String,
    val productId: String,
    val qtyMilli: Long,
    val unitCostMinor: Long,
    val totalMinor: Long,
    val paidMinor: Long,
    val payableMinor: Long,
    val accountId: String? = null,
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val note: String = "",
    val clientRequestId: String,
    val purchasedAtEpochMs: Long
)

@Entity(
    tableName = "audit_sessions",
    indices = [Index(value = ["auditedAtEpochMs"])]
)
data class AuditSessionEntity(
    @PrimaryKey val id: String,
    val title: String,
    val note: String = "",
    val totalItemsChecked: Int,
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
    indices = [Index(value = ["sessionId"]), Index(value = ["productId"])]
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
