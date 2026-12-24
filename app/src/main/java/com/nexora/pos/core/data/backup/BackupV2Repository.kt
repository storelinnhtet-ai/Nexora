package com.nexora.pos.core.data.backup

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.nexora.pos.core.common.BackupFailureReason
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.datastore.AccentTheme
import com.nexora.pos.core.datastore.CurrencyDisplayStyle
import com.nexora.pos.core.datastore.DateDisplayFormat
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.datastore.PrinterRenderMode
import com.nexora.pos.core.datastore.SettingsStore
import com.nexora.pos.core.datastore.ThemeMode
import com.nexora.pos.core.datastore.TimeDisplayFormat
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.DEFAULT_MINOR_SCALE
import com.nexora.pos.core.domain.model.PriceTier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class BackupV2Manifest(
    val formatVersion: Int = FORMAT_VERSION_V2,
    val dbSchemaVersion: Int = NexoraDatabase.SCHEMA_VERSION,
    val schemaIdentityHash: String = EXPECTED_SCHEMA_IDENTITY_HASH,
    val currencyCode: String = DEFAULT_CURRENCY_CODE,
    val minorUnitScale: Int = DEFAULT_MINOR_SCALE,
    val createdAtEpochMs: Long,
    val dataSha256: String,
    val settingsSha256: String,
    val tableCounts: Map<String, Int>,
    val imageChecksums: Map<String, String>
) {
    companion object {
        const val FORMAT_VERSION_V2 = 2
        const val EXPECTED_SCHEMA_IDENTITY_HASH = "fc16e957fbabe232b9a861ec4360c93c"
    }
}

data class BackupRestorePreview(
    val sourceFormatVersion: Int,
    val createdAtEpochMs: Long,
    val tableCounts: Map<String, Int>,
    val imageCount: Int,
    val hasSettings: Boolean,
    val warnings: List<String>
)

data class BackupRestoreSummary(
    val sourceFormatVersion: Int,
    val totalRowsRestored: Int,
    val tableCounts: Map<String, Int>,
    val imagesRestored: Int,
    val settingsRestored: Boolean,
    val warnings: List<String>
)

/**
 * Offline Backup V2 (.zip) export & restore + Backup V1 (.json) backward-compatibility repository.
 *
 * Safeguards:
 * - Zero Room Schema v1 modifications (uses parameterized raw SQLite access against the live tables).
 * - Never includes secrets, credentials, signing keys, or external tokens.
 * - Strict ZIP-slip / path-traversal guard + zip-bomb byte/entry limits.
 * - Full SHA-256 verification of data.json, settings.json, and every bundled image BEFORE any DB write.
 * - Complete single-transaction atomic restore with foreign_keys = ON; any failure rolls back cleanly
 *   leaving zero partially restored business data.
 * - Images are committed strictly after the DB transaction succeeds.
 */
