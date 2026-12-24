package com.nexora.pos.core.database

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.nexora.pos.core.database.dao.AccountTxnDao
import com.nexora.pos.core.database.dao.AuditDao
import com.nexora.pos.core.database.dao.CategoryDao
import com.nexora.pos.core.database.dao.ClosingAndMetaDao
import com.nexora.pos.core.database.dao.CustomerDao
import com.nexora.pos.core.database.dao.ExpenseDao
import com.nexora.pos.core.database.dao.FinancialAccountDao
import com.nexora.pos.core.database.dao.PaymentDao
import com.nexora.pos.core.database.dao.ProductDao
import com.nexora.pos.core.database.dao.ProductUnitDao
import com.nexora.pos.core.database.dao.PurchaseOrderDao
import com.nexora.pos.core.database.dao.RefundDao
import com.nexora.pos.core.database.dao.SaleDao
import com.nexora.pos.core.database.dao.StockMovementDao
import com.nexora.pos.core.database.dao.SupplierDao
import com.nexora.pos.core.database.entity.AccountTxnEntity
import com.nexora.pos.core.database.entity.AuditItemEntity
import com.nexora.pos.core.database.entity.AuditSessionEntity
import com.nexora.pos.core.database.entity.CategoryEntity
import com.nexora.pos.core.database.entity.CustomerEntity
import com.nexora.pos.core.database.entity.CustomerPaymentAllocationEntity
import com.nexora.pos.core.database.entity.DailyClosingEntity
import com.nexora.pos.core.database.entity.DocumentSequenceEntity
import com.nexora.pos.core.database.entity.ExpenseCategoryEntity
import com.nexora.pos.core.database.entity.ExpenseEntity
import com.nexora.pos.core.database.entity.FinancialAccountEntity
import com.nexora.pos.core.database.entity.PaymentEntity
import com.nexora.pos.core.database.entity.ProductEntity
import com.nexora.pos.core.database.entity.ProductUnitEntity
import com.nexora.pos.core.database.entity.PurchaseOrderEntity
import com.nexora.pos.core.database.entity.PurchaseOrderItemEntity
import com.nexora.pos.core.database.entity.RefundEntity
import com.nexora.pos.core.database.entity.RefundItemEntity
import com.nexora.pos.core.database.entity.SaleEntity
import com.nexora.pos.core.database.entity.SaleLineItemEntity
import com.nexora.pos.core.database.entity.SchemaMetaEntity
import com.nexora.pos.core.database.entity.StockMovementEntity
import com.nexora.pos.core.database.entity.SupplierEntity
import com.nexora.pos.core.database.entity.SupplierPaymentAllocationEntity
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.DEFAULT_MINOR_SCALE
import com.nexora.pos.core.domain.model.DEFAULT_TIMEZONE_ID
import java.util.UUID

/**
 * Authoritative clean-rebuild NEXORA Room Database (Schema Version 1).
 *
 * Guarantees:
 * - Foreign keys enforced on every connection (PRAGMA foreign_keys = ON).
 * - Partial unique index on active product barcodes (frees barcode after soft-delete).
 * - No fallbackToDestructiveMigration — explicit forward migrations only.
 * - Structural seeding ONLY (zero fake sales or mock balances).
 */
