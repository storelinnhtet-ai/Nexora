package com.example.nexora.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.nexora.domain.MoneyEngine

@Entity(
    tableName = "customers",
    indices = [
        Index(value = ["name"]),
        Index(value = ["phone"]),
        Index(value = ["isArchived"])
    ]
)
data class CustomerEntity(
    @PrimaryKey val id: String,
    val name: String,
    val phone: String = "",
    val address: String = "",
    val note: String = "",
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val creditLimitMinor: Long = 0L, // 0 = no explicit cap
    val receivableMinor: Long = 0L,
    val isArchived: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

object PriceTier {
    const val RETAIL = "RETAIL"
    const val WHOLESALE = "WHOLESALE"
}

object SaleStatus {
    const val COMPLETED = "COMPLETED"
    const val PARTIALLY_REFUNDED = "PARTIALLY_REFUNDED"
    const val REFUNDED = "REFUNDED"
}

@Entity(
    tableName = "sales",
    foreignKeys = [
        ForeignKey(
            entity = CustomerEntity::class,
            parentColumns = ["id"],
            childColumns = ["customerId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["receiptNo"], unique = true),
        Index(value = ["clientRequestId"], unique = true),
        Index(value = ["soldAtEpochMs", "status"]),
        Index(value = ["customerId"])
    ]
)
data class SaleEntity(
    @PrimaryKey val id: String,
    val receiptNo: String,
    val clientRequestId: String,
    val customerId: String? = null,
    val customerNameSnapshot: String? = null,
    val priceTier: String = PriceTier.RETAIL,
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val subtotalMinor: Long,
    val orderDiscountMinor: Long,
    val taxRateBps: Long,
    val taxInclusive: Boolean,
    val taxMinor: Long,
    val totalMinor: Long,
    val paidMinor: Long,
    val dueMinor: Long,
    val totalCostSnapshotMinor: Long,
    val status: String = SaleStatus.COMPLETED,
    val note: String = "",
    val soldAtEpochMs: Long
)

@Entity(
    tableName = "sale_items",
    foreignKeys = [
        ForeignKey(
            entity = SaleEntity::class,
            parentColumns = ["id"],
            childColumns = ["saleId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = ProductEntity::class,
            parentColumns = ["id"],
            childColumns = ["productId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["saleId"]),
        Index(value = ["productId"])
    ]
)
data class SaleItemEntity(
    @PrimaryKey val id: String,
    val saleId: String,
    val productId: String,
    val productNameSnapshot: String,
    val productCodeSnapshot: String,
    val unitNameSnapshot: String,
    val conversionFactorMilli: Long = MoneyEngine.QTY_SCALE,
    val qtyMilli: Long, // In selected unit
    val baseQtyMilli: Long, // In base stock unit
    val refundedBaseQtyMilli: Long = 0L,
    val unitPriceSnapshotMinor: Long,
    val unitCostSnapshotMinor: Long, // Historical cost per BASE unit at time of sale
    val lineDiscountMinor: Long = 0L,
    val lineTotalMinor: Long,
    val lineCogsSnapshotMinor: Long,
    val priceTier: String = PriceTier.RETAIL
)

@Entity(
    tableName = "sale_payments",
    foreignKeys = [
        ForeignKey(
            entity = SaleEntity::class,
            parentColumns = ["id"],
            childColumns = ["saleId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = FinancialAccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["saleId"]),
        Index(value = ["accountId"])
    ]
)
data class SalePaymentEntity(
    @PrimaryKey val id: String,
    val saleId: String,
    val accountId: String,
    val accountNameSnapshot: String,
    val accountTypeSnapshot: String,
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val amountMinor: Long,
    val paidAtEpochMs: Long
)

@Entity(
    tableName = "customer_payments",
    foreignKeys = [
        ForeignKey(
            entity = CustomerEntity::class,
            parentColumns = ["id"],
            childColumns = ["customerId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = SaleEntity::class,
            parentColumns = ["id"],
            childColumns = ["saleId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = FinancialAccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["customerId", "paidAtEpochMs"]),
        Index(value = ["saleId"]),
        Index(value = ["accountId"]),
        Index(value = ["clientRequestId"], unique = true)
    ]
)
data class CustomerPaymentEntity(
    @PrimaryKey val id: String,
    val customerId: String,
    val saleId: String? = null,
    val accountId: String,
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val amountMinor: Long,
    val note: String = "",
    val clientRequestId: String,
    val paidAtEpochMs: Long
)

@Entity(
    tableName = "refunds",
    foreignKeys = [
        ForeignKey(
            entity = SaleEntity::class,
            parentColumns = ["id"],
            childColumns = ["saleId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = FinancialAccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["refundAccountId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["saleId"]),
        Index(value = ["refundAccountId"]),
        Index(value = ["refundedAtEpochMs"]),
        Index(value = ["clientRequestId"], unique = true)
    ]
)
data class RefundEntity(
    @PrimaryKey val id: String,
    val refundNo: String,
    val saleId: String,
    val refundAccountId: String? = null, // null when credited purely against customer receivable
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val refundTotalMinor: Long,
    val cashRefundedMinor: Long,
    val creditReducedMinor: Long,
    val costReversalMinor: Long, // COGS reversed for restocked items
    val restockItems: Boolean,
    val reason: String = "",
    val clientRequestId: String,
    val refundedAtEpochMs: Long
)

@Entity(
    tableName = "refund_items",
    foreignKeys = [
        ForeignKey(
            entity = RefundEntity::class,
            parentColumns = ["id"],
            childColumns = ["refundId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SaleItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["saleItemId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["refundId"]),
        Index(value = ["saleItemId"])
    ]
)
data class RefundItemEntity(
    @PrimaryKey val id: String,
    val refundId: String,
    val saleItemId: String,
    val productId: String,
    val qtyBaseMilli: Long,
    val refundAmountMinor: Long,
    val costReversalMinor: Long,
    val restocked: Boolean
)
