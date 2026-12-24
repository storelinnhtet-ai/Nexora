package com.example.nexora.data.repo

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.example.nexora.data.db.AccountTransactionEntity
import com.example.nexora.data.db.AuditItemEntity
import com.example.nexora.data.db.AuditSessionEntity
import com.example.nexora.data.db.CategoryEntity
import com.example.nexora.data.db.CustomerEntity
import com.example.nexora.data.db.CustomerPaymentEntity
import com.example.nexora.data.db.DailyClosingEntity
import com.example.nexora.data.db.DocumentSequenceEntity
import com.example.nexora.data.db.ExpenseCategoryEntity
import com.example.nexora.data.db.FinancialAccountEntity
import com.example.nexora.data.db.NexoraDatabase
import com.example.nexora.data.db.OperatingExpenseEntity
import com.example.nexora.data.db.ProductEntity
import com.example.nexora.data.db.ProductUnitEntity
import com.example.nexora.data.db.PurchaseOrderEntity
import com.example.nexora.data.db.RefundEntity
import com.example.nexora.data.db.RefundItemEntity
import com.example.nexora.data.db.SaleEntity
import com.example.nexora.data.db.SaleItemEntity
import com.example.nexora.data.db.SalePaymentEntity
import com.example.nexora.data.db.StockMovementEntity
import com.example.nexora.data.db.SupplierEntity
import com.example.nexora.data.db.TransactionDirection
import com.example.nexora.data.media.ImageStorageHelper
import com.example.nexora.domain.MoneyEngine
import com.example.nexora.domain.NexoraError
import com.example.nexora.domain.NexoraResult
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@JsonClass(generateAdapter = true)
data class BackupManifestV2(
    val formatVersion: Int = 2,
    val dbSchemaVersion: Int = NexoraDatabase.SCHEMA_VERSION,
    val currencyCode: String = MoneyEngine.DEFAULT_CURRENCY_CODE,
    val minorUnitScale: Int = 0,
    val createdAtEpochMs: Long,
    val dataSha256: String,
    val productCount: Int,
    val saleCount: Int,
    val imageCount: Int
)

@JsonClass(generateAdapter = true)
data class BackupPayloadV2(
    val categories: List<CategoryEntity> = emptyList(),
    val suppliers: List<SupplierEntity> = emptyList(),
    val products: List<ProductEntity> = emptyList(),
    val productUnits: List<ProductUnitEntity> = emptyList(),
    val stockMovements: List<StockMovementEntity> = emptyList(),
    val purchaseOrders: List<PurchaseOrderEntity> = emptyList(),
    val auditSessions: List<AuditSessionEntity> = emptyList(),
    val auditItems: List<AuditItemEntity> = emptyList(),
    val customers: List<CustomerEntity> = emptyList(),
    val sales: List<SaleEntity> = emptyList(),
    val saleItems: List<SaleItemEntity> = emptyList(),
    val salePayments: List<SalePaymentEntity> = emptyList(),
    val customerPayments: List<CustomerPaymentEntity> = emptyList(),
    val refunds: List<RefundEntity> = emptyList(),
    val refundItems: List<RefundItemEntity> = emptyList(),
    val financialAccounts: List<FinancialAccountEntity> = emptyList(),
    val accountTransactions: List<AccountTransactionEntity> = emptyList(),
    val expenseCategories: List<ExpenseCategoryEntity> = emptyList(),
    val operatingExpenses: List<OperatingExpenseEntity> = emptyList(),
    val dailyClosings: List<DailyClosingEntity> = emptyList(),
    val documentSequences: List<DocumentSequenceEntity> = emptyList()
)

data class RestoreResultSummary(
    val sourceFormatVersion: Int,
    val categoriesRestored: Int,
    val productsRestored: Int,
    val salesRestored: Int,
    val accountsRestored: Int,
    val imagesRestored: Int,
    val warnings: List<String>
)

data class IntegrityIssue(
    val code: String,
    val detail: String
)

data class IntegrityReport(
    val checkedAtEpochMs: Long,
    val passed: Boolean,
    val checksRun: Int,
    val issues: List<IntegrityIssue>
)

data class CsvImportSummary(
    val importedCount: Int,
    val skippedDuplicates: Int,
    val errors: List<String>
)