@Database(
    entities = [
        CategoryEntity::class,
        SupplierEntity::class,
        ProductEntity::class,
        ProductUnitEntity::class,
        PurchaseOrderEntity::class,
        PurchaseOrderItemEntity::class,
        StockMovementEntity::class,
        AuditSessionEntity::class,
        AuditItemEntity::class,
        CustomerEntity::class,
        SaleEntity::class,
        SaleLineItemEntity::class,
        RefundEntity::class,
        RefundItemEntity::class,
        PaymentEntity::class,
        CustomerPaymentAllocationEntity::class,
        SupplierPaymentAllocationEntity::class,
        FinancialAccountEntity::class,
        AccountTxnEntity::class,
        ExpenseCategoryEntity::class,
        ExpenseEntity::class,
        DailyClosingEntity::class,
        DocumentSequenceEntity::class,
        SchemaMetaEntity::class
    ],
    version = NexoraDatabase.SCHEMA_VERSION,
    exportSchema = true
)
abstract class NexoraDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun supplierDao(): SupplierDao
    abstract fun productDao(): ProductDao
    abstract fun productUnitDao(): ProductUnitDao
    abstract fun purchaseOrderDao(): PurchaseOrderDao
    abstract fun stockMovementDao(): StockMovementDao
    abstract fun auditDao(): AuditDao
    abstract fun customerDao(): CustomerDao
    abstract fun saleDao(): SaleDao
    abstract fun refundDao(): RefundDao
    abstract fun paymentDao(): PaymentDao
    abstract fun financialAccountDao(): FinancialAccountDao
    abstract fun accountTxnDao(): AccountTxnDao
    abstract fun expenseDao(): ExpenseDao
    abstract fun closingAndMetaDao(): ClosingAndMetaDao

    companion object {
        const val SCHEMA_VERSION = 1
        const val DB_FILE_NAME = "nexora_clean_v1.db"

        const val ACCOUNT_CASH_ID = "acct_cash"
        const val ACCOUNT_KBZ_ID = "acct_kbzpay"
        const val ACCOUNT_WAVE_ID = "acct_wavepay"

        const val META_DB_UUID = "db_uuid"
        const val META_CURRENCY_CODE = "currency_code"
        const val META_MINOR_SCALE = "minor_unit_scale"
        const val META_TIMEZONE_ID = "timezone_id"
        const val META_CREATED_AT = "created_at_epoch_ms"

        fun create(context: Context): NexoraDatabase =
            Room.databaseBuilder(context.applicationContext, NexoraDatabase::class.java, DB_FILE_NAME)
                .addCallback(DatabaseInitCallback)
                .build()

        object DatabaseInitCallback : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                db.execSQL("PRAGMA foreign_keys = ON;")
            }

            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                db.execSQL("PRAGMA foreign_keys = ON;")
                installPartialIndexesAndSeed(db)
            }
        }

        fun installPartialIndexesAndSeed(db: SupportSQLiteDatabase, nowMs: Long = System.currentTimeMillis()) {
            // Partial unique index: active barcodes must be unique, soft-deleted barcodes become reusable
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS idx_products_barcode_active " +
                    "ON products(barcode) WHERE barcode IS NOT NULL AND isDeleted = 0"
            )

            // Schema lineage metadata
            val meta = listOf(
                META_DB_UUID to UUID.randomUUID().toString(),
                META_CURRENCY_CODE to DEFAULT_CURRENCY_CODE,
                META_MINOR_SCALE to DEFAULT_MINOR_SCALE.toString(),
                META_TIMEZONE_ID to DEFAULT_TIMEZONE_ID,
                META_CREATED_AT to nowMs.toString()
            )
            meta.forEach { (k, v) ->
                db.execSQL(
                    "INSERT OR IGNORE INTO schema_meta (metaKey, metaValue) VALUES (?, ?)",
                    arrayOf<Any>(k, v)
                )
            }

            // Structural default payment accounts (0 balance — zero fake data)
            val accounts = listOf(
                Triple(ACCOUNT_CASH_ID, "Cash", "CASH"),
                Triple(ACCOUNT_KBZ_ID, "KBZPay", "KBZ_PAY"),
                Triple(ACCOUNT_WAVE_ID, "WavePay", "WAVE_PAY")
            )
            accounts.forEach { (id, name, type) ->
                db.execSQL(
                    """
                    INSERT OR IGNORE INTO financial_accounts
                    (id, name, type, accountNumber, currencyCode, openingBalanceMinor, currentBalanceMinor, isSystem, isActive, createdAtEpochMs, updatedAtEpochMs)
                    VALUES (?, ?, ?, '', ?, 0, 0, 1, 1, ?, ?)
                    """.trimIndent(),
                    arrayOf<Any>(id, name, type, DEFAULT_CURRENCY_CODE, nowMs, nowMs)
                )
            }

            // Default operating expense categories (never supplier inventory purchases)
            val expenseCats = listOf(
                "exp_rent" to "Rent",
                "exp_utilities" to "Electricity & Utilities",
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

            // Monotonic document sequence counters
            listOf("RECEIPT", "PO", "REFUND", "Z_REPORT").forEach { key ->
                db.execSQL(
                    "INSERT OR IGNORE INTO document_sequences (sequenceKey, nextNumber) VALUES (?, 1)",
                    arrayOf<Any>(key)
                )
            }
        }
    }
}
