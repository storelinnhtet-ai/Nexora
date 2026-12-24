package com.nexora.pos.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.QTY_SCALE_MILLI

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
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val allowCredit: Boolean = false,
    val creditLimitMinor: Long? = null,
    val receivableMinor: Long = 0L,
    val isArchived: Boolean = false,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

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
    val priceTier: String,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val subtotalMinor: Long,
    val orderDiscountMinor: Long,
    val taxRateBps: Long,
    val taxInclusive: Boolean,
    val taxMinor: Long,
    val totalMinor: Long,
    val cashTenderedMinor: Long = 0L,
    val changeMinor: Long = 0L,
    val paidMinor: Long,
    val dueMinor: Long,
    val creditReducedByRefundMinor: Long = 0L,
    val totalCogsSnapshotMinor: Long,
    val status: String,
    val note: String = "",
    val soldAtEpochMs: Long
)

@Entity(
    tableName = "sale_line_items",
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
data class SaleLineItemEntity(
    @PrimaryKey val id: String,
    val saleId: String,
    val productId: String,
    val nameSnapshot: String,
    val codeSnapshot: String,
    val unitSnapshot: String,
    val factorMilli: Long = QTY_SCALE_MILLI,
    val qtyMilli: Long,
    val baseQtyMilli: Long,
    val refundedBaseQtyMilli: Long = 0L,
    val refundedAmountMinor: Long = 0L,
    val unitPriceSnapshotMinor: Long,
    val unitCostSnapshotMinor: Long,
    val lineDiscountMinor: Long = 0L,
    val allocatedOrderDiscountMinor: Long = 0L,
    val lineTaxMinor: Long = 0L,
    val lineTotalMinor: Long,
    val lineCogsSnapshotMinor: Long,
    val priceTier: String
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
        Index(value = ["refundNo"], unique = true),
        Index(value = ["clientRequestId"], unique = true),
        Index(value = ["saleId"]),
        Index(value = ["refundAccountId"]),
        Index(value = ["refundedAtEpochMs"])
    ]
)
data class RefundEntity(
    @PrimaryKey val id: String,
    val refundNo: String,
    val clientRequestId: String,
    val saleId: String,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val refundTotalMinor: Long,
    val cashRefundedMinor: Long,
    val creditReducedMinor: Long,
    val taxReversedMinor: Long = 0L,
    val cogsReversalMinor: Long,
    val refundAccountId: String? = null,
    val restockItems: Boolean,
    val reason: String = "",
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
            entity = SaleLineItemEntity::class,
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

@Entity(
    tableName = "payments",
    foreignKeys = [
        ForeignKey(
            entity = FinancialAccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = SaleEntity::class,
            parentColumns = ["id"],
            childColumns = ["saleId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = CustomerEntity::class,
            parentColumns = ["id"],
            childColumns = ["customerId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = SupplierEntity::class,
            parentColumns = ["id"],
            childColumns = ["supplierId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = RefundEntity::class,
            parentColumns = ["id"],
            childColumns = ["refundId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["clientRequestId"], unique = true),
        Index(value = ["accountId", "paidAtEpochMs"]),
        Index(value = ["saleId"]),
        Index(value = ["customerId"]),
        Index(value = ["supplierId"]),
        Index(value = ["refundId"])
    ]
)
data class PaymentEntity(
    @PrimaryKey val id: String,
    val clientRequestId: String,
    val purpose: String, // SALE, CUSTOMER_CREDIT, SUPPLIER, REFUND
    val accountId: String,
    val direction: String, // IN, OUT
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val amountMinor: Long,
    val saleId: String? = null,
    val customerId: String? = null,
    val supplierId: String? = null,
    val refundId: String? = null,
    val note: String = "",
    val paidAtEpochMs: Long
)

@Entity(
    tableName = "customer_payment_allocations",
    foreignKeys = [
        ForeignKey(
            entity = PaymentEntity::class,
            parentColumns = ["id"],
            childColumns = ["paymentId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = SaleEntity::class,
            parentColumns = ["id"],
            childColumns = ["saleId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["paymentId"]),
        Index(value = ["saleId"])
    ]
)
data class CustomerPaymentAllocationEntity(
    @PrimaryKey val id: String,
    val paymentId: String,
    val saleId: String,
    val allocatedMinor: Long
)

@Entity(
    tableName = "supplier_payment_allocations",
    foreignKeys = [
        ForeignKey(
            entity = PaymentEntity::class,
            parentColumns = ["id"],
            childColumns = ["paymentId"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = PurchaseOrderEntity::class,
            parentColumns = ["id"],
            childColumns = ["purchaseOrderId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["paymentId"]),
        Index(value = ["purchaseOrderId"])
    ]
)
data class SupplierPaymentAllocationEntity(
    @PrimaryKey val id: String,
    val paymentId: String,
    val purchaseOrderId: String,
    val allocatedMinor: Long
)