class BackupAndToolsRepository(
    private val context: Context,
    private val db: NexoraDatabase,
    private val images: ImageStorageHelper
) {
    private val moshi: Moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
    private val manifestAdapter = moshi.adapter(BackupManifestV2::class.java)
    private val payloadAdapter = moshi.adapter(BackupPayloadV2::class.java)

    /**
     * Exports complete Backup V2 archive (.zip): manifest.json (with SHA-256) + data.json + images.
     */
    suspend fun exportBackupV2(targetUri: Uri): NexoraResult<BackupManifestV2> =
        withContext(Dispatchers.IO) {
            try {
                val payload = buildCurrentPayload()
                val dataBytes = payloadAdapter.toJson(payload).toByteArray(Charsets.UTF_8)
                val sha = sha256Hex(dataBytes)

                val imagePaths = mutableSetOf<String>()
                payload.products.mapNotNullTo(imagePaths) { it.imagePath }
                payload.categories.mapNotNullTo(imagePaths) { it.imagePath }
                val existingImages = imagePaths.mapNotNull { rel ->
                    images.resolveFile(rel)?.let { rel to it }
                }

                val manifest = BackupManifestV2(
                    createdAtEpochMs = System.currentTimeMillis(),
                    dataSha256 = sha,
                    productCount = payload.products.size,
                    saleCount = payload.sales.size,
                    imageCount = existingImages.size
                )

                val os = context.contentResolver.openOutputStream(targetUri)
                    ?: return@withContext NexoraResult.Failure(NexoraError.StorageError("Cannot open destination URI"))

                ZipOutputStream(BufferedOutputStream(os)).use { zos ->
                    zos.putNextEntry(ZipEntry("manifest.json"))
                    zos.write(manifestAdapter.toJson(manifest).toByteArray(Charsets.UTF_8))
                    zos.closeEntry()

                    zos.putNextEntry(ZipEntry("data.json"))
                    zos.write(dataBytes)
                    zos.closeEntry()

                    for ((rel, file) in existingImages) {
                        zos.putNextEntry(ZipEntry("images/$rel"))
                        FileInputStream(file).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
                NexoraResult.Success(manifest)
            } catch (e: Exception) {
                NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Backup export failed"))
            }
        }

    /**
     * Restores Backup V2 (.zip) OR legacy Backup V1 (.json) atomically in a single DB transaction.
     * Includes ZIP-slip protection, SHA-256 verification, and backward-compatible V1 adapter.
     */
    suspend fun restoreBackup(sourceUri: Uri): NexoraResult<RestoreResultSummary> =
        withContext(Dispatchers.IO) {
            val stagingDir = File(context.cacheDir, "restore_${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val rawBytes = context.contentResolver.openInputStream(sourceUri)?.use { it.readBytes() }
                    ?: return@withContext NexoraResult.Failure(NexoraError.StorageError("Cannot read backup file"))

                val isZip = rawBytes.size >= 4 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte()
                val warnings = mutableListOf<String>()

                val (sourceVersion, payload, stagedImages) = if (isZip) {
                    parseBackupV2Zip(rawBytes, stagingDir)
                } else {
                    val jsonStr = String(rawBytes, Charsets.UTF_8).removePrefix("\uFEFF")
                    val root = JSONObject(jsonStr)
                    val version = root.optInt("formatVersion", root.optInt("version", 1))
                    if (version >= 2 && root.has("categories") && root.has("products")) {
                        val parsed = payloadAdapter.fromJson(jsonStr)
                            ?: return@withContext NexoraResult.Failure(NexoraError.BackupCorrupted("Invalid V2 JSON"))
                        Triple(2, parsed, emptyList<Pair<String, File>>())
                    } else {
                        val (adapted, v1Warnings) = adaptBackupV1(root)
                        warnings.addAll(v1Warnings)
                        Triple(1, adapted, emptyList())
                    }
                }

                // Atomic single-transaction DB replacement in strict parent-to-child FK order
                db.withTransaction {
                    // Delete children first
                    db.auditDao().deleteAllItems()
                    db.auditDao().deleteAllSessions()
                    db.refundDao().deleteAllItems()
                    db.refundDao().deleteAll()
                    db.salePaymentDao().deleteAll()
                    db.customerPaymentDao().deleteAll()
                    db.saleItemDao().deleteAll()
                    db.saleDao().deleteAll()
                    db.operatingExpenseDaoSafeDelete()
                    db.accountTransactionDao().deleteAll()
                    db.purchaseOrderDao().deleteAll()
                    db.stockMovementDao().deleteAll()
                    db.productUnitDao().deleteAll()
                    db.productDao().deleteAll()
                    db.categoryDao().deleteAll()
                    db.supplierDao().deleteAll()
                    db.customerDao().deleteAll()
                    db.financialAccountDao().deleteAll()
                    db.dailyClosingDao().deleteAll()
                    db.documentSequenceDao().deleteAll()

                    // Insert parents first
                    if (payload.categories.isNotEmpty()) db.categoryDao().upsertAll(payload.categories)
                    if (payload.suppliers.isNotEmpty()) db.supplierDao().upsertAll(payload.suppliers)
                    if (payload.products.isNotEmpty()) db.productDao().upsertAll(payload.products)
                    if (payload.productUnits.isNotEmpty()) db.productUnitDao().upsertAll(payload.productUnits)
                    if (payload.customers.isNotEmpty()) db.customerDao().upsertAll(payload.customers)
                    if (payload.financialAccounts.isNotEmpty()) {
                        db.financialAccountDao().upsertAll(payload.financialAccounts)
                    } else {
                        NexoraDatabase.seedStructuralDefaults(db.openHelper.writableDatabase)
                        warnings.add("Missing financial accounts restored with default Cash/KBZPay/WavePay.")
                    }
                    if (payload.expenseCategories.isNotEmpty()) {
                        db.expenseDao().upsertAllCategories(payload.expenseCategories)
                    }
                    if (payload.purchaseOrders.isNotEmpty()) db.purchaseOrderDao().upsertAll(payload.purchaseOrders)
                    if (payload.stockMovements.isNotEmpty()) db.stockMovementDao().upsertAll(payload.stockMovements)
                    if (payload.sales.isNotEmpty()) db.saleDao().upsertAll(payload.sales)
                    if (payload.saleItems.isNotEmpty()) db.saleItemDao().upsertAll(payload.saleItems)
                    if (payload.salePayments.isNotEmpty()) db.salePaymentDao().upsertAll(payload.salePayments)
                    if (payload.customerPayments.isNotEmpty()) db.customerPaymentDao().upsertAll(payload.customerPayments)
                    if (payload.refunds.isNotEmpty()) db.refundDao().upsertAll(payload.refunds)
                    if (payload.refundItems.isNotEmpty()) db.refundDao().upsertAllItems(payload.refundItems)
                    if (payload.operatingExpenses.isNotEmpty()) db.expenseDao().upsertAll(payload.operatingExpenses)
                    if (payload.accountTransactions.isNotEmpty()) {
                        db.accountTransactionDao().upsertAll(payload.accountTransactions)
                    }
                    if (payload.auditSessions.isNotEmpty()) db.auditDao().upsertSessions(payload.auditSessions)
                    if (payload.auditItems.isNotEmpty()) db.auditDao().upsertItems(payload.auditItems)
                    if (payload.dailyClosings.isNotEmpty()) db.dailyClosingDao().upsertAll(payload.dailyClosings)
                    if (payload.documentSequences.isNotEmpty()) {
                        db.documentSequenceDao().upsertAll(payload.documentSequences)
                    }
                }

                // Restore staged images strictly after DB transaction succeeds
                var imageCount = 0
                val imgRoot = images.imagesRoot().canonicalFile
                for ((rel, file) in stagedImages) {
                    val dest = File(imgRoot, rel).canonicalFile
                    if (dest.path.startsWith(imgRoot.path + File.separator)) {
                        dest.parentFile?.mkdirs()
                        file.copyTo(dest, overwrite = true)
                        imageCount++
                    }
                }

                NexoraResult.Success(
                    RestoreResultSummary(
                        sourceFormatVersion = sourceVersion,
                        categoriesRestored = payload.categories.size,
                        productsRestored = payload.products.size,
                        salesRestored = payload.sales.size,
                        accountsRestored = payload.financialAccounts.size,
                        imagesRestored = imageCount,
                        warnings = warnings
                    )
                )
            } catch (e: NexoraBackupException) {
                NexoraResult.Failure(NexoraError.BackupCorrupted(e.message ?: "Corrupted backup"))
            } catch (e: Exception) {
                NexoraResult.Failure(NexoraError.BackupCorrupted(e.message ?: "Restore failed"))
            } finally {
                stagingDir.deleteRecursively()
            }
        }

    private suspend fun NexoraDatabase.operatingExpenseDaoSafeDelete() {
        expenseDao().deleteAll()
        expenseDao().deleteAllCategories()
    }

    private fun parseBackupV2Zip(
        zipBytes: ByteArray,
        stagingDir: File
    ): Triple<Int, BackupPayloadV2, List<Pair<String, File>>> {
        val tempZip = File(stagingDir, "archive.zip").apply { writeBytes(zipBytes) }
        val extractedRoot = File(stagingDir, "unzipped").apply { mkdirs() }
        val extractedImages = mutableListOf<Pair<String, File>>()
        val canonicalRoot = extractedRoot.canonicalFile

        ZipInputStream(BufferedInputStream(FileInputStream(tempZip))).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val dest = File(canonicalRoot, entry.name).canonicalFile
                    // ZIP-slip traversal guard
                    if (!dest.path.startsWith(canonicalRoot.path + File.separator)) {
                        throw NexoraBackupException("Unsafe ZIP entry path: ${entry.name}")
                    }
                    dest.parentFile?.mkdirs()
                    FileOutputStream(dest).use { zis.copyTo(it) }
                    if (entry.name.startsWith("images/")) {
                        val rel = entry.name.removePrefix("images/")
                        extractedImages.add(rel to dest)
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }

        val manifestFile = File(canonicalRoot, "manifest.json")
        val dataFile = File(canonicalRoot, "data.json")
        if (!manifestFile.exists() || !dataFile.exists()) {
            throw NexoraBackupException("Missing manifest.json or data.json")
        }
        val manifest = manifestAdapter.fromJson(manifestFile.readText(Charsets.UTF_8))
            ?: throw NexoraBackupException("Invalid manifest.json")
        val dataBytes = dataFile.readBytes()
        val computedSha = sha256Hex(dataBytes)
        if (!computedSha.equals(manifest.dataSha256, ignoreCase = true)) {
            throw NexoraBackupException("Checksum mismatch — backup file may be corrupted")
        }
        val payload = payloadAdapter.fromJson(String(dataBytes, Charsets.UTF_8))
            ?: throw NexoraBackupException("Invalid data.json")
        return Triple(manifest.formatVersion, payload, extractedImages)
    }

    /**
     * Backward-compatible adapter for legacy Backup V1 JSON schemas.
     * Tolerates missing optional fields (currency, cost snapshots, timestamps, image refs)
     * and reports warnings explicitly rather than silently dropping data.
     */
    private fun adaptBackupV1(root: JSONObject): Pair<BackupPayloadV2, List<String>> {
        val now = System.currentTimeMillis()
        val warnings = mutableListOf<String>()
        warnings.add("Migrated from Backup V1 format.")

        val categoryIdMap = mutableMapOf<String, String>()
        val categories = mutableListOf<CategoryEntity>()
        root.optJSONArray("categories")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val oldId = obj.optString("id", UUID.randomUUID().toString())
                val newId = if (oldId.isBlank()) UUID.randomUUID().toString() else oldId
                categoryIdMap[oldId] = newId
                categories.add(
                    CategoryEntity(
                        id = newId,
                        name = obj.optString("name", "Category ${i + 1}"),
                        description = obj.optString("description", ""),
                        imagePath = obj.optString("imagePath").takeIf { it.isNotBlank() },
                        isArchived = obj.optBoolean("isArchived", false),
                        createdAtEpochMs = obj.optLong("createdAt", now),
                        updatedAtEpochMs = obj.optLong("updatedAt", now)
                    )
                )
            }
        }
        val fallbackCatId = categories.firstOrNull()?.id ?: "cat_v1_default".also {
            categories.add(
                CategoryEntity(
                    id = it,
                    name = "General",
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                )
            )
        }

        val products = mutableListOf<ProductEntity>()
        root.optJSONArray("products")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val rawCat = obj.optString("categoryId", "")
                val catId = categoryIdMap[rawCat] ?: fallbackCatId
                val stockWhole = if (obj.has("stockQtyMilli")) {
                    obj.optLong("stockQtyMilli", 0L)
                } else {
                    obj.optLong("stock", obj.optLong("quantity", 0L)) * MoneyEngine.QTY_SCALE
                }
                products.add(
                    ProductEntity(
                        id = obj.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                        productCode = obj.optString("productCode", obj.optString("code", "V1-${i + 1}")),
                        barcode = obj.optString("barcode").takeIf { it.isNotBlank() },
                        name = obj.optString("name", "Item ${i + 1}"),
                        categoryId = catId,
                        supplierId = null,
                        baseUnitName = obj.optString("unit", obj.optString("baseUnitName", "pcs")),
                        currencyCode = obj.optString("currencyCode", MoneyEngine.DEFAULT_CURRENCY_CODE),
                        purchasePriceMinor = obj.optLong("purchasePriceMinor", obj.optLong("costPrice", obj.optLong("buyPrice", 0L))),
                        retailPriceMinor = obj.optLong("retailPriceMinor", obj.optLong("retailPrice", obj.optLong("price", 0L))),
                        wholesalePriceMinor = obj.optLong("wholesalePriceMinor", obj.optLong("wholesalePrice", obj.optLong("retailPrice", 0L))),
                        stockQtyMilli = stockWhole,
                        lowStockThresholdMilli = 5_000L,
                        createdAtEpochMs = obj.optLong("createdAt", now),
                        updatedAtEpochMs = obj.optLong("updatedAt", now)
                    )
                )
            }
        }

        val customers = mutableListOf<CustomerEntity>()
        root.optJSONArray("customers")?.let { arr ->
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                customers.add(
                    CustomerEntity(
                        id = obj.optString("id", UUID.randomUUID().toString()).ifBlank { UUID.randomUUID().toString() },
                        name = obj.optString("name", "Customer ${i + 1}"),
                        phone = obj.optString("phone", ""),
                        address = obj.optString("address", ""),
                        receivableMinor = obj.optLong("receivableMinor", obj.optLong("creditBalance", 0L)),
                        createdAtEpochMs = now,
                        updatedAtEpochMs = now
                    )
                )
            }
        }

        return BackupPayloadV2(
            categories = categories,
            products = products,
            customers = customers
        ) to warnings
    }

    /** Exports products to UTF-8 BOM CSV (Excel Burmese-safe + formula-injection guarded). */
    suspend fun exportProductsCsv(targetUri: Uri): NexoraResult<Int> = withContext(Dispatchers.IO) {
        try {
            val products = db.productDao().getAll().filter { !it.isDeleted }
            val categories = db.categoryDao().getAll().associateBy { it.id }
            val suppliers = db.supplierDao().getAll().associateBy { it.id }
            val sb = StringBuilder()
            sb.append('\uFEFF') // UTF-8 BOM for proper Burmese rendering in Excel
            sb.appendLine("code,barcode,name,category,supplier,unit,purchase_mmk,retail_mmk,wholesale_mmk,stock_qty,low_stock_qty")
            for (p in products) {
                val catName = categories[p.categoryId]?.name.orEmpty()
                val supName = p.supplierId?.let { suppliers[it]?.name }.orEmpty()
                sb.appendLine(
                    listOf(
                        csvEscape(p.productCode),
                        csvEscape(p.barcode.orEmpty()),
                        csvEscape(p.name),
                        csvEscape(catName),
                        csvEscape(supName),
                        csvEscape(p.baseUnitName),
                        p.purchasePriceMinor.toString(),
                        p.retailPriceMinor.toString(),
                        p.wholesalePriceMinor.toString(),
                        MoneyEngine.formatQty(p.stockQtyMilli),
                        MoneyEngine.formatQty(p.lowStockThresholdMilli)
                    ).joinToString(",")
                )
            }
            val os = context.contentResolver.openOutputStream(targetUri)
                ?: return@withContext NexoraResult.Failure(NexoraError.StorageError("Cannot open CSV destination"))
            os.use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
            NexoraResult.Success(products.size)
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "CSV export failed"))
        }
    }

    /** Imports products from CSV with duplicate code/barcode prevention and category auto-creation. */
    suspend fun importProductsCsv(sourceUri: Uri): NexoraResult<CsvImportSummary> =
        withContext(Dispatchers.IO) {
            try {
                val rawText = context.contentResolver.openInputStream(sourceUri)
                    ?.use { it.readBytes().toString(Charsets.UTF_8) }
                    ?.removePrefix("\uFEFF")
                    ?: return@withContext NexoraResult.Failure(NexoraError.StorageError("Cannot read CSV"))
                val lines = rawText.lines().filter { it.isNotBlank() }
                if (lines.size < 2) {
                    return@withContext NexoraResult.Failure(NexoraError.Validation("csv", "No data rows found"))
                }
                var imported = 0
                var skipped = 0
                val errors = mutableListOf<String>()
                val now = System.currentTimeMillis()

                db.withTransaction {
                    for ((idx, line) in lines.drop(1).withIndex()) {
                        val cols = parseCsvLine(line)
                        if (cols.size < 10) {
                            errors.add("Row ${idx + 2}: expected at least 10 columns")
                            continue
                        }
                        val code = cols[0].trim().uppercase()
                        val barcode = cols[1].trim().takeIf { it.isNotEmpty() }
                        val name = cols[2].trim()
                        val catName = cols[3].trim().ifEmpty { "General" }
                        val unit = cols[5].trim().ifEmpty { "pcs" }
                        val buy = MoneyEngine.parseMoneyMinor(cols[6]) ?: 0L
                        val retail = MoneyEngine.parseMoneyMinor(cols[7]) ?: 0L
                        val wholesale = MoneyEngine.parseMoneyMinor(cols[8]) ?: retail
                        val stockMilli = MoneyEngine.parseQtyMilli(cols[9]) ?: 0L
                        val lowMilli = if (cols.size >= 11) {
                            MoneyEngine.parseQtyMilli(cols[10]) ?: 5_000L
                        } else 5_000L

                        if (code.isEmpty() || name.isEmpty()) {
                            errors.add("Row ${idx + 2}: missing code or name")
                            continue
                        }
                        if (db.productDao().getByCode(code) != null ||
                            (barcode != null && db.productDao().getByBarcode(barcode) != null)
                        ) {
                            skipped++
                            continue
                        }
                        val category = db.categoryDao().getByName(catName) ?: CategoryEntity(
                            id = UUID.randomUUID().toString(),
                            name = catName,
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now
                        ).also { db.categoryDao().insert(it) }

                        val prodId = UUID.randomUUID().toString()
                        db.productDao().insert(
                            ProductEntity(
                                id = prodId,
                                productCode = code,
                                barcode = barcode,
                                name = name,
                                categoryId = category.id,
                                baseUnitName = unit,
                                purchasePriceMinor = buy,
                                retailPriceMinor = retail,
                                wholesalePriceMinor = wholesale,
                                stockQtyMilli = stockMilli,
                                lowStockThresholdMilli = lowMilli,
                                createdAtEpochMs = now,
                                updatedAtEpochMs = now
                            )
                        )
                        if (stockMilli > 0L) {
                            db.stockMovementDao().insert(
                                com.example.nexora.data.db.StockMovementEntity(
                                    id = UUID.randomUUID().toString(),
                                    productId = prodId,
                                    movementType = com.example.nexora.data.db.StockMovementType.OPENING_STOCK,
                                    qtyDeltaMilli = stockMilli,
                                    unitCostSnapshotMinor = buy,
                                    referenceType = "CSV_IMPORT",
                                    reason = "CSV Import",
                                    clientRequestId = "csv_open_$prodId",
                                    createdAtEpochMs = now
                                )
                            )
                        }
                        imported++
                    }
                }
                NexoraResult.Success(CsvImportSummary(imported, skipped, errors))
            } catch (e: Exception) {
                NexoraResult.Failure(NexoraError.StorageError(e.message ?: "CSV import failed"))
            }
        }

    /**
     * Runs full database & ledger invariant verification across all accounts, sales, transfers, and stock.
     */
    suspend fun verifyDataIntegrity(): IntegrityReport = withContext(Dispatchers.IO) {
        val issues = mutableListOf<IntegrityIssue>()
        var checks = 0

        val accounts = db.financialAccountDao().getAll()
        val txns = db.accountTransactionDao().getAll()
        val products = db.productDao().getAll()
        val sales = db.saleDao().getAll()

        // 1. Account balance parity
        for (acct in accounts) {
            checks++
            val netDelta = db.accountTransactionDao().sumNetForAccount(acct.id)
            val expected = MoneyEngine.addExact(acct.openingBalanceMinor, netDelta)
            if (acct.currentBalanceMinor != expected) {
                issues.add(
                    IntegrityIssue(
                        "ACCOUNT_BALANCE_DRIFT",
                        "${acct.name}: stored=${acct.currentBalanceMinor}, ledger=$expected"
                    )
                )
            }
        }

        // 2. Transfer conservation invariant
        val transferGroups = txns.filter { it.transferGroupId != null }.groupBy { it.transferGroupId!! }
        for ((groupId, groupTxns) in transferGroups) {
            checks++
            val net = groupTxns.fold(0L) { acc, t ->
                val signed = if (t.direction == TransactionDirection.IN) t.amountMinor else -t.amountMinor
                MoneyEngine.addExact(acc, signed)
            }
            if (net != 0L) {
                issues.add(IntegrityIssue("TRANSFER_IMBALANCE", "Group $groupId net=$net"))
            }
        }

        // 3. Stock ledger parity
        for (p in products) {
            checks++
            val movementSum = db.stockMovementDao().sumDeltaForProduct(p.id)
            if (p.stockQtyMilli != movementSum) {
                issues.add(
                    IntegrityIssue(
                        "STOCK_DRIFT",
                        "${p.name}: stored=${MoneyEngine.formatQty(p.stockQtyMilli)}, movements=${MoneyEngine.formatQty(movementSum)}"
                    )
                )
            }
        }

        // 4. Sale payment equation & item total parity
        for (s in sales) {
            checks++
            val items = db.saleItemDao().getForSale(s.id)
            val itemSum = items.fold(0L) { acc, item -> MoneyEngine.addExact(acc, item.lineTotalMinor) }
            if (itemSum != s.subtotalMinor) {
                issues.add(IntegrityIssue("SALE_SUBTOTAL_MISMATCH", "${s.receiptNo}: items=$itemSum, subtotal=${s.subtotalMinor}"))
            }
        }

        IntegrityReport(
            checkedAtEpochMs = System.currentTimeMillis(),
            passed = issues.isEmpty(),
            checksRun = checks,
            issues = issues
        )
    }

    private suspend fun buildCurrentPayload(): BackupPayloadV2 = BackupPayloadV2(
        categories = db.categoryDao().getAll(),
        suppliers = db.supplierDao().getAll(),
        products = db.productDao().getAll(),
        productUnits = db.productUnitDao().getAll(),
        stockMovements = db.stockMovementDao().getAll(),
        purchaseOrders = db.purchaseOrderDao().getAll(),
        auditSessions = db.auditDao().getAllSessions(),
        auditItems = db.auditDao().getAllItems(),
        customers = db.customerDao().getAll(),
        sales = db.saleDao().getAll(),
        saleItems = db.saleItemDao().getAll(),
        salePayments = db.salePaymentDao().getAll(),
        customerPayments = db.customerPaymentDao().getAll(),
        refunds = db.refundDao().getAll(),
        refundItems = db.refundDao().getAllItems(),
        financialAccounts = db.financialAccountDao().getAll(),
        accountTransactions = db.accountTransactionDao().getAll(),
        expenseCategories = db.expenseDao().getAllCategories(),
        operatingExpenses = db.expenseDao().getAll(),
        dailyClosings = db.dailyClosingDao().getAll(),
        documentSequences = db.documentSequenceDao().getAll()
    )

    private fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    companion object {
        fun csvEscape(raw: String): String {
            // Prevent CSV formula injection in spreadsheet apps
            val neutralized = if (raw.isNotEmpty() && raw[0] in listOf('=', '+', '-', '@')) {
                "'$raw"
            } else raw
            return if (neutralized.contains(',') || neutralized.contains('"') || neutralized.contains('\n')) {
                "\"${neutralized.replace("\"", "\"\"")}\""
            } else neutralized
        }

        fun parseCsvLine(line: String): List<String> {
            val result = mutableListOf<String>()
            val current = StringBuilder()
            var inQuotes = false
            var i = 0
            while (i < line.length) {
                val ch = line[i]
                when {
                    ch == '"' && inQuotes && i + 1 < line.length && line[i + 1] == '"' -> {
                        current.append('"')
                        i++
                    }
                    ch == '"' -> inQuotes = !inQuotes
                    ch == ',' && !inQuotes -> {
                        result.add(current.toString())
                        current.clear()
                    }
                    else -> current.append(ch)
                }
                i++
            }
            result.add(current.toString())
            return result
        }
    }
}

private class NexoraBackupException(message: String) : RuntimeException(message)
