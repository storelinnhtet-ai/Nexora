package com.nexora.pos.phase10

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.common.BackupFailureReason
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.backup.BackupV2Repository
import com.nexora.pos.core.data.inventory.CatalogAndInventoryRepository
import com.nexora.pos.core.data.migration.LegacyMigrationRepository
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.datastore.SettingsStore
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BackupV2AndMigrationV2Test {

    private lateinit var context: Context
    private lateinit var db: NexoraDatabase
    private lateinit var settingsStore: SettingsStore
    private lateinit var clock: Clock
    private lateinit var ids: IdGenerator
    private lateinit var logger: LocalRingBufferLogger
    private lateinit var imagesDir: File
    private lateinit var backupRepo: BackupV2Repository
    private lateinit var inventoryRepo: CatalogAndInventoryRepository
    private lateinit var salesRepo: SalesRepository
    private lateinit var tempDir: File
    private val seq = AtomicLong(1L)
    private val nowMs = 1_735_100_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempDir = File(context.cacheDir, "p10_test_${System.nanoTime()}").apply { mkdirs() }
        imagesDir = File(tempDir, "images").apply { mkdirs() }

        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase

        clock = object : Clock { override fun nowEpochMs(): Long = nowMs }
        ids = object : IdGenerator { override fun nextId(): String = "p10_${seq.getAndIncrement()}" }
        logger = LocalRingBufferLogger(isDebug = true, clock = clock)
        settingsStore = SettingsStore(context)
        backupRepo = BackupV2Repository(context, db, settingsStore, clock, imagesDir)
        inventoryRepo = CatalogAndInventoryRepository(db, clock, ids, logger)
        salesRepo = SalesRepository(db, clock, ids, logger)
    }

    @After
    fun tearDown() {
        if (db.isOpen) db.close()
        tempDir.deleteRecursively()
    }

    @Test
    fun `backup V2 export and restore round-trips data, settings, and images cleanly`() = runBlocking {
        // Seed sample business data + product image
        val imgFile = File(imagesDir, "products/tea.png").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8))
        }
        settingsStore.setLanguage("en")
        settingsStore.updateBusinessProfile("NEXORA Test Shop", "Mini Mart", "09123456", "Yangon", "Thank you")

        val catId = (inventoryRepo.saveCategory(null, "Beverages") as NexoraResult.Success).value
        val prodId = (inventoryRepo.saveProduct(
            existingId = null,
            productCode = "TEA-01",
            barcode = "88500001",
            name = "Green Tea",
            categoryId = catId,
            supplierId = null,
            baseUnitName = "bottle",
            lastPurchaseCost = MoneyMinor(500L),
            retailPrice = MoneyMinor(1000L),
            wholesalePrice = MoneyMinor(800L),
            lowStockThreshold = QtyMilli.ofWhole(5),
            openingStock = QtyMilli.ofWhole(20),
            imagePath = "products/tea.png"
        ) as NexoraResult.Success).value

        val saleRes = salesRepo.completeSale(
            clientRequestId = "bk-sale-1",
            customerId = null,
            priceTier = PriceTier.RETAIL,
            lines = listOf(SaleRequestLine(prodId, "bottle", QtyMilli.ONE.value, QtyMilli.ofWhole(2), MoneyMinor(1000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            orderDiscount = MoneyMinor.ZERO,
            taxEnabled = false,
            taxRate = RateBps(0L),
            taxInclusive = false,
            paymentLegs = listOf(SalePaymentLeg("acct_cash", MoneyMinor(2000L))),
            costingPolicy = CostingPolicy.WAC,
            allowNegativeStock = false
        )
        assertTrue(saleRes is NexoraResult.Success)

        val baos = ByteArrayOutputStream()
        val exportRes = backupRepo.exportBackupV2ToStream(baos)
        assertTrue("Export failed: $exportRes", exportRes is NexoraResult.Success)
        val zipBytes = baos.toByteArray()
        assertTrue(zipBytes.isNotEmpty())

        // Verify manifest contains no secrets and recorded the image checksum
        val manifest = (exportRes as NexoraResult.Success).value
        assertEquals(2, manifest.formatVersion)
        assertEquals(1, manifest.dbSchemaVersion)
        assertEquals("fc16e957fbabe232b9a861ec4360c93c", manifest.schemaIdentityHash)
        assertTrue(manifest.imageChecksums.containsKey("products/tea.png"))

        // Inspect preview before restore
        val previewRes = backupRepo.inspectBackupBytes(zipBytes)
        assertTrue(previewRes is NexoraResult.Success)
        val preview = (previewRes as NexoraResult.Success).value
        assertEquals(2, preview.sourceFormatVersion)
        assertEquals(1, preview.imageCount)
        assertTrue(preview.hasSettings)

        // Change local settings so restore must replace them with the backup snapshot.
        settingsStore.setLanguage("my")
        settingsStore.updateBusinessProfile("Current Shop", "", "", "", "")

        // Wipe image & restore into a fresh in-memory DB
        imgFile.delete()
        assertFalse(imgFile.exists())
        val freshDb = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        freshDb.openHelper.writableDatabase
        try {
            val freshImages = File(tempDir, "restored_images").apply { mkdirs() }
            val freshRepo = BackupV2Repository(context, freshDb, settingsStore, clock, freshImages)
            val restoreRes = freshRepo.restoreBackupFromBytes(zipBytes)
            assertTrue("Restore failed: $restoreRes", restoreRes is NexoraResult.Success)
            val summary = (restoreRes as NexoraResult.Success).value
            assertEquals(1, summary.imagesRestored)
            assertTrue(File(freshImages, "products/tea.png").isFile)
            assertEquals(1, freshDb.productDao().observeAllIncludingDeleted().first().size)
            assertEquals(1, freshDb.saleDao().observeAll().first().size)
            assertEquals(2000L, freshDb.financialAccountDao().getById("acct_cash")!!.currentBalanceMinor)
            assertEquals(18_000L, freshDb.productDao().getById(prodId)!!.stockQtyMilli)
            val restoredSettings = settingsStore.settingsFlow.first()
            assertEquals("en", restoredSettings.languageTag)
            assertEquals("NEXORA Test Shop", restoredSettings.businessName)
            assertEquals("09123456", restoredSettings.businessPhone)
        } finally {
            freshDb.close()
        }
    }

    @Test
    fun `backup with a different schema identity is rejected before database mutation`() = runBlocking {
        val catId = (inventoryRepo.saveCategory(null, "KeepOriginal") as NexoraResult.Success).value
        val baos = ByteArrayOutputStream()
        assertTrue(backupRepo.exportBackupV2ToStream(baos) is NexoraResult.Success)

        val altered = ByteArrayOutputStream()
        ZipInputStream(ByteArrayInputStream(baos.toByteArray())).use { zis ->
            ZipOutputStream(altered).use { zos ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val bytes = zis.readBytes()
                    zos.putNextEntry(ZipEntry(entry.name))
                    if (entry.name == "manifest.json") {
                        val manifest = JSONObject(String(bytes, Charsets.UTF_8))
                        manifest.put("schemaIdentityHash", "00000000000000000000000000000000")
                        zos.write(manifest.toString().toByteArray(Charsets.UTF_8))
                    } else {
                        zos.write(bytes)
                    }
                    zos.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }

        val result = backupRepo.restoreBackupFromBytes(altered.toByteArray())
        assertTrue(result is NexoraResult.Failure)
        assertEquals(
            BackupFailureReason.UNSUPPORTED_VERSION,
            ((result as NexoraResult.Failure).error as NexoraError.BackupValidationError).reason
        )
        assertEquals("KeepOriginal", db.categoryDao().getById(catId)!!.name)
    }

    @Test
    fun `tampered checksum and zip slip path traversal are rejected without mutating DB`() = runBlocking {
        val catId = (inventoryRepo.saveCategory(null, "Original") as NexoraResult.Success).value
        val baos = ByteArrayOutputStream()
        assertTrue(backupRepo.exportBackupV2ToStream(baos) is NexoraResult.Success)
        val validZip = baos.toByteArray()

        // 1) Tamper data.json without updating manifest SHA-256
        val tamperedBaos = ByteArrayOutputStream()
        ZipInputStream(ByteArrayInputStream(validZip)).use { zis ->
            ZipOutputStream(tamperedBaos).use { zos ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val content = zis.readBytes()
                    zos.putNextEntry(ZipEntry(entry.name))
                    if (entry.name == "data.json") {
                        zos.write(String(content).replace("Original", "Tampered").toByteArray())
                    } else {
                        zos.write(content)
                    }
                    zos.closeEntry()
                    entry = zis.nextEntry
                }
            }
        }
        val tamperRes = backupRepo.restoreBackupFromBytes(tamperedBaos.toByteArray())
        assertTrue(tamperRes is NexoraResult.Failure)
        assertEquals(
            BackupFailureReason.CHECKSUM_FAIL,
            ((tamperRes as NexoraResult.Failure).error as NexoraError.BackupValidationError).reason
        )
        assertEquals("Original", db.categoryDao().getById(catId)!!.name)

        // 2) Inject ZIP-slip path-traversal entry
        val slipBaos = ByteArrayOutputStream()
        ZipInputStream(ByteArrayInputStream(validZip)).use { zis ->
            ZipOutputStream(slipBaos).use { zos ->
                var entry = zis.nextEntry
                while (entry != null) {
                    zos.putNextEntry(ZipEntry(entry.name))
                    zos.write(zis.readBytes())
                    zos.closeEntry()
                    entry = zis.nextEntry
                }
                zos.putNextEntry(ZipEntry("images/../../evil.txt"))
                zos.write("pwn".toByteArray())
                zos.closeEntry()
            }
        }
        val slipRes = backupRepo.inspectBackupBytes(slipBaos.toByteArray())
        assertTrue(slipRes is NexoraResult.Failure)
        assertEquals("Original", db.categoryDao().getById(catId)!!.name)
    }

    @Test
    fun `backup rejects image entries without a unique manifest checksum`() = runBlocking {
        val catId = (inventoryRepo.saveCategory(null, "KeepOriginal") as NexoraResult.Success).value
        val baos = ByteArrayOutputStream()
        assertTrue(backupRepo.exportBackupV2ToStream(baos) is NexoraResult.Success)

        val altered = ByteArrayOutputStream()
        ZipInputStream(ByteArrayInputStream(baos.toByteArray())).use { zis ->
            ZipOutputStream(altered).use { zos ->
                var entry = zis.nextEntry
                while (entry != null) {
                    zos.putNextEntry(ZipEntry(entry.name))
                    zos.write(zis.readBytes())
                    zos.closeEntry()
                    entry = zis.nextEntry
                }
                zos.putNextEntry(ZipEntry("images/products/unverified.jpg"))
                zos.write(byteArrayOf(1, 2, 3, 4))
                zos.closeEntry()
            }
        }

        val inspect = backupRepo.inspectBackupBytes(altered.toByteArray())
        assertTrue("Unchecksummed image must be rejected: $inspect", inspect is NexoraResult.Failure)
        val restore = backupRepo.restoreBackupFromBytes(altered.toByteArray())
        assertTrue("Unchecksummed image must not be restored: $restore", restore is NexoraResult.Failure)
        assertEquals("KeepOriginal", db.categoryDao().getById(catId)!!.name)
    }

    @Test
    fun `restore rollback leaves existing database completely intact on mid-transaction failure`() = runBlocking {
        val origCat = (inventoryRepo.saveCategory(null, "KeepMe") as NexoraResult.Success).value
        val baos = ByteArrayOutputStream()
        assertTrue(backupRepo.exportBackupV2ToStream(baos) is NexoraResult.Success)
        val zipBytes = baos.toByteArray()

        // Mutate live DB to a distinct state that must survive rollback
        inventoryRepo.saveCategory(origCat, "LiveState")
        inventoryRepo.saveCategory(null, "SecondLive")

        val res = backupRepo.restoreBackupFromBytes(
            rawBytes = zipBytes,
            beforeCommitHookForTest = { throw IllegalStateException("simulated failure") }
        )
        assertTrue(res is NexoraResult.Failure)
        val cats = db.categoryDao().observeAll().first()
        assertEquals(2, cats.size)
        assertTrue(cats.any { it.name == "LiveState" })
        assertTrue(cats.any { it.name == "SecondLive" })
    }

    @Test
    fun `backup V1 JSON backward compatibility imports cleanly with integer Long values`() = runBlocking {
        val v1Json = JSONObject()
            .put("version", 1)
            .put(
                "categories",
                JSONArray().put(
                    JSONObject().put("id", "c1").put("name", "V1 Snacks").put("createdAtEpochMs", nowMs).put("updatedAtEpochMs", nowMs)
                )
            )
            .put(
                "products",
                JSONArray().put(
                    JSONObject()
                        .put("id", "p1")
                        .put("productCode", "SNK-1")
                        .put("name", "Chips")
                        .put("categoryId", "c1")
                        .put("baseUnitName", "pack")
                        .put("purchasePriceMinor", 300L)
                        .put("retailPriceMinor", 500L)
                        .put("wholesalePriceMinor", 450L)
                        .put("stockQtyMilli", 10_000L)
                        .put("lowStockThresholdMilli", 2_000L)
                        .put("createdAtEpochMs", nowMs)
                        .put("updatedAtEpochMs", nowMs)
                )
            )
            .toString()
            .toByteArray(Charsets.UTF_8)

        val previewRes = backupRepo.inspectBackupBytes(v1Json)
        assertTrue("V1 inspect failed: $previewRes", previewRes is NexoraResult.Success)
        assertEquals(1, (previewRes as NexoraResult.Success).value.sourceFormatVersion)

        val restoreRes = backupRepo.restoreBackupFromBytes(v1Json)
        assertTrue("V1 restore failed: $restoreRes", restoreRes is NexoraResult.Success)
        val prod = db.productDao().getById("p1")
        assertNotNull(prod)
        assertEquals(300L, prod!!.avgCostMinor)
        assertEquals(500L, prod.retailPriceMinor)
        assertEquals(10_000L, prod.stockQtyMilli)
    }

    @Test
    fun `legacy migration reads source read-only, keeps SHA-256 unchanged, maps entities, and is idempotent`() = runBlocking {
        val legacyFile = File(tempDir, "nexora_pos.db")
        createMinimalLegacyDb(legacyFile)
        val shaBefore = sha256(legacyFile)

        val migrator = LegacyMigrationRepository(
            context = context,
            destDb = db,
            settingsStore = settingsStore,
            clock = clock,
            legacyDbFileOverride = legacyFile,
            legacyPrefsFileOverride = File(tempDir, "missing.preferences_pb")
        )

        val inspectRes = migrator.inspectLegacyDatabase()
        assertTrue("Inspect failed: $inspectRes", inspectRes is NexoraResult.Success)
        val preview = (inspectRes as NexoraResult.Success).value
        assertTrue(preview.legacyDbExists)
        assertEquals(shaBefore, preview.sourceSha256)
        assertTrue(preview.totalToImport > 0)

        // Execute migration
        val execRes = migrator.executeMigration(includePreferences = false)
        assertTrue("Migration failed: $execRes", execRes is NexoraResult.Success)
        val report = (execRes as NexoraResult.Success).value
        assertTrue("Source legacy DB file must remain byte-for-byte unchanged", report.sourceUnchanged)
        assertEquals(shaBefore, sha256(legacyFile))
        assertTrue(legacyFile.isFile)

        // Verify mapped data inside clean DB
        val migratedProduct = db.productDao().getById("leg_p1")
        assertNotNull(migratedProduct)
        assertEquals(1200L, migratedProduct!!.avgCostMinor)
        assertEquals(1200L, migratedProduct.lastPurchaseCostMinor)
        val migratedCustomer = db.customerDao().getById("leg_cust1")
        assertNotNull(migratedCustomer)
        assertEquals(null, migratedCustomer!!.creditLimitMinor)
        assertEquals(true, migratedCustomer.allowCredit)
        val migratedSale = db.saleDao().getById("leg_s1")
        assertNotNull(migratedSale)
        assertEquals("PARTIAL_REFUND", migratedSale!!.status)
        assertEquals(1, db.expenseDao().observeAll().first().size)

        // Re-running migration MUST be strictly idempotent and insert 0 duplicates
        val rerunRes = migrator.executeMigration(includePreferences = false)
        assertTrue(rerunRes is NexoraResult.Success)
        val rerun = (rerunRes as NexoraResult.Success).value
        assertTrue(rerun.alreadyCompletedPreviously)
        assertEquals(1, db.productDao().observeAllIncludingDeleted().first().size)
        assertEquals(1, db.saleDao().observeAll().first().size)
        assertEquals(1, db.expenseDao().observeAll().first().size)
        assertEquals(shaBefore, sha256(legacyFile))
    }

    private fun createMinimalLegacyDb(file: File) {
        val ldb = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            ldb.execSQL(
                "CREATE TABLE categories (id TEXT PRIMARY KEY, name TEXT NOT NULL, description TEXT NOT NULL, imagePath TEXT, isArchived INTEGER NOT NULL, sortOrder INTEGER NOT NULL, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL)"
            )
            ldb.execSQL(
                "CREATE TABLE products (id TEXT PRIMARY KEY, productCode TEXT NOT NULL, barcode TEXT, name TEXT NOT NULL, categoryId TEXT NOT NULL, supplierId TEXT, baseUnitName TEXT NOT NULL, currencyCode TEXT NOT NULL, purchasePriceMinor INTEGER NOT NULL, retailPriceMinor INTEGER NOT NULL, wholesalePriceMinor INTEGER NOT NULL, stockQtyMilli INTEGER NOT NULL, lowStockThresholdMilli INTEGER NOT NULL, imagePath TEXT, note TEXT NOT NULL, isArchived INTEGER NOT NULL, isDeleted INTEGER NOT NULL, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL)"
            )
            ldb.execSQL(
                "CREATE TABLE customers (id TEXT PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL, address TEXT NOT NULL, note TEXT NOT NULL, currencyCode TEXT NOT NULL, creditLimitMinor INTEGER NOT NULL, receivableMinor INTEGER NOT NULL, isArchived INTEGER NOT NULL, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL)"
            )
            ldb.execSQL(
                "CREATE TABLE financial_accounts (id TEXT PRIMARY KEY, name TEXT NOT NULL, type TEXT NOT NULL, accountNumber TEXT NOT NULL, currencyCode TEXT NOT NULL, openingBalanceMinor INTEGER NOT NULL, currentBalanceMinor INTEGER NOT NULL, isSystem INTEGER NOT NULL, isActive INTEGER NOT NULL, createdAtEpochMs INTEGER NOT NULL, updatedAtEpochMs INTEGER NOT NULL)"
            )
            ldb.execSQL(
                "CREATE TABLE sales (id TEXT PRIMARY KEY, receiptNo TEXT NOT NULL, clientRequestId TEXT NOT NULL, customerId TEXT, customerNameSnapshot TEXT, priceTier TEXT NOT NULL, currencyCode TEXT NOT NULL, subtotalMinor INTEGER NOT NULL, orderDiscountMinor INTEGER NOT NULL, taxRateBps INTEGER NOT NULL, taxInclusive INTEGER NOT NULL, taxMinor INTEGER NOT NULL, totalMinor INTEGER NOT NULL, paidMinor INTEGER NOT NULL, dueMinor INTEGER NOT NULL, totalCostSnapshotMinor INTEGER NOT NULL, status TEXT NOT NULL, note TEXT NOT NULL, soldAtEpochMs INTEGER NOT NULL)"
            )
            ldb.execSQL(
                "CREATE TABLE sale_items (id TEXT PRIMARY KEY, saleId TEXT NOT NULL, productId TEXT NOT NULL, productNameSnapshot TEXT NOT NULL, productCodeSnapshot TEXT NOT NULL, unitNameSnapshot TEXT NOT NULL, conversionFactorMilli INTEGER NOT NULL, qtyMilli INTEGER NOT NULL, baseQtyMilli INTEGER NOT NULL, refundedBaseQtyMilli INTEGER NOT NULL, unitPriceSnapshotMinor INTEGER NOT NULL, unitCostSnapshotMinor INTEGER NOT NULL, lineDiscountMinor INTEGER NOT NULL, lineTotalMinor INTEGER NOT NULL, lineCogsSnapshotMinor INTEGER NOT NULL, priceTier TEXT NOT NULL)"
            )
            ldb.execSQL(
                "CREATE TABLE expense_categories (id TEXT PRIMARY KEY, name TEXT NOT NULL, isSystem INTEGER NOT NULL)"
            )
            ldb.execSQL(
                "CREATE TABLE operating_expenses (id TEXT PRIMARY KEY, categoryId TEXT NOT NULL, accountId TEXT NOT NULL, title TEXT NOT NULL, amountMinor INTEGER NOT NULL, currencyCode TEXT NOT NULL, note TEXT NOT NULL, clientRequestId TEXT NOT NULL, expenseAtEpochMs INTEGER NOT NULL)"
            )

            ldb.insert("categories", null, ContentValues().apply {
                put("id", "leg_c1"); put("name", "Legacy Cat"); put("description", "")
                put("isArchived", 0); put("sortOrder", 0); put("createdAtEpochMs", nowMs); put("updatedAtEpochMs", nowMs)
            })
            ldb.insert("products", null, ContentValues().apply {
                put("id", "leg_p1"); put("productCode", "LP-1"); put("name", "Legacy Rice"); put("categoryId", "leg_c1")
                put("baseUnitName", "bag"); put("currencyCode", "MMK"); put("purchasePriceMinor", 1200L)
                put("retailPriceMinor", 2000L); put("wholesalePriceMinor", 1800L); put("stockQtyMilli", 5000L)
                put("lowStockThresholdMilli", 1000L); put("note", ""); put("isArchived", 0); put("isDeleted", 0)
                put("createdAtEpochMs", nowMs); put("updatedAtEpochMs", nowMs)
            })
            ldb.insert("customers", null, ContentValues().apply {
                put("id", "leg_cust1"); put("name", "U Mg"); put("phone", "0999"); put("address", "")
                put("note", ""); put("currencyCode", "MMK"); put("creditLimitMinor", 0L); put("receivableMinor", 500L)
                put("isArchived", 0); put("createdAtEpochMs", nowMs); put("updatedAtEpochMs", nowMs)
            })
            ldb.insert("financial_accounts", null, ContentValues().apply {
                put("id", "acct_cash"); put("name", "Cash"); put("type", "CASH"); put("accountNumber", "")
                put("currencyCode", "MMK"); put("openingBalanceMinor", 10_000L); put("currentBalanceMinor", 10_000L)
                put("isSystem", 1); put("isActive", 1); put("createdAtEpochMs", nowMs); put("updatedAtEpochMs", nowMs)
            })
            ldb.insert("sales", null, ContentValues().apply {
                put("id", "leg_s1"); put("receiptNo", "INV-LEG-1"); put("clientRequestId", "leg-req-1")
                put("customerId", "leg_cust1"); put("customerNameSnapshot", "U Mg"); put("priceTier", "RETAIL")
                put("currencyCode", "MMK"); put("subtotalMinor", 2000L); put("orderDiscountMinor", 0L)
                put("taxRateBps", 0L); put("taxInclusive", 0); put("taxMinor", 0L); put("totalMinor", 2000L)
                put("paidMinor", 1500L); put("dueMinor", 500L); put("totalCostSnapshotMinor", 1200L)
                put("status", "PARTIALLY_REFUNDED"); put("note", ""); put("soldAtEpochMs", nowMs)
            })
            ldb.insert("sale_items", null, ContentValues().apply {
                put("id", "leg_si1"); put("saleId", "leg_s1"); put("productId", "leg_p1")
                put("productNameSnapshot", "Legacy Rice"); put("productCodeSnapshot", "LP-1")
                put("unitNameSnapshot", "bag"); put("conversionFactorMilli", 1000L)
                put("qtyMilli", 1000L); put("baseQtyMilli", 1000L); put("refundedBaseQtyMilli", 0L)
                put("unitPriceSnapshotMinor", 2000L); put("unitCostSnapshotMinor", 1200L)
                put("lineDiscountMinor", 0L); put("lineTotalMinor", 2000L); put("lineCogsSnapshotMinor", 1200L)
                put("priceTier", "RETAIL")
            })
            ldb.insert("expense_categories", null, ContentValues().apply {
                put("id", "leg_ec1"); put("name", "Rent"); put("isSystem", 1)
            })
            ldb.insert("operating_expenses", null, ContentValues().apply {
                put("id", "leg_e1"); put("categoryId", "leg_ec1"); put("accountId", "acct_cash")
                put("title", "Shop Rent"); put("amountMinor", 3000L); put("currencyCode", "MMK")
                put("note", ""); put("clientRequestId", "leg-exp-1"); put("expenseAtEpochMs", nowMs)
            })
        } finally {
            ldb.close()
        }
    }

    private fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(file.readBytes())
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
