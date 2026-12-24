package com.nexora.pos.core.database.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.DEFAULT_TIMEZONE_ID

@Entity(
    tableName = "financial_accounts",
    indices = [
        Index(value = ["name"], unique = true),
        Index(value = ["type"]),
        Index(value = ["isActive"])
    ]
)
data class FinancialAccountEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: String, // CASH, KBZ_PAY, WAVE_PAY, BANK
    val accountNumber: String = "",
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val openingBalanceMinor: Long = 0L,
    val currentBalanceMinor: Long = 0L,
    val isSystem: Boolean = false,
    val isActive: Boolean = true,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "account_txns",
    foreignKeys = [
        ForeignKey(
            entity = FinancialAccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["clientRequestId"], unique = true),
        Index(value = ["accountId", "occurredAtEpochMs"]),
        Index(value = ["transferGroupId"]),
        Index(value = ["referenceId"])
    ]
)
data class AccountTxnEntity(
    @PrimaryKey val id: String,
    val clientRequestId: String,
    val accountId: String,
    val txnType: String,
    val direction: String, // IN, OUT
    val amountMinor: Long,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val transferGroupId: String? = null,
    val affectsOperatingExpense: Boolean = false,
    val referenceType: String = "",
    val referenceId: String? = null,
    val description: String = "",
    val occurredAtEpochMs: Long
)

@Entity(
    tableName = "expense_categories",
    indices = [Index(value = ["name"], unique = true)]
)
data class ExpenseCategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    val isSystem: Boolean = false
)

@Entity(
    tableName = "expenses",
    foreignKeys = [
        ForeignKey(
            entity = ExpenseCategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["categoryId"],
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
        Index(value = ["clientRequestId"], unique = true),
        Index(value = ["categoryId"]),
        Index(value = ["accountId"]),
        Index(value = ["expenseAtEpochMs"])
    ]
)
data class ExpenseEntity(
    @PrimaryKey val id: String,
    val clientRequestId: String,
    val categoryId: String,
    val accountId: String,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val title: String,
    val amountMinor: Long,
    val note: String = "",
    val expenseAtEpochMs: Long
)

@Entity(
    tableName = "daily_closings",
    indices = [
        Index(value = ["zReportNo"], unique = true),
        Index(value = ["periodEndEpochMs"])
    ]
)
data class DailyClosingEntity(
    @PrimaryKey val id: String,
    val zReportNo: String,
    val timezoneId: String = DEFAULT_TIMEZONE_ID,
    val periodStartEpochMs: Long,
    val periodEndEpochMs: Long,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val totalSalesMinor: Long,
    val refundsMinor: Long,
    val netSalesMinor: Long,
    val cogsMinor: Long,
    val grossProfitMinor: Long,
    val operatingExpensesMinor: Long,
    val otherIncomeMinor: Long = 0L,
    val shrinkageMinor: Long = 0L,
    val netProfitMinor: Long,
    val expectedCashMinor: Long,
    val countedCashMinor: Long,
    val varianceMinor: Long,
    val salesCount: Int,
    val refundCount: Int,
    val varianceNote: String = "",
    val snapshotJson: String,
    val closedAtEpochMs: Long
)

@Entity(tableName = "document_sequences")
data class DocumentSequenceEntity(
    @PrimaryKey val sequenceKey: String,
    val nextNumber: Long
)

@Entity(tableName = "schema_meta")
data class SchemaMetaEntity(
    @PrimaryKey val metaKey: String,
    val metaValue: String
)
