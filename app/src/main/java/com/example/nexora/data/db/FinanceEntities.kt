package com.example.nexora.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.example.nexora.domain.MoneyEngine

object AccountType {
    const val CASH = "CASH"
    const val KBZ_PAY = "KBZ_PAY"
    const val WAVE_PAY = "WAVE_PAY"
    const val BANK = "BANK"
}

object TransactionDirection {
    const val IN = "IN"
    const val OUT = "OUT"
}

object AccountTransactionType {
    const val OPENING_BALANCE = "OPENING_BALANCE"
    const val SALE_PAYMENT = "SALE_PAYMENT"
    const val CUSTOMER_CREDIT_PAYMENT = "CUSTOMER_CREDIT_PAYMENT"
    const val REFUND_OUT = "REFUND_OUT"
    const val OPERATING_EXPENSE = "OPERATING_EXPENSE"
    const val SUPPLIER_PAYMENT = "SUPPLIER_PAYMENT" // Explicitly NOT counted as Operating Expense
    const val OTHER_INCOME = "OTHER_INCOME"
    const val TRANSFER_OUT = "TRANSFER_OUT"
    const val TRANSFER_IN = "TRANSFER_IN"
    const val RECONCILIATION_ADJUSTMENT = "RECONCILIATION_ADJUSTMENT"
}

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
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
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
        Index(value = ["accountId", "occurredAtEpochMs"]),
        Index(value = ["transferGroupId"]),
        Index(value = ["referenceId"]),
        Index(value = ["clientRequestId"], unique = true)
    ]
)
data class AccountTransactionEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val txnType: String,
    val direction: String, // IN or OUT
    val amountMinor: Long, // Always strictly positive
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val transferGroupId: String? = null,
    val referenceType: String = "",
    val referenceId: String? = null,
    val affectsOperatingExpense: Boolean = false,
    val description: String = "",
    val clientRequestId: String,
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
    tableName = "operating_expenses",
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
        Index(value = ["categoryId"]),
        Index(value = ["accountId"]),
        Index(value = ["expenseAtEpochMs"]),
        Index(value = ["clientRequestId"], unique = true)
    ]
)
data class OperatingExpenseEntity(
    @PrimaryKey val id: String,
    val categoryId: String,
    val accountId: String,
    val title: String,
    val amountMinor: Long,
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val note: String = "",
    val clientRequestId: String,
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
    val periodStartEpochMs: Long,
    val periodEndEpochMs: Long,
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val totalSalesMinor: Long,
    val refundsMinor: Long,
    val netSalesMinor: Long,
    val cogsMinor: Long,
    val grossProfitMinor: Long,
    val operatingExpensesMinor: Long,
    val netProfitMinor: Long,
    val expectedCashMinor: Long,
    val countedCashMinor: Long,
    val varianceMinor: Long,
    val salesCount: Int,
    val refundCount: Int,
    val varianceNote: String = "",
    val snapshotJson: String = "",
    val closedAtEpochMs: Long
)

@Entity(tableName = "document_sequences")
data class DocumentSequenceEntity(
    @PrimaryKey val sequenceKey: String,
    val nextNumber: Long
)