class BackupV2Repository(
    private val context: Context,
    private val db: NexoraDatabase,
    private val settingsStore: SettingsStore,
    private val clock: Clock,
    private val imagesRootDir: File = File(context.filesDir, "nexora_images")
) {
    suspend fun exportBackupV2(targetUri: Uri): NexoraResult<BackupV2Manifest> =
        withContext(Dispatchers.IO) {
            try {
                val os = context.contentResolver.openOutputStream(targetUri)
                    ?: return@withContext NexoraResult.Failure(
                        NexoraError.BackupValidationError(BackupFailureReason.IO_ERROR, "Cannot open backup destination")
                    )
                os.use { exportBackupV2ToStream(it) }
            } catch (e: Exception) {
                NexoraResult.Failure(
                    NexoraError.BackupValidationError(BackupFailureReason.IO_ERROR, e.message ?: "Export failed")
                )
            }
        }

    suspend fun exportBackupV2ToStream(outputStream: OutputStream): NexoraResult<BackupV2Manifest> =
        withContext(Dispatchers.IO) {
            try {
                val sqliteDb = db.openHelper.readableDatabase
                val tablesObj = JSONObject()
                val counts = LinkedHashMap<String, Int>(TABLES_PARENT_FIRST.size)

                for (table in TABLES_PARENT_FIRST) {
                    val rows = dumpTable(sqliteDb, table)
                    tablesObj.put(table, rows)
                    counts[table] = rows.length()
                }

                val dataBytes = JSONObject()
                    .put("formatVersion", BackupV2Manifest.FORMAT_VERSION_V2)
                    .put("dbSchemaVersion", NexoraDatabase.SCHEMA_VERSION)
                    .put("currencyCode", DEFAULT_CURRENCY_CODE)
                    .put("minorUnitScale", DEFAULT_MINOR_SCALE)
                    .put("tables", tablesObj)
                    .toString()
                    .toByteArray(Charsets.UTF_8)
                val dataSha = sha256Hex(dataBytes)

                val currentSettings = settingsStore.settingsFlow.first()
                val settingsBytes = encodeSettingsJson(currentSettings).toString().toByteArray(Charsets.UTF_8)
                val settingsSha = sha256Hex(settingsBytes)

                // Collect referenced images safely inside imagesRootDir
                val imageRefs = collectReferencedImagePaths(tablesObj)
                val resolvedImages = LinkedHashMap<String, File>()
                val imageChecksums = LinkedHashMap<String, String>()
                val canonicalImgRoot = imagesRootDir.canonicalFile
                for (rel in imageRefs) {
                    val safeRel = sanitizeRelativePath(rel) ?: continue
                    val candidate = File(canonicalImgRoot, safeRel).canonicalFile
                    if (candidate.isFile && candidate.path.startsWith(canonicalImgRoot.path + File.separator)) {
                        resolvedImages[safeRel] = candidate
                        imageChecksums[safeRel] = sha256Hex(candidate.readBytes())
                    }
                }

                val manifest = BackupV2Manifest(
                    createdAtEpochMs = clock.nowEpochMs(),
                    dataSha256 = dataSha,
                    settingsSha256 = settingsSha,
                    tableCounts = counts,
                    imageChecksums = imageChecksums
                )
                val manifestBytes = encodeManifestJson(manifest).toString().toByteArray(Charsets.UTF_8)

                ZipOutputStream(BufferedOutputStream(outputStream)).use { zos ->
                    writeZipEntry(zos, "manifest.json", manifestBytes)
                    writeZipEntry(zos, "data.json", dataBytes)
                    writeZipEntry(zos, "settings.json", settingsBytes)
                    for ((rel, file) in resolvedImages) {
                        zos.putNextEntry(ZipEntry("images/$rel"))
                        FileInputStream(file).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }

                NexoraResult.Success(manifest)
            } catch (e: Exception) {
                NexoraResult.Failure(
                    NexoraError.BackupValidationError(BackupFailureReason.IO_ERROR, e.message ?: "Export failed")
                )
            }
        }

    suspend fun inspectBackup(sourceUri: Uri): NexoraResult<BackupRestorePreview> =
        withContext(Dispatchers.IO) {
            try {
                val input = context.contentResolver.openInputStream(sourceUri)
                    ?: return@withContext NexoraResult.Failure(
                        NexoraError.BackupValidationError(BackupFailureReason.IO_ERROR, "Cannot read backup file")
                    )
                val bytes = input.use { readLimitedBytes(it, MAX_ARCHIVE_BYTES) }
                inspectBackupBytes(bytes)
            } catch (b: BackupValidationSignal) {
                NexoraResult.Failure(NexoraError.BackupValidationError(b.reason, b.detail))
            } catch (e: Exception) {
                NexoraResult.Failure(
                    NexoraError.BackupValidationError(BackupFailureReason.CORRUPT_ARCHIVE, e.message ?: "Invalid backup")
                )
            }
        }

    suspend fun inspectBackupBytes(rawBytes: ByteArray): NexoraResult<BackupRestorePreview> =
        withContext(Dispatchers.IO) {
            val stagingDir = File(context.cacheDir, "bk_inspect_${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val parsed = parseAndValidateArchive(rawBytes, stagingDir)
                val counts = LinkedHashMap<String, Int>()
                for (table in TABLES_PARENT_FIRST) {
                    counts[table] = parsed.tables.optJSONArray(table)?.length() ?: 0
                }
                NexoraResult.Success(
                    BackupRestorePreview(
                        sourceFormatVersion = parsed.sourceFormatVersion,
                        createdAtEpochMs = parsed.createdAtEpochMs,
                        tableCounts = counts,
                        imageCount = parsed.stagedImages.size,
                        hasSettings = parsed.settingsJson != null,
                        warnings = parsed.warnings
                    )
                )
            } catch (b: BackupValidationSignal) {
                NexoraResult.Failure(NexoraError.BackupValidationError(b.reason, b.detail))
            } catch (e: Exception) {
                NexoraResult.Failure(
                    NexoraError.BackupValidationError(BackupFailureReason.CORRUPT_ARCHIVE, e.message ?: "Invalid backup")
                )
            } finally {
                stagingDir.deleteRecursively()
            }
        }

    suspend fun restoreBackup(sourceUri: Uri): NexoraResult<BackupRestoreSummary> =
        withContext(Dispatchers.IO) {
            try {
                val input = context.contentResolver.openInputStream(sourceUri)
                    ?: return@withContext NexoraResult.Failure(
                        NexoraError.BackupValidationError(BackupFailureReason.IO_ERROR, "Cannot read backup file")
                    )
                val bytes = input.use { readLimitedBytes(it, MAX_ARCHIVE_BYTES) }
                restoreBackupFromBytes(bytes)
            } catch (b: BackupValidationSignal) {
                NexoraResult.Failure(NexoraError.BackupValidationError(b.reason, b.detail))
            } catch (e: Exception) {
                NexoraResult.Failure(
                    NexoraError.BackupValidationError(BackupFailureReason.IO_ERROR, e.message ?: "Restore failed")
                )
            }
        }

    suspend fun restoreBackupFromBytes(
        rawBytes: ByteArray,
        beforeCommitHookForTest: (suspend (SupportSQLiteDatabase) -> Unit)? = null
    ): NexoraResult<BackupRestoreSummary> = withContext(Dispatchers.IO) {
        val stagingDir = File(context.cacheDir, "bk_restore_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val parsed = parseAndValidateArchive(rawBytes, stagingDir)
            val counts = LinkedHashMap<String, Int>()
            var totalRows = 0

            // Single atomic Room transaction: any error rolls back all deletions & inserts!
            db.withTransaction {
                val sqliteDb = db.openHelper.writableDatabase
                sqliteDb.execSQL("PRAGMA foreign_keys = ON;")

                // Delete children first to respect RESTRICT foreign keys
                for (table in TABLES_PARENT_FIRST.asReversed()) {
                    sqliteDb.execSQL("DELETE FROM `$table`")
                }

                // Insert parents first
                for (table in TABLES_PARENT_FIRST) {
                    val arr = parsed.tables.optJSONArray(table) ?: JSONArray()
                    val allowedCols = getTableColumns(sqliteDb, table)
                    for (i in 0 until arr.length()) {
                        val rowObj = arr.optJSONObject(i)
                            ?: throw BackupValidationSignal(
                                BackupFailureReason.CORRUPT_ARCHIVE,
                                "Invalid row at $table[$i]"
                            )
                        val cv = jsonObjectToContentValues(rowObj, allowedCols)
                        val rowId = sqliteDb.insert(table, android.database.sqlite.SQLiteDatabase.CONFLICT_ABORT, cv)
                        if (rowId == -1L) {
                            throw BackupValidationSignal(
                                BackupFailureReason.CORRUPT_ARCHIVE,
                                "Failed inserting row into $table[$i]"
                            )
                        }
                    }
                    counts[table] = arr.length()
                    totalRows += arr.length()
                }

                // Ensure structural defaults if a V1 backup lacked them
                if ((counts["financial_accounts"] ?: 0) == 0 || (counts["expense_categories"] ?: 0) == 0) {
                    NexoraDatabase.installPartialIndexesAndSeed(sqliteDb, clock.nowEpochMs())
                }

                // Ensure active barcode partial unique index exists
                sqliteDb.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS idx_products_barcode_active " +
                        "ON products(barcode) WHERE barcode IS NOT NULL AND isDeleted = 0"
                )

                beforeCommitHookForTest?.invoke(sqliteDb)
            }

            // Commit images strictly AFTER the DB transaction succeeded
            var imagesRestored = 0
            if (parsed.stagedImages.isNotEmpty()) {
                val imgRoot = imagesRootDir.apply { mkdirs() }.canonicalFile
                for ((rel, file) in parsed.stagedImages) {
                    val safeRel = sanitizeRelativePath(rel) ?: continue
                    val dest = File(imgRoot, safeRel).canonicalFile
                    if (dest.path.startsWith(imgRoot.path + File.separator)) {
                        dest.parentFile?.mkdirs()
                        file.copyTo(dest, overwrite = true)
                        imagesRestored++
                    }
                }
            }

            var settingsRestored = false
            parsed.settingsJson?.let { sObj ->
                applySettingsJson(sObj)
                settingsRestored = true
            }

            NexoraResult.Success(
                BackupRestoreSummary(
                    sourceFormatVersion = parsed.sourceFormatVersion,
                    totalRowsRestored = totalRows,
                    tableCounts = counts,
                    imagesRestored = imagesRestored,
                    settingsRestored = settingsRestored,
                    warnings = parsed.warnings
                )
            )
        } catch (b: BackupValidationSignal) {
            NexoraResult.Failure(NexoraError.BackupValidationError(b.reason, b.detail))
        } catch (e: Exception) {
            NexoraResult.Failure(
                NexoraError.BackupValidationError(BackupFailureReason.CORRUPT_ARCHIVE, e.message ?: "Restore failed and was rolled back")
            )
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private fun parseAndValidateArchive(rawBytes: ByteArray, stagingDir: File): ParsedBackup {
        if (rawBytes.isEmpty()) {
            throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Backup file is empty")
        }
        val isZip = rawBytes.size >= 4 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte()
        return if (isZip) {
            parseV2Zip(rawBytes, stagingDir)
        } else {
            parseV1Json(rawBytes)
        }
    }

    private fun parseV2Zip(zipBytes: ByteArray, stagingDir: File): ParsedBackup {
        val extractedRoot = File(stagingDir, "unzipped").apply { mkdirs() }.canonicalFile
        val stagedImages = ArrayList<Pair<String, File>>()
        var totalExtracted = 0L
        var entryCount = 0

        ZipInputStream(BufferedInputStream(ByteArrayInputStream(zipBytes))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                entryCount++
                if (entryCount > MAX_ZIP_ENTRIES) {
                    throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Archive exceeds max entry count")
                }
                val entryName = entry.name
                if (entryName.contains('\u0000') || entryName.contains('\\') || entryName.startsWith('/')) {
                    throw BackupValidationSignal(BackupFailureReason.UNSAFE_PATH, "Unsafe ZIP entry path: $entryName")
                }
                val dest = File(extractedRoot, entryName).canonicalFile
                if (!dest.path.startsWith(extractedRoot.path + File.separator) && dest != extractedRoot) {
                    throw BackupValidationSignal(BackupFailureReason.UNSAFE_PATH, "Path traversal blocked: $entryName")
                }

                if (!entry.isDirectory) {
                    dest.parentFile?.mkdirs()
                    var entryBytes = 0L
                    FileOutputStream(dest).use { fos ->
                        val buffer = ByteArray(8192)
                        var read = zis.read(buffer)
                        while (read != -1) {
                            entryBytes += read
                            totalExtracted += read
                            if (entryBytes > MAX_SINGLE_ENTRY_BYTES || totalExtracted > MAX_TOTAL_EXTRACTED_BYTES) {
                                throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Archive exceeds extraction size limit")
                            }
                            fos.write(buffer, 0, read)
                            read = zis.read(buffer)
                        }
                    }
                    if (entryName.startsWith("images/")) {
                        val rel = entryName.removePrefix("images/")
                        val safeRel = sanitizeRelativePath(rel)
                            ?: throw BackupValidationSignal(BackupFailureReason.UNSAFE_PATH, "Unsafe image path: $entryName")
                        stagedImages.add(safeRel to dest)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val manifestFile = File(extractedRoot, "manifest.json")
        val dataFile = File(extractedRoot, "data.json")
        if (!manifestFile.isFile || !dataFile.isFile) {
            throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Missing manifest.json or data.json")
        }

        val manifestObj = try {
            JSONObject(manifestFile.readText(Charsets.UTF_8))
        } catch (e: Exception) {
            throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Invalid manifest.json")
        }

        val formatVersion = manifestObj.optInt("formatVersion", -1)
        if (formatVersion != BackupV2Manifest.FORMAT_VERSION_V2) {
            throw BackupValidationSignal(BackupFailureReason.UNSUPPORTED_VERSION, "Unsupported formatVersion: $formatVersion")
        }
        val dbSchemaVersion = manifestObj.optInt("dbSchemaVersion", -1)
        if (dbSchemaVersion != NexoraDatabase.SCHEMA_VERSION) {
            throw BackupValidationSignal(BackupFailureReason.UNSUPPORTED_VERSION, "Unsupported dbSchemaVersion: $dbSchemaVersion")
        }
        val schemaIdentityHash = manifestObj.optString("schemaIdentityHash", "")
        if (!schemaIdentityHash.equals(BackupV2Manifest.EXPECTED_SCHEMA_IDENTITY_HASH, ignoreCase = true)) {
            throw BackupValidationSignal(
                BackupFailureReason.UNSUPPORTED_VERSION,
                "Backup schema identity does not match this app build"
            )
        }
        val currency = manifestObj.optString("currencyCode", "")
        val scale = manifestObj.optInt("minorUnitScale", -1)
        if (currency != DEFAULT_CURRENCY_CODE || scale != DEFAULT_MINOR_SCALE) {
            throw BackupValidationSignal(BackupFailureReason.SCALE_CONFLICT, "Currency/scale mismatch: $currency/$scale")
        }

        val dataBytes = dataFile.readBytes()
        val expectedDataSha = manifestObj.optString("dataSha256", "")
        val actualDataSha = sha256Hex(dataBytes)
        if (expectedDataSha.isBlank() || !actualDataSha.equals(expectedDataSha, ignoreCase = true)) {
            throw BackupValidationSignal(BackupFailureReason.CHECKSUM_FAIL, "data.json SHA-256 mismatch")
        }

        val settingsFile = File(extractedRoot, "settings.json")
        val settingsObj = if (settingsFile.isFile) {
            val sBytes = settingsFile.readBytes()
            val expectedSettingsSha = manifestObj.optString("settingsSha256", "")
            if (expectedSettingsSha.isNotBlank() && !sha256Hex(sBytes).equals(expectedSettingsSha, ignoreCase = true)) {
                throw BackupValidationSignal(BackupFailureReason.CHECKSUM_FAIL, "settings.json SHA-256 mismatch")
            }
            JSONObject(String(sBytes, Charsets.UTF_8))
        } else null

        val imageChecksumsObj = manifestObj.optJSONObject("imageChecksums") ?: JSONObject()
        val stagedPaths = stagedImages.map { it.first }
        if (stagedPaths.size != stagedPaths.toSet().size) {
            throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Duplicate image path in backup")
        }
        val stagedByRel = stagedImages.toMap()
        val checksumPaths = LinkedHashSet<String>()
        val keys = imageChecksumsObj.keys()
        while (keys.hasNext()) {
            val rel = keys.next()
            if (sanitizeRelativePath(rel) != rel) {
                throw BackupValidationSignal(BackupFailureReason.UNSAFE_PATH, "Unsafe image checksum path: $rel")
            }
            checksumPaths.add(rel)
        }
        if (checksumPaths != stagedByRel.keys) {
            throw BackupValidationSignal(
                BackupFailureReason.CHECKSUM_FAIL,
                "Every bundled image must have exactly one manifest checksum"
            )
        }
        for (rel in checksumPaths) {
            val expected = imageChecksumsObj.optString(rel, "")
            if (!expected.matches(Regex("^[a-fA-F0-9]{64}$"))) {
                throw BackupValidationSignal(BackupFailureReason.CHECKSUM_FAIL, "Invalid image SHA-256: $rel")
            }
            val file = stagedByRel[rel]
                ?: throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Missing bundled image: $rel")
            val actual = sha256Hex(file.readBytes())
            if (!actual.equals(expected, ignoreCase = true)) {
                throw BackupValidationSignal(BackupFailureReason.CHECKSUM_FAIL, "Image SHA-256 mismatch: $rel")
            }
        }

        val dataObj = try {
            JSONObject(String(dataBytes, Charsets.UTF_8))
        } catch (e: Exception) {
            throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Invalid data.json")
        }
        val tablesObj = dataObj.optJSONObject("tables")
            ?: throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Missing tables object in data.json")

        val manifestCounts = manifestObj.optJSONObject("tableCounts") ?: JSONObject()
        val countKeys = manifestCounts.keys()
        while (countKeys.hasNext()) {
            val tableName = countKeys.next()
            val expectedCount = manifestCounts.optInt(tableName, -1)
            val actualCount = tablesObj.optJSONArray(tableName)?.length() ?: 0
            if (expectedCount != actualCount) {
                throw BackupValidationSignal(
                    BackupFailureReason.CORRUPT_ARCHIVE,
                    "Row count mismatch for $tableName (expected=$expectedCount, actual=$actualCount)"
                )
            }
        }

        return ParsedBackup(
            sourceFormatVersion = BackupV2Manifest.FORMAT_VERSION_V2,
            createdAtEpochMs = manifestObj.optLong("createdAtEpochMs", 0L),
            tables = tablesObj,
            settingsJson = settingsObj,
            stagedImages = stagedImages,
            warnings = emptyList()
        )
    }

    /**
     * Backward-compatible adapter for legacy Backup V1 JSON exports.
     * Converts legacy column names strictly using integer Long values and reports warnings clearly.
     */
    private fun parseV1Json(rawBytes: ByteArray): ParsedBackup {
        val text = String(rawBytes, Charsets.UTF_8).removePrefix("\uFEFF").trim()
        val root = try {
            JSONObject(text)
        } catch (_: Exception) {
            throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Invalid JSON backup file")
        }
        val version = root.optInt("formatVersion", root.optInt("version", 1))
        if (version > BackupV2Manifest.FORMAT_VERSION_V2) {
            throw BackupValidationSignal(BackupFailureReason.UNSUPPORTED_VERSION, "Unsupported backup version: $version")
        }
        if (!root.has("categories") && !root.has("products") && !root.has("customers")) {
            throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "No compatible V1 tables found")
        }

        val now = clock.nowEpochMs()
        val warnings = mutableListOf("Restored from Backup V1 JSON compatibility format.")
        val tables = JSONObject()

        val categoriesArr = JSONArray()
        val validCatIds = HashSet<String>()
        root.optJSONArray("categories")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").ifBlank { "v1-cat-${i + 1}" }
                validCatIds.add(id)
                categoriesArr.put(
                    JSONObject()
                        .put("id", id)
                        .put("name", obj.optString("name", "Category ${i + 1}").trim().ifEmpty { "Category ${i + 1}" })
                        .put("description", obj.optString("description", ""))
                        .put("imagePath", obj.optString("imagePath").takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                        .put("isArchived", if (obj.optBoolean("isArchived", false)) 1 else 0)
                        .put("sortOrder", obj.optInt("sortOrder", i))
                        .put("createdAtEpochMs", obj.optLong("createdAtEpochMs", obj.optLong("createdAt", now)))
                        .put("updatedAtEpochMs", obj.optLong("updatedAtEpochMs", obj.optLong("updatedAt", now)))
                )
            }
        }
        val fallbackCatId = validCatIds.firstOrNull() ?: "cat_v1_general".also {
            validCatIds.add(it)
            categoriesArr.put(
                JSONObject()
                    .put("id", it)
                    .put("name", "General")
                    .put("description", "")
                    .put("imagePath", JSONObject.NULL)
                    .put("isArchived", 0)
                    .put("sortOrder", 0)
                    .put("createdAtEpochMs", now)
                    .put("updatedAtEpochMs", now)
            )
            warnings.add("Added default 'General' category for unmapped V1 products.")
        }
        tables.put("categories", categoriesArr)

        val suppliersArr = JSONArray()
        val validSupIds = HashSet<String>()
        root.optJSONArray("suppliers")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").ifBlank { "v1-sup-${i + 1}" }
                validSupIds.add(id)
                suppliersArr.put(
                    JSONObject()
                        .put("id", id)
                        .put("name", obj.optString("name", "Supplier ${i + 1}"))
                        .put("phone", obj.optString("phone", ""))
                        .put("address", obj.optString("address", ""))
                        .put("note", obj.optString("note", ""))
                        .put("currencyCode", DEFAULT_CURRENCY_CODE)
                        .put("payableMinor", obj.optLong("payableMinor", 0L))
                        .put("isArchived", if (obj.optBoolean("isArchived", false)) 1 else 0)
                        .put("createdAtEpochMs", obj.optLong("createdAtEpochMs", obj.optLong("createdAt", now)))
                        .put("updatedAtEpochMs", obj.optLong("updatedAtEpochMs", obj.optLong("updatedAt", now)))
                )
            }
        }
        tables.put("suppliers", suppliersArr)

        val productsArr = JSONArray()
        root.optJSONArray("products")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rawCat = obj.optString("categoryId", "")
                val catId = if (validCatIds.contains(rawCat)) rawCat else fallbackCatId
                val rawSup = obj.optString("supplierId", "").takeIf { it.isNotBlank() && validSupIds.contains(it) }
                val cost = obj.optLong("lastPurchaseCostMinor", obj.optLong("purchasePriceMinor", obj.optLong("costPrice", obj.optLong("buyPrice", 0L))))
                val avgCost = obj.optLong("avgCostMinor", cost)
                val retail = obj.optLong("retailPriceMinor", obj.optLong("retailPrice", obj.optLong("price", 0L)))
                val wholesale = obj.optLong("wholesalePriceMinor", obj.optLong("wholesalePrice", retail))
                val stockMilli = if (obj.has("stockQtyMilli")) {
                    obj.optLong("stockQtyMilli", 0L)
                } else {
                    Math.multiplyExact(obj.optLong("stock", obj.optLong("quantity", 0L)), 1_000L)
                }
                productsArr.put(
                    JSONObject()
                        .put("id", obj.optString("id", "").ifBlank { "v1-prod-${i + 1}" })
                        .put("productCode", obj.optString("productCode", obj.optString("code", "V1-${i + 1}")))
                        .put("barcode", obj.optString("barcode").takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                        .put("name", obj.optString("name", "Item ${i + 1}"))
                        .put("categoryId", catId)
                        .put("supplierId", rawSup ?: JSONObject.NULL)
                        .put("baseUnitName", obj.optString("baseUnitName", obj.optString("unit", "pcs")))
                        .put("currencyCode", DEFAULT_CURRENCY_CODE)
                        .put("lastPurchaseCostMinor", cost)
                        .put("avgCostMinor", avgCost)
                        .put("retailPriceMinor", retail)
                        .put("wholesalePriceMinor", wholesale)
                        .put("stockQtyMilli", stockMilli)
                        .put("lowStockThresholdMilli", obj.optLong("lowStockThresholdMilli", 5_000L))
                        .put("imagePath", obj.optString("imagePath").takeIf { it.isNotBlank() } ?: JSONObject.NULL)
                        .put("note", obj.optString("note", ""))
                        .put("isArchived", if (obj.optBoolean("isArchived", false)) 1 else 0)
                        .put("isDeleted", if (obj.optBoolean("isDeleted", false)) 1 else 0)
                        .put("createdAtEpochMs", obj.optLong("createdAtEpochMs", obj.optLong("createdAt", now)))
                        .put("updatedAtEpochMs", obj.optLong("updatedAtEpochMs", obj.optLong("updatedAt", now)))
                )
            }
        }
        tables.put("products", productsArr)

        val customersArr = JSONArray()
        root.optJSONArray("customers")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val recv = obj.optLong("receivableMinor", obj.optLong("creditBalance", 0L))
                val limit = obj.optLong("creditLimitMinor", 0L)
                val allowCredit = recv > 0L || limit > 0L || obj.optBoolean("allowCredit", false)
                customersArr.put(
                    JSONObject()
                        .put("id", obj.optString("id", "").ifBlank { "v1-cust-${i + 1}" })
                        .put("name", obj.optString("name", "Customer ${i + 1}"))
                        .put("phone", obj.optString("phone", ""))
                        .put("address", obj.optString("address", ""))
                        .put("note", obj.optString("note", ""))
                        .put("currencyCode", DEFAULT_CURRENCY_CODE)
                        .put("allowCredit", if (allowCredit) 1 else 0)
                        .put("creditLimitMinor", if (limit > 0L) limit else JSONObject.NULL)
                        .put("receivableMinor", recv)
                        .put("isArchived", if (obj.optBoolean("isArchived", false)) 1 else 0)
                        .put("createdAtEpochMs", obj.optLong("createdAtEpochMs", now))
                        .put("updatedAtEpochMs", obj.optLong("updatedAtEpochMs", now))
                )
            }
        }
        tables.put("customers", customersArr)

        // Ensure structural accounts/expense categories are populated cleanly
        tables.put("financial_accounts", JSONArray())
        tables.put("expense_categories", JSONArray())
        warnings.add("Default Cash/KBZPay/WavePay accounts and expense categories initialized for V1 backup.")

        return ParsedBackup(
            sourceFormatVersion = 1,
            createdAtEpochMs = root.optLong("createdAtEpochMs", 0L),
            tables = tables,
            settingsJson = null,
            stagedImages = emptyList(),
            warnings = warnings
        )
    }

    private fun dumpTable(sqliteDb: SupportSQLiteDatabase, table: String): JSONArray {
        val arr = JSONArray()
        sqliteDb.query("SELECT * FROM `$table`").use { cursor ->
            val colCount = cursor.columnCount
            while (cursor.moveToNext()) {
                val obj = JSONObject()
                for (i in 0 until colCount) {
                    val colName = cursor.getColumnName(i)
                    when (cursor.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> obj.put(colName, JSONObject.NULL)
                        Cursor.FIELD_TYPE_INTEGER -> obj.put(colName, cursor.getLong(i))
                        Cursor.FIELD_TYPE_STRING -> obj.put(colName, cursor.getString(i))
                        Cursor.FIELD_TYPE_FLOAT -> obj.put(colName, cursor.getDouble(i))
                        Cursor.FIELD_TYPE_BLOB -> Unit
                    }
                }
                arr.put(obj)
            }
        }
        return arr
    }

    private fun getTableColumns(sqliteDb: SupportSQLiteDatabase, table: String): Set<String> {
        val cols = HashSet<String>()
        sqliteDb.query("PRAGMA table_info(`$table`)").use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0) cols.add(c.getString(nameIdx))
            }
        }
        return cols
    }

    private fun jsonObjectToContentValues(obj: JSONObject, allowedCols: Set<String>): ContentValues {
        val cv = ContentValues()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k !in allowedCols) continue
            if (obj.isNull(k)) {
                cv.putNull(k)
            } else {
                when (val v = obj.get(k)) {
                    is Boolean -> cv.put(k, if (v) 1 else 0)
                    is Int -> cv.put(k, v.toLong())
                    is Long -> cv.put(k, v)
                    is String -> cv.put(k, v)
                    is Double -> throw BackupValidationSignal(
                        BackupFailureReason.SCALE_CONFLICT,
                        "Unexpected floating-point value in column $k"
                    )
                    else -> cv.put(k, v.toString())
                }
            }
        }
        return cv
    }

    private fun collectReferencedImagePaths(tablesObj: JSONObject): Set<String> {
        val set = LinkedHashSet<String>()
        for (table in listOf("products", "categories")) {
            val arr = tablesObj.optJSONArray(table) ?: continue
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                if (!obj.isNull("imagePath")) {
                    val p = obj.optString("imagePath", "").trim()
                    if (p.isNotEmpty()) set.add(p)
                }
            }
        }
        return set
    }

    private fun sanitizeRelativePath(raw: String): String? {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed.startsWith('/') || trimmed.contains('\u0000')) return null
        val segments = trimmed.split('/').filter { it.isNotEmpty() }
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return null
        return segments.joinToString("/")
    }

    private fun encodeManifestJson(m: BackupV2Manifest): JSONObject =
        JSONObject()
            .put("formatVersion", m.formatVersion)
            .put("dbSchemaVersion", m.dbSchemaVersion)
            .put("schemaIdentityHash", m.schemaIdentityHash)
            .put("currencyCode", m.currencyCode)
            .put("minorUnitScale", m.minorUnitScale)
            .put("createdAtEpochMs", m.createdAtEpochMs)
            .put("dataSha256", m.dataSha256)
            .put("settingsSha256", m.settingsSha256)
            .put("tableCounts", JSONObject(m.tableCounts))
            .put("imageChecksums", JSONObject(m.imageChecksums))

    private fun encodeSettingsJson(s: NexoraSettings): JSONObject =
        JSONObject()
            .put("languageTag", s.languageTag)
            .put("themeMode", s.themeMode.name)
            .put("accentTheme", s.accentTheme.name)
            .put("customPrimaryColorArgb", s.customPrimaryColorArgb ?: JSONObject.NULL)
            .put("customSecondaryColorArgb", s.customSecondaryColorArgb ?: JSONObject.NULL)
            .put("customAccentColorArgb", s.customAccentColorArgb ?: JSONObject.NULL)
            .put("currencyDisplayStyle", s.currencyDisplayStyle.name)
            .put("dateDisplayFormat", s.dateDisplayFormat.name)
            .put("timeDisplayFormat", s.timeDisplayFormat.name)
            .put("soundEnabled", s.soundEnabled)
            .put("defaultPriceTier", s.defaultPriceTier.name)
            .put("costingPolicy", s.costingPolicy.name)
            .put("allowNegativeStock", s.allowNegativeStock)
            .put("receiptLanguage", s.receiptLanguage)
            .put("taxEnabled", s.taxEnabled)
            .put("taxRateBps", s.taxRateBps)
            .put("taxInclusive", s.taxInclusive)
            .put("businessName", s.businessName)
            .put("businessDescription", s.businessDescription)
            .put("businessPhone", s.businessPhone)
            .put("businessAddress", s.businessAddress)
            .put("receiptFooter", s.receiptFooter)
            .put("printerName", s.printerName)
            .put("printerMac", s.printerMac)
            .put("printerPaperWidthMm", s.printerPaperWidthMm)
            .put("printerRenderMode", s.printerRenderMode.name)
            .put("printerDensity", s.printerDensity)
            .put("autoPrintAfterSale", s.autoPrintAfterSale)

    private suspend fun applySettingsJson(obj: JSONObject) {
        if (obj.has("languageTag")) settingsStore.setLanguage(obj.optString("languageTag", "my"))
        val theme = runCatching { ThemeMode.valueOf(obj.optString("themeMode", ThemeMode.SYSTEM.name)) }
            .getOrDefault(ThemeMode.SYSTEM)
        val accent = runCatching { AccentTheme.valueOf(obj.optString("accentTheme", AccentTheme.GOLD.name)) }
            .getOrDefault(AccentTheme.GOLD)
        settingsStore.setTheme(theme, accent)
        settingsStore.setCustomColors(
            primaryArgb = if (obj.isNull("customPrimaryColorArgb")) null else obj.optLong("customPrimaryColorArgb"),
            secondaryArgb = if (obj.isNull("customSecondaryColorArgb")) null else obj.optLong("customSecondaryColorArgb"),
            accentArgb = if (obj.isNull("customAccentColorArgb")) null else obj.optLong("customAccentColorArgb")
        )
        runCatching { CurrencyDisplayStyle.valueOf(obj.optString("currencyDisplayStyle")) }
            .getOrNull()?.let { settingsStore.setCurrencyDisplayStyle(it) }
        val df = runCatching { DateDisplayFormat.valueOf(obj.optString("dateDisplayFormat")) }
            .getOrDefault(DateDisplayFormat.YMD_ISO)
        val tf = runCatching { TimeDisplayFormat.valueOf(obj.optString("timeDisplayFormat")) }
            .getOrDefault(TimeDisplayFormat.HOUR_24)
        settingsStore.setDateTimeFormats(df, tf)
        settingsStore.setSoundEnabled(obj.optBoolean("soundEnabled", true))
        runCatching { PriceTier.valueOf(obj.optString("defaultPriceTier")) }
            .getOrNull()?.let { settingsStore.setDefaultPriceTier(it) }
        runCatching { CostingPolicy.valueOf(obj.optString("costingPolicy")) }
            .getOrNull()?.let { settingsStore.setCostingPolicy(it) }
        settingsStore.setAllowNegativeStock(obj.optBoolean("allowNegativeStock", false))
        settingsStore.setReceiptLanguage(obj.optString("receiptLanguage", "app"))
        settingsStore.setTaxPolicy(
            enabled = obj.optBoolean("taxEnabled", false),
            rateBps = obj.optLong("taxRateBps", 0L),
            inclusive = obj.optBoolean("taxInclusive", false)
        )
        val bName = obj.optString("businessName", NexoraSettings.DEFAULT_BUSINESS_NAME)
        if (bName.isNotBlank()) {
            settingsStore.updateBusinessProfile(
                name = bName,
                description = obj.optString("businessDescription", ""),
                phone = obj.optString("businessPhone", ""),
                address = obj.optString("businessAddress", ""),
                footer = obj.optString("receiptFooter", NexoraSettings.DEFAULT_RECEIPT_FOOTER)
            )
        }
        val renderMode = runCatching { PrinterRenderMode.valueOf(obj.optString("printerRenderMode")) }
            .getOrDefault(PrinterRenderMode.RASTER_BITMAP)
        settingsStore.setPrinter(
            name = obj.optString("printerName", ""),
            mac = obj.optString("printerMac", ""),
            paperWidthMm = obj.optInt("printerPaperWidthMm", 58),
            autoPrint = obj.optBoolean("autoPrintAfterSale", false),
            renderMode = renderMode,
            density = obj.optInt("printerDensity", 3)
        )
    }

    private fun writeZipEntry(zos: ZipOutputStream, name: String, bytes: ByteArray) {
        zos.putNextEntry(ZipEntry(name))
        zos.write(bytes)
        zos.closeEntry()
    }

    private fun readLimitedBytes(input: InputStream, maxBytes: Long): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        var n = input.read(buf)
        while (n != -1) {
            total += n
            if (total > maxBytes) {
                throw BackupValidationSignal(BackupFailureReason.CORRUPT_ARCHIVE, "Backup file exceeds maximum supported size")
            }
            out.write(buf, 0, n)
            n = input.read(buf)
        }
        return out.toByteArray()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private data class ParsedBackup(
        val sourceFormatVersion: Int,
        val createdAtEpochMs: Long,
        val tables: JSONObject,
        val settingsJson: JSONObject?,
        val stagedImages: List<Pair<String, File>>,
        val warnings: List<String>
    )

    private class BackupValidationSignal(val reason: BackupFailureReason, val detail: String) : RuntimeException(detail)

    companion object {
        const val MAX_ZIP_ENTRIES = 5_000
        const val MAX_SINGLE_ENTRY_BYTES = 25L * 1024L * 1024L
        const val MAX_TOTAL_EXTRACTED_BYTES = 100L * 1024L * 1024L
        const val MAX_ARCHIVE_BYTES = 64L * 1024L * 1024L

        val TABLES_PARENT_FIRST: List<String> = listOf(
            "schema_meta",
            "document_sequences",
            "categories",
            "suppliers",
            "products",
            "product_units",
            "customers",
            "financial_accounts",
            "expense_categories",
            "purchase_orders",
            "purchase_order_items",
            "stock_movements",
            "audit_sessions",
            "audit_items",
            "sales",
            "sale_line_items",
            "refunds",
            "refund_items",
            "payments",
            "customer_payment_allocations",
            "supplier_payment_allocations",
            "account_txns",
            "expenses",
            "daily_closings"
        )
    }
}
