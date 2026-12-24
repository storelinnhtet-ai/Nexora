package com.nexora.pos.core.data.migration

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.room.withTransaction
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.datastore.AccentTheme
import com.nexora.pos.core.datastore.SettingsStore
import com.nexora.pos.core.datastore.ThemeMode
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.DEFAULT_TIMEZONE_ID
import com.nexora.pos.core.domain.model.PriceTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

enum class MigrationIssueSeverity { SKIPPED, FLAGGED, INCOMPATIBLE }

data class MigrationEntitySummary(
    val table: String,
    val totalFound: Int,
    val toImport: Int,
    val toSkipDuplicate: Int,
    val flagged: Int
)

data class MigrationIssue(
    val table: String,
    val recordId: String,
    val severity: MigrationIssueSeverity,
    val reason: String
)

data class LegacyMigrationPreview(
    val legacyDbExists: Boolean,
    val legacyPrefsExist: Boolean,
    val legacyDbPath: String,
    val sourceSha256: String?,
    val alreadyMigrated: Boolean,
    val entitySummaries: List<MigrationEntitySummary>,
    val issues: List<MigrationIssue>,
    val prefsToImport: Boolean,
    val prefsSummary: String,
    val canImportSafely: Boolean,
    val blockerMessage: String? = null
) {
    val totalToImport: Int get() = entitySummaries.sumOf { it.toImport }
    val totalToSkip: Int get() = entitySummaries.sumOf { it.toSkipDuplicate }
    val totalFlagged: Int get() = entitySummaries.sumOf { it.flagged }
}

data class LegacyMigrationReport(
    val sourceSha256Before: String?,
    val sourceSha256After: String?,
    val sourceUnchanged: Boolean,
    val importedByTable: Map<String, Int>,
    val skippedCount: Int,
    val flaggedCount: Int,
    val failedCount: Int,
    val prefsMigrated: Boolean,
    val issues: List<MigrationIssue>,
    val fullySucceeded: Boolean,
    val alreadyCompletedPreviously: Boolean
)

/**
 * User-initiated, read-only legacy database migration tool:
 * - Source: `nexora_pos.db` (opened strictly SQLiteDatabase.OPEN_READONLY)
 * - Source prefs: `datastore/nexora_preferences.preferences_pb` (read-only snapshot)
 * - Destination: `nexora_clean_v1.db` (Room Schema v1 — untouched)
 *
 * Rules enforced:
 * - NEVER runs automatically at startup.
 * - NEVER modifies or deletes `nexora_pos.db` or `nexora_preferences`.
 * - Verifies source file SHA-256 before and after import.
 * - Requires explicit preview + user confirmation.
 * - Uses single transaction-safe, idempotent import (re-running never duplicates data).
 * - Never claims full success if any records were skipped, flagged, or failed.
 */
