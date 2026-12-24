package com.example.nexora.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.nexora.domain.MoneyEngine

/**
 * Authoritative Room database for NEXORA (Schema Version 1).
 *
 * Rules:
 * - Never use fallbackToDestructiveMigration in production.
 * - Export schema JSON to app/schemas for migration verification.
 * - Enforce SQLite foreign keys on every connection.
 * - Seed only structural reference accounts & expense categories (ZERO fake transactions).
 */
@Database(
    entities = [
        CategoryEntity::class,
        SupplierEntity::class,
        ProductEntity::class,
        ProductUnitEntity::class,
        StockMovementEntity::class,
        PurchaseOrderEntity::class,
        AuditSessionEntity::class,
        AuditItemEntity::class,
        CustomerEntity::class,
        SaleEntity::class,
        SaleItemEntity::class,
        SalePaymentEntity::class,
        CustomerPaymentEntity::class,
        RefundEntity::class,
        RefundItemEntity::class,
        FinancialAccountEntity::class,
        AccountTransactionEntity::class,
        ExpenseCategoryEntity::class,
        OperatingExpenseEntity::class,
        DailyClosingEntity::class,
        DocumentSequenceEntity::class
    ],
    version = NexoraDatabase.SCHEMA_VERSION,
    exportSchema = true
)
abstract class NexoraDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun supplierDao(): SupplierDao
    abstract fun productDao(): ProductDao
    abstract fun productUnitDao(): ProductUnitDao
    abstract fun stockMovementDao(): StockMovementDao
    abstract fun purchaseOrderDao(): PurchaseOrderDao
    abstract fun auditDao(): AuditDao
    abstract fun customerDao(): CustomerDao
    abstract fun saleDao(): SaleDao
    abstract fun saleItemDao(): SaleItemDao
    abstract fun salePaymentDao(): SalePaymentDao
    abstract fun customerPaymentDao(): CustomerPaymentDao
    abstract fun refundDao(): RefundDao
    abstract fun financialAccountDao(): FinancialAccountDao
    abstract fun accountTransactionDao(): AccountTransactionDao
    abstract fun expenseDao(): ExpenseDao
    abstract fun dailyClosingDao(): DailyClosingDao
    abstract fun documentSequenceDao(): DocumentSequenceDao

    companion object {
        const val SCHEMA_VERSION = 1
        const val DB_NAME = "nexora_pos.db"

        const val ACCOUNT_ID_CASH = "acct_cash"
        const val ACCOUNT_ID_KBZ = "acct_kbzpay"
        const val ACCOUNT_ID_WAVE = "acct_wavepay"

        @Volatile
        private var INSTANCE: NexoraDatabase? = null

        fun getInstance(context: Context): NexoraDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context.applicationContext).also { INSTANCE = it }
            }
        }

        private fun buildDatabase(context: Context): NexoraDatabase {
            return Room.databaseBuilder(context, NexoraDatabase::class.java, DB_NAME)
                .addCallback(SeedReferenceCallback)
                .build()
        }

        object SeedReferenceCallback : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                db.execSQL("PRAGMA foreign_keys = ON;")
            }

            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                db.execSQL("PRAGMA foreign_keys = ON;")
                seedStructuralDefaults(db)
            }
        }

        fun seedStructuralDefaults(db: SupportSQLiteDatabase) {
            val now = System.currentTimeMillis()
            val currency = MoneyEngine.DEFAULT_CURRENCY_CODE

            // Structural payment accounts with 0 opening balance (no fake transactions)
            val accounts = listOf(
                Triple(ACCOUNT_ID_CASH, "Cash", AccountType.CASH),
                Triple(ACCOUNT_ID_KBZ, "KBZPay", AccountType.KBZ_PAY),
                Triple(ACCOUNT_ID_WAVE, "WavePay", AccountType.WAVE_PAY)
            )
            accounts.forEach { (id, name, type) ->
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO financial_accounts
                    (id, name, type, accountNumber, currencyCode, openingBalanceMinor, currentBalanceMinor, isSystem, isActive, createdAtEpochMs, updatedAtEpochMs)
                    VALUES (?, ?, ?, '', ?, 0, 0, 1, 1, ?, ?)
                    """.trimIndent(),
                    arrayOf<Any>(id, name, type, currency, now, now)
                )
            }

            // Default expense categories (operating expenses only — NOT supplier inventory purchases)
            val expenseCats = listOf(
                "exp_rent" to "Rent",
                "exp_electric" to "Electricity & Utilities",
                "exp_wages" to "Staff Wages",
                "exp_delivery" to "Delivery & Transport",
                "exp_packaging" to "Packaging",
                "exp_other" to "Other Overhead"
            )
            expenseCats.forEach { (id, name) ->
                db.execSQL(
                    "INSERT OR IGNORE INTO expense_categories (id, name, isSystem) VALUES (?, ?, 1)",
                    arrayOf<Any>(id, name)
                )
            }

            // Document sequence counters
            listOf("RECEIPT" to 1L, "REFUND" to 1L, "Z_REPORT" to 1L).forEach { (key, next) ->
                db.execSQL(
                    "INSERT OR IGNORE INTO document_sequences (sequenceKey, nextNumber) VALUES (?, ?)",
                    arrayOf<Any>(key, next)
                )
            }
        }
    }
}