class LegacyMigrationRepository(
    private val context: Context,
    private val destDb: NexoraDatabase,
    private val settingsStore: SettingsStore,
    private val clock: Clock,
    private val legacyDbFileOverride: File? = null,
    private val legacyPrefsFileOverride: File? = null
) {
    private val legacyDbFile: File
        get() = legacyDbFileOverride ?: context.getDatabasePath(LEGACY_DB_NAME)

    private val legacyPrefsFile: File
        get() = legacyPrefsFileOverride ?: File(context.filesDir, "datastore/$LEGACY_PREFS_NAME.preferences_pb")

    suspend fun inspectLegacyDatabase(): NexoraResult<LegacyMigrationPreview> =
        withContext(Dispatchers.IO) {
            try {
                val dbFile = legacyDbFile
                val prefsExists = legacyPrefsFile.isFile
                if (!dbFile.isFile) {
                    return@withContext NexoraResult.Success(
                        LegacyMigrationPreview(
                            legacyDbExists = false,
                            legacyPrefsExist = prefsExists,
                            legacyDbPath = dbFile.name,
                            sourceSha256 = null,
                            alreadyMigrated = isMigrationMarkerSet(),
                            entitySummaries = emptyList(),
                            issues = emptyList(),
                            prefsToImport = prefsExists,
                            prefsSummary = if (prefsExists) "Legacy preferences detected" else "No legacy preferences found",
                            canImportSafely = false,
                            blockerMessage = null
                        )
                    )
                }

                val shaBefore = sha256File(dbFile)
                val alreadyMigrated = isMigrationMarkerSet()
                val legacyDb = SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
                val plan = try {
                    buildMigrationPlan(legacyDb, destDb.openHelper.readableDatabase)
                } finally {
                    legacyDb.close()
                }

                val prefsSummary = if (prefsExists) {
                    readLegacyPrefsSummary()
                } else {
                    "No legacy preferences found"
                }

                val hasIncompatible = plan.issues.any { it.severity == MigrationIssueSeverity.INCOMPATIBLE }
                NexoraResult.Success(
                    LegacyMigrationPreview(
                        legacyDbExists = true,
                        legacyPrefsExist = prefsExists,
                        legacyDbPath = dbFile.name,
                        sourceSha256 = shaBefore,
                        alreadyMigrated = alreadyMigrated,
                        entitySummaries = plan.summaries,
                        issues = plan.issues,
                        prefsToImport = prefsExists && !alreadyMigrated,
                        prefsSummary = prefsSummary,
                        canImportSafely = !hasIncompatible,
                        blockerMessage = if (hasIncompatible) "Incompatible legacy records detected — review flagged issues before importing." else null
                    )
                )
            } catch (e: Exception) {
                NexoraResult.Failure(
                    NexoraError.DatabaseFailure("LEGACY_INSPECT", e.message ?: "Failed to inspect legacy database")
                )
            }
        }

    /**
     * Executes explicit user-confirmed migration inside a single Room transaction.
     * Re-running an already completed migration is strictly idempotent and inserts 0 duplicates.
     */
    suspend fun executeMigration(includePreferences: Boolean): NexoraResult<LegacyMigrationReport> =
        withContext(Dispatchers.IO) {
            val dbFile = legacyDbFile
            if (!dbFile.isFile) {
                return@withContext NexoraResult.Failure(NexoraError.NotFound(LEGACY_DB_NAME))
            }

            val shaBefore = sha256File(dbFile)
            val legacyDb = try {
                SQLiteDatabase.openDatabase(dbFile.path, null, SQLiteDatabase.OPEN_READONLY)
            } catch (e: Exception) {
                return@withContext NexoraResult.Failure(
                    NexoraError.DatabaseFailure("LEGACY_OPEN_RO", e.message ?: "Cannot open legacy DB read-only")
                )
            }

            try {
                var importedByTable = LinkedHashMap<String, Int>()
                var issues = mutableListOf<MigrationIssue>()
                var skipped = 0
                var flagged = 0
                var failed = 0
                var alreadyCompleted = false

                destDb.withTransaction {
                    val destSql = destDb.openHelper.writableDatabase
                    destSql.execSQL("PRAGMA foreign_keys = ON;")

                    val existingMarker = queryMeta(destSql, META_LEGACY_MIGRATED_SHA)
                    if (existingMarker != null && existingMarker == shaBefore) {
                        alreadyCompleted = true
                        return@withTransaction
                    }

                    val plan = buildMigrationPlan(legacyDb, destSql)
                    issues = plan.issues.toMutableList()
                    importedByTable = LinkedHashMap()

                    // Apply inserts in strict parent-to-child FK order (IGNORE/skip existing IDs for idempotency)
                    for ((table, rows) in plan.insertsByTable) {
                        var inserted = 0
                        for ((recId, cv) in rows) {
                            val res = destSql.insert(table, SQLiteDatabase.CONFLICT_IGNORE, cv)
                            if (res != -1L) {
                                inserted++
                            } else {
                                skipped++
                                issues.add(
                                    MigrationIssue(table, recId, MigrationIssueSeverity.SKIPPED, "Duplicate primary key or unique constraint")
                                )
                            }
                        }
                        importedByTable[table] = inserted
                    }

                    // Handle system financial account balance reconciliation (never double-add)
                    for ((acctId, legacyAcct) in plan.accountBalanceUpdates) {
                        val hasExistingTxns = queryLong(
                            destSql,
                            "SELECT COUNT(*) FROM account_txns WHERE accountId = ?",
                            arrayOf(acctId)
                        ) > 0L
                        val curOpening = queryLong(
                            destSql,
                            "SELECT openingBalanceMinor FROM financial_accounts WHERE id = ?",
                            arrayOf(acctId)
                        )
                        val curBalance = queryLong(
                            destSql,
                            "SELECT currentBalanceMinor FROM financial_accounts WHERE id = ?",
                            arrayOf(acctId)
                        )
                        if (curOpening == 0L && curBalance == 0L && !hasExistingTxns) {
                            val cv = ContentValues().apply {
                                put("openingBalanceMinor", legacyAcct.openingMinor)
                                put("currentBalanceMinor", legacyAcct.currentMinor)
                                put("accountNumber", legacyAcct.accountNumber)
                                put("updatedAtEpochMs", clock.nowEpochMs())
                            }
                            destSql.update("financial_accounts", SQLiteDatabase.CONFLICT_ABORT, cv, "id = ?", arrayOf(acctId))
                            importedByTable["financial_accounts"] =
                                (importedByTable["financial_accounts"] ?: 0) + 1
                        } else if (curBalance != legacyAcct.currentMinor) {
                            flagged++
                            issues.add(
                                MigrationIssue(
                                    "financial_accounts",
                                    acctId,
                                    MigrationIssueSeverity.FLAGGED,
                                    "Existing clean account already has activity (clean=$curBalance, legacy=${legacyAcct.currentMinor}); preserved clean balance"
                                )
                            )
                        }
                    }

                    // Merge document sequences monotonically (max of clean vs legacy)
                    for ((seqKey, legacyNext) in plan.sequenceMaxUpdates) {
                        val curNext = queryLong(
                            destSql,
                            "SELECT COALESCE(MAX(nextNumber), 1) FROM document_sequences WHERE sequenceKey = ?",
                            arrayOf(seqKey)
                        )
                        if (legacyNext > curNext) {
                            val cv = ContentValues().apply {
                                put("sequenceKey", seqKey)
                                put("nextNumber", legacyNext)
                            }
                            destSql.insert("document_sequences", SQLiteDatabase.CONFLICT_REPLACE, cv)
                        }
                    }

                    skipped += plan.issues.count { it.severity == MigrationIssueSeverity.SKIPPED }
                    flagged += plan.issues.count { it.severity == MigrationIssueSeverity.FLAGGED }
                    failed += plan.issues.count { it.severity == MigrationIssueSeverity.INCOMPATIBLE }

                    // Mark the database import complete independently from preferences.
                    // Preferences are migrated below with their own retryable marker.
                    val markerCv = ContentValues().apply {
                        put("metaKey", META_LEGACY_MIGRATED_SHA)
                        put("metaValue", shaBefore)
                    }
                    destSql.insert("schema_meta", SQLiteDatabase.CONFLICT_REPLACE, markerCv)

                    val tsCv = ContentValues().apply {
                        put("metaKey", META_LEGACY_MIGRATED_AT)
                        put("metaValue", clock.nowEpochMs().toString())
                    }
                    destSql.insert("schema_meta", SQLiteDatabase.CONFLICT_REPLACE, tsCv)
                }

                var prefsMigrated = false
                if (includePreferences && legacyPrefsFile.isFile) {
                    val prefsAlreadyMigrated = queryMeta(
                        destDb.openHelper.readableDatabase,
                        META_LEGACY_PREFS_MIGRATED_SHA
                    ) == shaBefore
                    if (!prefsAlreadyMigrated) {
                        prefsMigrated = migrateLegacyPreferencesSafely()
                        if (prefsMigrated) {
                            destDb.withTransaction {
                                val prefsMarker = ContentValues().apply {
                                    put("metaKey", META_LEGACY_PREFS_MIGRATED_SHA)
                                    put("metaValue", shaBefore)
                                }
                                destDb.openHelper.writableDatabase.insert(
                                    "schema_meta",
                                    SQLiteDatabase.CONFLICT_REPLACE,
                                    prefsMarker
                                )
                            }
                        }
                    }
                }

                val shaAfter = sha256File(dbFile)
                val sourceUnchanged = shaBefore == shaAfter
                val fullySucceeded = sourceUnchanged && skipped == 0 && flagged == 0 && failed == 0

                NexoraResult.Success(
                    LegacyMigrationReport(
                        sourceSha256Before = shaBefore,
                        sourceSha256After = shaAfter,
                        sourceUnchanged = sourceUnchanged,
                        importedByTable = importedByTable,
                        skippedCount = skipped,
                        flaggedCount = flagged,
                        failedCount = failed,
                        prefsMigrated = prefsMigrated,
                        issues = issues,
                        fullySucceeded = fullySucceeded,
                        alreadyCompletedPreviously = alreadyCompleted
                    )
                )
            } catch (e: Exception) {
                NexoraResult.Failure(
                    NexoraError.DatabaseFailure("LEGACY_IMPORT", e.message ?: "Migration failed and rolled back")
                )
            } finally {
                legacyDb.close()
            }
        }

    private fun buildMigrationPlan(
        legacyDb: SQLiteDatabase,
        destDb: androidx.sqlite.db.SupportSQLiteDatabase
    ): MigrationPlan {
        val issues = mutableListOf<MigrationIssue>()
        val summaries = mutableListOf<MigrationEntitySummary>()
        val inserts = LinkedHashMap<String, MutableList<Pair<String, ContentValues>>>()
        val acctUpdates = LinkedHashMap<String, LegacyAcctUpdate>()
        val seqUpdates = LinkedHashMap<String, Long>()

        fun listOfTable(name: String): MutableList<Pair<String, ContentValues>> =
            inserts.getOrPut(name) { ArrayList() }

        val existingTables = queryExistingTables(legacyDb)

        // 1. Categories
        val catIds = queryStringSet(destDb, "SELECT id FROM categories")
        val catNamesLower = queryStringSet(destDb, "SELECT LOWER(name) FROM categories").toMutableSet()
        val mappedCatId = HashMap<String, String>()
        if ("categories" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM categories", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val name = c.str("name").trim()
                    if (id in catIds) {
                        mappedCatId[id] = id; skip++
                        issues.add(MigrationIssue("categories", id, MigrationIssueSeverity.SKIPPED, "Already exists"))
                        continue
                    }
                    if (name.lowercase() in catNamesLower) {
                        val existingId = queryString(destDb, "SELECT id FROM categories WHERE LOWER(name) = LOWER(?)", arrayOf(name))
                        if (existingId != null) mappedCatId[id] = existingId
                        skip++
                        issues.add(MigrationIssue("categories", id, MigrationIssueSeverity.SKIPPED, "Duplicate category name: $name"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("name", name)
                        put("description", c.str("description"))
                        putNullableString("imagePath", c.optStr("imagePath"))
                        put("isArchived", c.lng("isArchived"))
                        put("sortOrder", c.lng("sortOrder"))
                        put("createdAtEpochMs", c.lng("createdAtEpochMs"))
                        put("updatedAtEpochMs", c.lng("updatedAtEpochMs"))
                    }
                    listOfTable("categories").add(id to cv)
                    catIds.add(id); catNamesLower.add(name.lowercase()); mappedCatId[id] = id
                    imp++
                }
            }
            summaries.add(MigrationEntitySummary("categories", total, imp, skip, flag))
        }

        // 2. Suppliers
        val supIds = queryStringSet(destDb, "SELECT id FROM suppliers")
        if ("suppliers" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM suppliers", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val currency = c.optStr("currencyCode") ?: DEFAULT_CURRENCY_CODE
                    if (currency != DEFAULT_CURRENCY_CODE) {
                        flag++
                        issues.add(MigrationIssue("suppliers", id, MigrationIssueSeverity.FLAGGED, "Non-MMK currency: $currency"))
                        continue
                    }
                    if (id in supIds) {
                        skip++
                        issues.add(MigrationIssue("suppliers", id, MigrationIssueSeverity.SKIPPED, "Already exists"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("name", c.str("name").trim())
                        put("phone", c.str("phone"))
                        put("address", c.str("address"))
                        put("note", c.str("note"))
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("payableMinor", c.lng("payableMinor"))
                        put("isArchived", c.lng("isArchived"))
                        put("createdAtEpochMs", c.lng("createdAtEpochMs"))
                        put("updatedAtEpochMs", c.lng("updatedAtEpochMs"))
                    }
                    listOfTable("suppliers").add(id to cv)
                    supIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("suppliers", total, imp, skip, flag))
        }

        // 3. Products (map purchasePriceMinor -> lastPurchaseCostMinor & avgCostMinor)
        val prodIds = queryStringSet(destDb, "SELECT id FROM products")
        val prodCodes = queryStringSet(destDb, "SELECT productCode FROM products")
        val activeBarcodes = queryStringSet(destDb, "SELECT barcode FROM products WHERE barcode IS NOT NULL AND isDeleted = 0")
        val prodBaseUnit = HashMap<String, String>()
        destDb.query("SELECT id, baseUnitName FROM products").use { c ->
            while (c.moveToNext()) prodBaseUnit[c.getString(0)] = c.getString(1)
        }
        if ("products" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM products", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val code = c.str("productCode").trim()
                    val barcode = c.optStr("barcode")?.trim()?.ifEmpty { null }
                    val isDeleted = c.lng("isDeleted") != 0L
                    val currency = c.optStr("currencyCode") ?: DEFAULT_CURRENCY_CODE
                    if (currency != DEFAULT_CURRENCY_CODE) {
                        flag++
                        issues.add(MigrationIssue("products", id, MigrationIssueSeverity.FLAGGED, "Non-MMK currency: $currency"))
                        continue
                    }
                    if (id in prodIds || code in prodCodes) {
                        skip++
                        issues.add(MigrationIssue("products", id, MigrationIssueSeverity.SKIPPED, "Duplicate product ID or code: $code"))
                        continue
                    }
                    if (!isDeleted && barcode != null && barcode in activeBarcodes) {
                        flag++
                        issues.add(MigrationIssue("products", id, MigrationIssueSeverity.FLAGGED, "Active barcode collision: $barcode"))
                        continue
                    }
                    val srcCat = c.str("categoryId")
                    val targetCat = mappedCatId[srcCat] ?: srcCat.takeIf { it in catIds }
                    if (targetCat == null) {
                        flag++
                        issues.add(MigrationIssue("products", id, MigrationIssueSeverity.FLAGGED, "Missing category reference: $srcCat"))
                        continue
                    }
                    val rawSup = c.optStr("supplierId")?.takeIf { it.isNotBlank() }
                    val targetSup = if (rawSup != null && rawSup in supIds) rawSup else null
                    if (rawSup != null && targetSup == null) {
                        issues.add(MigrationIssue("products", id, MigrationIssueSeverity.FLAGGED, "Supplier ref missing ($rawSup); cleared supplier link"))
                        flag++
                    }
                    val buyPrice = c.lng("purchasePriceMinor")
                    val baseUnit = c.str("baseUnitName").ifBlank { "pcs" }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("productCode", code)
                        putNullableString("barcode", barcode)
                        put("name", c.str("name").trim())
                        put("categoryId", targetCat)
                        putNullableString("supplierId", targetSup)
                        put("baseUnitName", baseUnit)
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("lastPurchaseCostMinor", buyPrice)
                        put("avgCostMinor", buyPrice)
                        put("retailPriceMinor", c.lng("retailPriceMinor"))
                        put("wholesalePriceMinor", c.lng("wholesalePriceMinor"))
                        put("stockQtyMilli", c.lng("stockQtyMilli"))
                        put("lowStockThresholdMilli", c.lng("lowStockThresholdMilli"))
                        putNullableString("imagePath", c.optStr("imagePath"))
                        put("note", c.str("note"))
                        put("isArchived", c.lng("isArchived"))
                        put("isDeleted", if (isDeleted) 1L else 0L)
                        put("createdAtEpochMs", c.lng("createdAtEpochMs"))
                        put("updatedAtEpochMs", c.lng("updatedAtEpochMs"))
                    }
                    listOfTable("products").add(id to cv)
                    prodIds.add(id); prodCodes.add(code); prodBaseUnit[id] = baseUnit
                    if (!isDeleted && barcode != null) activeBarcodes.add(barcode)
                    imp++
                }
            }
            summaries.add(MigrationEntitySummary("products", total, imp, skip, flag))
        }

        // 4. Product units
        val unitIds = queryStringSet(destDb, "SELECT id FROM product_units")
        if ("product_units" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM product_units", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val pid = c.str("productId")
                    if (id in unitIds) { skip++; continue }
                    if (pid !in prodIds) {
                        flag++
                        issues.add(MigrationIssue("product_units", id, MigrationIssueSeverity.FLAGGED, "Missing product ref: $pid"))
                        continue
                    }
                    val factor = c.lng("conversionFactorMilli")
                    if (factor <= 0L) {
                        flag++
                        issues.add(MigrationIssue("product_units", id, MigrationIssueSeverity.FLAGGED, "Invalid factor: $factor"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("productId", pid)
                        put("unitName", c.str("unitName").trim())
                        put("conversionFactorMilli", factor)
                        put("retailPriceMinor", c.lng("retailPriceMinor"))
                        put("wholesalePriceMinor", c.lng("wholesalePriceMinor"))
                    }
                    listOfTable("product_units").add(id to cv)
                    unitIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("product_units", total, imp, skip, flag))
        }

        // 5. Customers
        val custIds = queryStringSet(destDb, "SELECT id FROM customers")
        if ("customers" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM customers", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    if (id in custIds) { skip++; continue }
                    val limit = c.lng("creditLimitMinor")
                    val recv = c.lng("receivableMinor")
                    val allowCredit = limit > 0L || recv > 0L
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("name", c.str("name").trim())
                        put("phone", c.str("phone"))
                        put("address", c.str("address"))
                        put("note", c.str("note"))
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("allowCredit", if (allowCredit) 1L else 0L)
                        if (limit > 0L) put("creditLimitMinor", limit) else putNull("creditLimitMinor")
                        put("receivableMinor", recv)
                        put("isArchived", c.lng("isArchived"))
                        put("createdAtEpochMs", c.lng("createdAtEpochMs"))
                        put("updatedAtEpochMs", c.lng("updatedAtEpochMs"))
                    }
                    listOfTable("customers").add(id to cv)
                    custIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("customers", total, imp, skip, flag))
        }

        // 6. Financial accounts
        val acctIds = queryStringSet(destDb, "SELECT id FROM financial_accounts")
        val acctNamesLower = queryStringSet(destDb, "SELECT LOWER(name) FROM financial_accounts")
        if ("financial_accounts" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM financial_accounts", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val name = c.str("name").trim()
                    val currency = c.optStr("currencyCode") ?: DEFAULT_CURRENCY_CODE
                    if (currency != DEFAULT_CURRENCY_CODE) {
                        flag++
                        issues.add(MigrationIssue("financial_accounts", id, MigrationIssueSeverity.FLAGGED, "Non-MMK currency: $currency"))
                        continue
                    }
                    if (id in acctIds) {
                        acctUpdates[id] = LegacyAcctUpdate(
                            openingMinor = c.lng("openingBalanceMinor"),
                            currentMinor = c.lng("currentBalanceMinor"),
                            accountNumber = c.str("accountNumber")
                        )
                        imp++
                        continue
                    }
                    if (name.lowercase() in acctNamesLower) {
                        skip++
                        issues.add(MigrationIssue("financial_accounts", id, MigrationIssueSeverity.SKIPPED, "Duplicate account name: $name"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("name", name)
                        put("type", c.str("type"))
                        put("accountNumber", c.str("accountNumber"))
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("openingBalanceMinor", c.lng("openingBalanceMinor"))
                        put("currentBalanceMinor", c.lng("currentBalanceMinor"))
                        put("isSystem", c.lng("isSystem"))
                        put("isActive", c.lng("isActive"))
                        put("createdAtEpochMs", c.lng("createdAtEpochMs"))
                        put("updatedAtEpochMs", c.lng("updatedAtEpochMs"))
                    }
                    listOfTable("financial_accounts").add(id to cv)
                    acctIds.add(id); acctNamesLower.add(name.lowercase()); imp++
                }
            }
            summaries.add(MigrationEntitySummary("financial_accounts", total, imp, skip, flag))
        }

        // 7. Expense categories
        val expCatIds = queryStringSet(destDb, "SELECT id FROM expense_categories")
        val mappedExpCatId = HashMap<String, String>()
        if ("expense_categories" in existingTables) {
            var total = 0; var imp = 0; var skip = 0
            legacyDb.rawQuery("SELECT * FROM expense_categories", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val name = c.str("name").trim()
                    val existingByName = queryString(destDb, "SELECT id FROM expense_categories WHERE LOWER(name) = LOWER(?)", arrayOf(name))
                    if (id in expCatIds) {
                        mappedExpCatId[id] = id; skip++; continue
                    }
                    if (existingByName != null) {
                        mappedExpCatId[id] = existingByName; skip++; continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("name", name)
                        put("isSystem", c.lng("isSystem"))
                    }
                    listOfTable("expense_categories").add(id to cv)
                    expCatIds.add(id); mappedExpCatId[id] = id; imp++
                }
            }
            summaries.add(MigrationEntitySummary("expense_categories", total, imp, skip, 0))
        }

        // 8. Purchase orders (legacy single-item -> clean header + 1 child item)
        val poIds = queryStringSet(destDb, "SELECT id FROM purchase_orders")
        if ("purchase_orders" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM purchase_orders", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val supId = c.str("supplierId")
                    val prodId = c.str("productId")
                    if (id in poIds) { skip++; continue }
                    if (supId !in supIds || prodId !in prodIds) {
                        flag++
                        issues.add(MigrationIssue("purchase_orders", id, MigrationIssueSeverity.FLAGGED, "Missing supplier or product ref"))
                        continue
                    }
                    val totalMinor = c.lng("totalMinor")
                    val paidMinor = c.lng("paidMinor")
                    val dueMinor = c.lng("payableMinor")
                    val status = when {
                        dueMinor <= 0L -> "PAID"
                        paidMinor > 0L -> "PARTIAL"
                        else -> "UNPAID"
                    }
                    val qtyMilli = c.lng("qtyMilli")
                    val headerCv = ContentValues().apply {
                        put("id", id)
                        put("poNumber", "LEG-PO-${id.take(8).uppercase()}")
                        put("clientRequestId", c.str("clientRequestId"))
                        put("supplierId", supId)
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("totalMinor", totalMinor)
                        put("paidMinor", paidMinor)
                        put("dueMinor", dueMinor)
                        put("status", status)
                        put("note", c.str("note"))
                        put("purchasedAtEpochMs", c.lng("purchasedAtEpochMs"))
                    }
                    val itemCv = ContentValues().apply {
                        put("id", "leg-poi-$id")
                        put("purchaseOrderId", id)
                        put("productId", prodId)
                        put("unitName", prodBaseUnit[prodId] ?: "pcs")
                        put("factorMilli", 1_000L)
                        put("qtyMilli", qtyMilli)
                        put("baseQtyMilli", qtyMilli)
                        put("unitCostMinor", c.lng("unitCostMinor"))
                        put("lineTotalMinor", totalMinor)
                    }
                    listOfTable("purchase_orders").add(id to headerCv)
                    listOfTable("purchase_order_items").add("leg-poi-$id" to itemCv)
                    poIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("purchase_orders", total, imp, skip, flag))
        }

        // 9. Stock movements
        val movIds = queryStringSet(destDb, "SELECT id FROM stock_movements")
        if ("stock_movements" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM stock_movements", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val pid = c.str("productId")
                    if (id in movIds) { skip++; continue }
                    if (pid !in prodIds) {
                        flag++
                        issues.add(MigrationIssue("stock_movements", id, MigrationIssueSeverity.FLAGGED, "Missing product ref: $pid"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("productId", pid)
                        put("movementType", c.str("movementType"))
                        put("qtyDeltaMilli", c.lng("qtyDeltaMilli"))
                        put("unitCostSnapshotMinor", c.lng("unitCostSnapshotMinor"))
                        put("referenceType", c.str("referenceType"))
                        putNullableString("referenceId", c.optStr("referenceId"))
                        put("reason", c.str("reason"))
                        put("clientRequestId", c.str("clientRequestId"))
                        put("createdAtEpochMs", c.lng("createdAtEpochMs"))
                    }
                    listOfTable("stock_movements").add(id to cv)
                    movIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("stock_movements", total, imp, skip, flag))
        }

        // 10. Sales & Sale line items
        val saleIds = queryStringSet(destDb, "SELECT id FROM sales")
        if ("sales" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM sales", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    if (id in saleIds) { skip++; continue }
                    val rawCust = c.optStr("customerId")?.takeIf { it.isNotBlank() }
                    val targetCust = rawCust?.takeIf { it in custIds }
                    if (rawCust != null && targetCust == null) {
                        flag++
                        issues.add(MigrationIssue("sales", id, MigrationIssueSeverity.FLAGGED, "Customer ref missing ($rawCust); preserved name snapshot"))
                    }
                    val rawStatus = c.str("status")
                    val mappedStatus = if (rawStatus == "PARTIALLY_REFUNDED") "PARTIAL_REFUND" else rawStatus
                    val paidMinor = c.lng("paidMinor")
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("receiptNo", c.str("receiptNo"))
                        put("clientRequestId", c.str("clientRequestId"))
                        putNullableString("customerId", targetCust)
                        putNullableString("customerNameSnapshot", c.optStr("customerNameSnapshot"))
                        put("priceTier", c.str("priceTier"))
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("subtotalMinor", c.lng("subtotalMinor"))
                        put("orderDiscountMinor", c.lng("orderDiscountMinor"))
                        put("taxRateBps", c.lng("taxRateBps"))
                        put("taxInclusive", c.lng("taxInclusive"))
                        put("taxMinor", c.lng("taxMinor"))
                        put("totalMinor", c.lng("totalMinor"))
                        put("cashTenderedMinor", paidMinor)
                        put("changeMinor", 0L)
                        put("paidMinor", paidMinor)
                        put("dueMinor", c.lng("dueMinor"))
                        put("creditReducedByRefundMinor", 0L)
                        put("totalCogsSnapshotMinor", c.lng("totalCostSnapshotMinor"))
                        put("status", mappedStatus)
                        put("note", c.str("note"))
                        put("soldAtEpochMs", c.lng("soldAtEpochMs"))
                    }
                    listOfTable("sales").add(id to cv)
                    saleIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("sales", total, imp, skip, flag))
        }

        val saleLineIds = queryStringSet(destDb, "SELECT id FROM sale_line_items")
        if ("sale_items" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM sale_items", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val saleId = c.str("saleId")
                    val prodId = c.str("productId")
                    if (id in saleLineIds) { skip++; continue }
                    if (saleId !in saleIds || prodId !in prodIds) {
                        flag++
                        issues.add(MigrationIssue("sale_items", id, MigrationIssueSeverity.FLAGGED, "Missing sale or product ref"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("saleId", saleId)
                        put("productId", prodId)
                        put("nameSnapshot", c.str("productNameSnapshot"))
                        put("codeSnapshot", c.str("productCodeSnapshot"))
                        put("unitSnapshot", c.str("unitNameSnapshot"))
                        put("factorMilli", c.lng("conversionFactorMilli"))
                        put("qtyMilli", c.lng("qtyMilli"))
                        put("baseQtyMilli", c.lng("baseQtyMilli"))
                        put("refundedBaseQtyMilli", c.lng("refundedBaseQtyMilli"))
                        put("refundedAmountMinor", 0L)
                        put("unitPriceSnapshotMinor", c.lng("unitPriceSnapshotMinor"))
                        put("unitCostSnapshotMinor", c.lng("unitCostSnapshotMinor"))
                        put("lineDiscountMinor", c.lng("lineDiscountMinor"))
                        put("allocatedOrderDiscountMinor", 0L)
                        put("lineTaxMinor", 0L)
                        put("lineTotalMinor", c.lng("lineTotalMinor"))
                        put("lineCogsSnapshotMinor", c.lng("lineCogsSnapshotMinor"))
                        put("priceTier", c.str("priceTier"))
                    }
                    listOfTable("sale_line_items").add(id to cv)
                    saleLineIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("sale_items", total, imp, skip, flag))
        }

        // 11. Refunds & Refund items
        val refundIds = queryStringSet(destDb, "SELECT id FROM refunds")
        if ("refunds" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM refunds", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val saleId = c.str("saleId")
                    if (id in refundIds) { skip++; continue }
                    if (saleId !in saleIds) {
                        flag++
                        issues.add(MigrationIssue("refunds", id, MigrationIssueSeverity.FLAGGED, "Missing sale ref: $saleId"))
                        continue
                    }
                    val rawAcct = c.optStr("refundAccountId")?.takeIf { it.isNotBlank() }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("refundNo", c.str("refundNo"))
                        put("clientRequestId", c.str("clientRequestId"))
                        put("saleId", saleId)
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("refundTotalMinor", c.lng("refundTotalMinor"))
                        put("cashRefundedMinor", c.lng("cashRefundedMinor"))
                        put("creditReducedMinor", c.lng("creditReducedMinor"))
                        put("taxReversedMinor", 0L)
                        put("cogsReversalMinor", c.lng("costReversalMinor"))
                        putNullableString("refundAccountId", rawAcct?.takeIf { it in acctIds })
                        put("restockItems", c.lng("restockItems"))
                        put("reason", c.str("reason"))
                        put("refundedAtEpochMs", c.lng("refundedAtEpochMs"))
                    }
                    listOfTable("refunds").add(id to cv)
                    refundIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("refunds", total, imp, skip, flag))
        }

        val refundItemIds = queryStringSet(destDb, "SELECT id FROM refund_items")
        if ("refund_items" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM refund_items", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val refundId = c.str("refundId")
                    val saleItemId = c.str("saleItemId")
                    if (id in refundItemIds) { skip++; continue }
                    if (refundId !in refundIds || saleItemId !in saleLineIds) {
                        flag++
                        issues.add(MigrationIssue("refund_items", id, MigrationIssueSeverity.FLAGGED, "Missing refund or sale line ref"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("refundId", refundId)
                        put("saleItemId", saleItemId)
                        put("productId", c.str("productId"))
                        put("qtyBaseMilli", c.lng("qtyBaseMilli"))
                        put("refundAmountMinor", c.lng("refundAmountMinor"))
                        put("costReversalMinor", c.lng("costReversalMinor"))
                        put("restocked", c.lng("restocked"))
                    }
                    listOfTable("refund_items").add(id to cv)
                    refundItemIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("refund_items", total, imp, skip, flag))
        }

        // 12. Operating expenses -> expenses
        val expIds = queryStringSet(destDb, "SELECT id FROM expenses")
        if ("operating_expenses" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM operating_expenses", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    if (id in expIds) { skip++; continue }
                    val catId = mappedExpCatId[c.str("categoryId")] ?: c.str("categoryId").takeIf { it in expCatIds }
                    val acctId = c.str("accountId").takeIf { it in acctIds }
                    if (catId == null || acctId == null) {
                        flag++
                        issues.add(MigrationIssue("operating_expenses", id, MigrationIssueSeverity.FLAGGED, "Missing category or account ref"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("clientRequestId", c.str("clientRequestId"))
                        put("categoryId", catId)
                        put("accountId", acctId)
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("title", c.str("title"))
                        put("amountMinor", c.lng("amountMinor"))
                        put("note", c.str("note"))
                        put("expenseAtEpochMs", c.lng("expenseAtEpochMs"))
                    }
                    listOfTable("expenses").add(id to cv)
                    expIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("operating_expenses", total, imp, skip, flag))
        }

        // 13. Account transactions (REFUND_OUT -> REFUND_PAYOUT)
        val txnIds = queryStringSet(destDb, "SELECT id FROM account_txns")
        if ("account_txns" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM account_txns", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val acctId = c.str("accountId")
                    if (id in txnIds) { skip++; continue }
                    if (acctId !in acctIds) {
                        flag++
                        issues.add(MigrationIssue("account_txns", id, MigrationIssueSeverity.FLAGGED, "Missing account ref: $acctId"))
                        continue
                    }
                    val rawType = c.str("txnType")
                    val mappedType = if (rawType == "REFUND_OUT") "REFUND_PAYOUT" else rawType
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("clientRequestId", c.str("clientRequestId"))
                        put("accountId", acctId)
                        put("txnType", mappedType)
                        put("direction", c.str("direction"))
                        put("amountMinor", c.lng("amountMinor"))
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        putNullableString("transferGroupId", c.optStr("transferGroupId"))
                        put("affectsOperatingExpense", c.lng("affectsOperatingExpense"))
                        put("referenceType", c.str("referenceType"))
                        putNullableString("referenceId", c.optStr("referenceId"))
                        put("description", c.str("description"))
                        put("occurredAtEpochMs", c.lng("occurredAtEpochMs"))
                    }
                    listOfTable("account_txns").add(id to cv)
                    txnIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("account_txns", total, imp, skip, flag))
        }

        // 14. Sale payments & customer payments -> payments + allocations
        val payIds = queryStringSet(destDb, "SELECT id FROM payments")
        if ("sale_payments" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM sale_payments", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = "leg-sp-${c.str("id")}"
                    val saleId = c.str("saleId")
                    val acctId = c.str("accountId")
                    if (id in payIds) { skip++; continue }
                    if (saleId !in saleIds || acctId !in acctIds) {
                        flag++
                        issues.add(MigrationIssue("sale_payments", c.str("id"), MigrationIssueSeverity.FLAGGED, "Missing sale or account ref"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("clientRequestId", id)
                        put("purpose", "SALE")
                        put("accountId", acctId)
                        put("direction", "IN")
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("amountMinor", c.lng("amountMinor"))
                        put("saleId", saleId)
                        putNull("customerId")
                        putNull("supplierId")
                        putNull("refundId")
                        put("note", "Migrated legacy sale payment")
                        put("paidAtEpochMs", c.lng("paidAtEpochMs"))
                    }
                    listOfTable("payments").add(id to cv)
                    payIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("sale_payments", total, imp, skip, flag))
        }

        if ("customer_payments" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM customer_payments", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val rawId = c.str("id")
                    val custId = c.str("customerId")
                    val acctId = c.str("accountId")
                    val saleId = c.optStr("saleId")?.takeIf { it.isNotBlank() && it in saleIds }
                    if (rawId in payIds) { skip++; continue }
                    if (custId !in custIds || acctId !in acctIds) {
                        flag++
                        issues.add(MigrationIssue("customer_payments", rawId, MigrationIssueSeverity.FLAGGED, "Missing customer or account ref"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", rawId)
                        put("clientRequestId", c.str("clientRequestId"))
                        put("purpose", "CUSTOMER_CREDIT")
                        put("accountId", acctId)
                        put("direction", "IN")
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("amountMinor", c.lng("amountMinor"))
                        putNullableString("saleId", saleId)
                        put("customerId", custId)
                        putNull("supplierId")
                        putNull("refundId")
                        put("note", c.str("note"))
                        put("paidAtEpochMs", c.lng("paidAtEpochMs"))
                    }
                    listOfTable("payments").add(rawId to cv)
                    if (saleId != null) {
                        val allocId = "leg-cpa-$rawId"
                        val allocCv = ContentValues().apply {
                            put("id", allocId)
                            put("paymentId", rawId)
                            put("saleId", saleId)
                            put("allocatedMinor", c.lng("amountMinor"))
                        }
                        listOfTable("customer_payment_allocations").add(allocId to allocCv)
                    } else {
                        issues.add(MigrationIssue("customer_payments", rawId, MigrationIssueSeverity.FLAGGED, "No saleId linked; imported payment without invoice allocation"))
                        flag++
                    }
                    payIds.add(rawId); imp++
                }
            }
            summaries.add(MigrationEntitySummary("customer_payments", total, imp, skip, flag))
        }

        // 15. Audit sessions & items
        val auditIds = queryStringSet(destDb, "SELECT id FROM audit_sessions")
        if ("audit_sessions" in existingTables) {
            var total = 0; var imp = 0; var skip = 0
            legacyDb.rawQuery("SELECT * FROM audit_sessions", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    if (id in auditIds) { skip++; continue }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("title", c.str("title"))
                        put("note", c.str("note"))
                        put("checkedCount", c.lng("totalItemsChecked"))
                        put("totalVarianceMilli", c.lng("totalVarianceMilli"))
                        put("auditedAtEpochMs", c.lng("auditedAtEpochMs"))
                    }
                    listOfTable("audit_sessions").add(id to cv)
                    auditIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("audit_sessions", total, imp, skip, 0))
        }

        val auditItemIds = queryStringSet(destDb, "SELECT id FROM audit_items")
        if ("audit_items" in existingTables) {
            var total = 0; var imp = 0; var skip = 0; var flag = 0
            legacyDb.rawQuery("SELECT * FROM audit_items", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    val sessionId = c.str("sessionId")
                    val prodId = c.str("productId")
                    if (id in auditItemIds) { skip++; continue }
                    if (sessionId !in auditIds || prodId !in prodIds) {
                        flag++
                        issues.add(MigrationIssue("audit_items", id, MigrationIssueSeverity.FLAGGED, "Missing audit session or product ref"))
                        continue
                    }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("sessionId", sessionId)
                        put("productId", prodId)
                        put("systemQtyMilli", c.lng("systemQtyMilli"))
                        put("countedQtyMilli", c.lng("countedQtyMilli"))
                        put("varianceQtyMilli", c.lng("varianceQtyMilli"))
                        put("reason", c.str("reason"))
                    }
                    listOfTable("audit_items").add(id to cv)
                    auditItemIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("audit_items", total, imp, skip, flag))
        }

        // 16. Daily closings
        val closingIds = queryStringSet(destDb, "SELECT id FROM daily_closings")
        if ("daily_closings" in existingTables) {
            var total = 0; var imp = 0; var skip = 0
            legacyDb.rawQuery("SELECT * FROM daily_closings", null).use { c ->
                while (c.moveToNext()) {
                    total++
                    val id = c.str("id")
                    if (id in closingIds) { skip++; continue }
                    val cv = ContentValues().apply {
                        put("id", id)
                        put("zReportNo", c.str("zReportNo"))
                        put("timezoneId", DEFAULT_TIMEZONE_ID)
                        put("periodStartEpochMs", c.lng("periodStartEpochMs"))
                        put("periodEndEpochMs", c.lng("periodEndEpochMs"))
                        put("currencyCode", DEFAULT_CURRENCY_CODE)
                        put("totalSalesMinor", c.lng("totalSalesMinor"))
                        put("refundsMinor", c.lng("refundsMinor"))
                        put("netSalesMinor", c.lng("netSalesMinor"))
                        put("cogsMinor", c.lng("cogsMinor"))
                        put("grossProfitMinor", c.lng("grossProfitMinor"))
                        put("operatingExpensesMinor", c.lng("operatingExpensesMinor"))
                        put("otherIncomeMinor", 0L)
                        put("shrinkageMinor", 0L)
                        put("netProfitMinor", c.lng("netProfitMinor"))
                        put("expectedCashMinor", c.lng("expectedCashMinor"))
                        put("countedCashMinor", c.lng("countedCashMinor"))
                        put("varianceMinor", c.lng("varianceMinor"))
                        put("salesCount", c.lng("salesCount"))
                        put("refundCount", c.lng("refundCount"))
                        put("varianceNote", c.str("varianceNote"))
                        put("snapshotJson", c.str("snapshotJson"))
                        put("closedAtEpochMs", c.lng("closedAtEpochMs"))
                    }
                    listOfTable("daily_closings").add(id to cv)
                    closingIds.add(id); imp++
                }
            }
            summaries.add(MigrationEntitySummary("daily_closings", total, imp, skip, 0))
        }

        // 17. Document sequences
        if ("document_sequences" in existingTables) {
            legacyDb.rawQuery("SELECT sequenceKey, nextNumber FROM document_sequences", null).use { c ->
                while (c.moveToNext()) {
                    seqUpdates[c.getString(0)] = c.getLong(1)
                }
            }
        }

        return MigrationPlan(summaries, issues, inserts, acctUpdates, seqUpdates)
    }

    private suspend fun readLegacyPreferencesSnapshot(): Map<String, Any?>? {
        val file = legacyPrefsFile
        if (!file.isFile) return null
        val store = PreferenceDataStoreFactory.create(produceFile = { file })
        val prefs = store.data.first()
        return mapOf(
            "language_tag" to prefs[stringPreferencesKey("language_tag")],
            "theme_mode" to prefs[stringPreferencesKey("theme_mode")],
            "accent_preset" to prefs[stringPreferencesKey("accent_preset")],
            "sound_enabled" to prefs[booleanPreferencesKey("sound_enabled")],
            "business_name" to prefs[stringPreferencesKey("business_name")],
            "business_description" to prefs[stringPreferencesKey("business_description")],
            "business_phone" to prefs[stringPreferencesKey("business_phone")],
            "business_address" to prefs[stringPreferencesKey("business_address")],
            "receipt_footer" to prefs[stringPreferencesKey("receipt_footer")],
            "tax_enabled" to prefs[booleanPreferencesKey("tax_enabled")],
            "tax_rate_bps" to prefs[longPreferencesKey("tax_rate_bps")],
            "tax_inclusive" to prefs[booleanPreferencesKey("tax_inclusive")],
            "default_price_tier" to prefs[stringPreferencesKey("default_price_tier")],
            "printer_name" to prefs[stringPreferencesKey("printer_name")],
            "printer_address" to prefs[stringPreferencesKey("printer_address")],
            "printer_paper_width_mm" to prefs[intPreferencesKey("printer_paper_width_mm")],
            "auto_print_receipt" to prefs[booleanPreferencesKey("auto_print_receipt")]
        )
    }

    private suspend fun readLegacyPrefsSummary(): String = try {
        val snap = readLegacyPreferencesSnapshot() ?: return "No legacy preferences found"
        val biz = snap["business_name"] as? String ?: "(default)"
        val lang = snap["language_tag"] as? String ?: "my"
        "Business: $biz • Lang: $lang"
    } catch (_: Exception) {
        "Legacy preferences unreadable"
    }

    private suspend fun migrateLegacyPreferencesSafely(): Boolean = try {
        val snap = readLegacyPreferencesSnapshot() ?: return false
        (snap["language_tag"] as? String)?.let { settingsStore.setLanguage(it) }
        val theme = runCatching { ThemeMode.valueOf((snap["theme_mode"] as? String) ?: "SYSTEM") }
            .getOrDefault(ThemeMode.SYSTEM)
        val accent = runCatching { AccentTheme.valueOf((snap["accent_preset"] as? String) ?: "GOLD") }
            .getOrDefault(AccentTheme.GOLD)
        settingsStore.setTheme(theme, accent)
        (snap["sound_enabled"] as? Boolean)?.let { settingsStore.setSoundEnabled(it) }
        val bizName = (snap["business_name"] as? String)?.trim()
        if (!bizName.isNullOrEmpty()) {
            settingsStore.updateBusinessProfile(
                name = bizName,
                description = (snap["business_description"] as? String).orEmpty(),
                phone = (snap["business_phone"] as? String).orEmpty(),
                address = (snap["business_address"] as? String).orEmpty(),
                footer = (snap["receipt_footer"] as? String).orEmpty()
            )
        }
        val taxOn = snap["tax_enabled"] as? Boolean ?: false
        val taxBps = snap["tax_rate_bps"] as? Long ?: 0L
        val taxIncl = snap["tax_inclusive"] as? Boolean ?: false
        settingsStore.setTaxPolicy(taxOn, taxBps, taxIncl)
        val tier = runCatching { PriceTier.valueOf((snap["default_price_tier"] as? String) ?: "RETAIL") }
            .getOrDefault(PriceTier.RETAIL)
        settingsStore.setDefaultPriceTier(tier)
        val prnName = (snap["printer_name"] as? String).orEmpty()
        val prnAddr = (snap["printer_address"] as? String).orEmpty()
        if (prnName.isNotBlank() || prnAddr.isNotBlank()) {
            settingsStore.setPrinter(
                name = prnName,
                mac = prnAddr,
                paperWidthMm = snap["printer_paper_width_mm"] as? Int ?: 58,
                autoPrint = snap["auto_print_receipt"] as? Boolean ?: false
            )
        }
        true
    } catch (_: Exception) {
        false
    }

    private suspend fun isMigrationMarkerSet(): Boolean =
        destDb.closingAndMetaDao().getMeta(META_LEGACY_MIGRATED_SHA) != null

    private fun queryExistingTables(db: SQLiteDatabase): Set<String> {
        val tables = HashSet<String>()
        db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).use { c ->
            while (c.moveToNext()) tables.add(c.getString(0))
        }
        return tables
    }

    private fun queryStringSet(db: androidx.sqlite.db.SupportSQLiteDatabase, sql: String): MutableSet<String> {
        val set = HashSet<String>()
        db.query(sql).use { c ->
            while (c.moveToNext()) {
                if (!c.isNull(0)) set.add(c.getString(0))
            }
        }
        return set
    }

    private fun queryString(db: androidx.sqlite.db.SupportSQLiteDatabase, sql: String, args: Array<String>): String? {
        db.query(sql, args).use { c ->
            return if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }

    private fun queryLong(db: androidx.sqlite.db.SupportSQLiteDatabase, sql: String, args: Array<String>): Long {
        db.query(sql, args).use { c ->
            return if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else 0L
        }
    }

    private fun queryMeta(db: androidx.sqlite.db.SupportSQLiteDatabase, key: String): String? =
        queryString(db, "SELECT metaValue FROM schema_meta WHERE metaKey = ?", arrayOf(key))

    private fun sha256File(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(8192)
            var n = input.read(buf)
            while (n != -1) {
                md.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun Cursor.str(col: String): String {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getString(idx) else ""
    }

    private fun Cursor.optStr(col: String): String? {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getString(idx) else null
    }

    private fun Cursor.lng(col: String): Long {
        val idx = getColumnIndex(col)
        return if (idx >= 0 && !isNull(idx)) getLong(idx) else 0L
    }

    private fun ContentValues.putNullableString(key: String, value: String?) {
        if (value == null) putNull(key) else put(key, value)
    }

    private data class LegacyAcctUpdate(
        val openingMinor: Long,
        val currentMinor: Long,
        val accountNumber: String
    )

    private data class MigrationPlan(
        val summaries: List<MigrationEntitySummary>,
        val issues: List<MigrationIssue>,
        val insertsByTable: Map<String, List<Pair<String, ContentValues>>>,
        val accountBalanceUpdates: Map<String, LegacyAcctUpdate>,
        val sequenceMaxUpdates: Map<String, Long>
    )

    companion object {
        const val LEGACY_DB_NAME = "nexora_pos.db"
        const val LEGACY_PREFS_NAME = "nexora_preferences"
        const val META_LEGACY_MIGRATED_SHA = "legacy_migration_v1_sha256"
        const val META_LEGACY_PREFS_MIGRATED_SHA = "legacy_preferences_migrated_v1_sha256"
        const val META_LEGACY_MIGRATED_AT = "legacy_migration_v1_at_epoch_ms"
    }
}
