package com.nexora.pos.core

import android.content.Context
import android.database.sqlite.SQLiteConstraintException
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.entity.CategoryEntity
import com.nexora.pos.core.database.entity.ProductEntity
import com.nexora.pos.core.database.entity.SaleEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class NexoraDatabaseV2Test {

    private lateinit var db: NexoraDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        // Force creation/callback execution
        db.openHelper.writableDatabase
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `schema_meta and structural zero-balance accounts are seeded on creation`() = runBlocking {
        val metaDao = db.closingAndMetaDao()
        assertEquals("MMK", metaDao.getMeta(NexoraDatabase.META_CURRENCY_CODE))
        assertEquals("0", metaDao.getMeta(NexoraDatabase.META_MINOR_SCALE))
        assertEquals("Asia/Yangon", metaDao.getMeta(NexoraDatabase.META_TIMEZONE_ID))
        assertNotNull(metaDao.getMeta(NexoraDatabase.META_DB_UUID))
        assertNotNull(metaDao.getMeta(NexoraDatabase.META_CREATED_AT))

        val accounts = db.financialAccountDao().getAll()
        assertEquals(3, accounts.size)
        val ids = accounts.map { it.id }.toSet()
        assertTrue(ids.contains(NexoraDatabase.ACCOUNT_CASH_ID))
        assertTrue(ids.contains(NexoraDatabase.ACCOUNT_KBZ_ID))
        assertTrue(ids.contains(NexoraDatabase.ACCOUNT_WAVE_ID))
        assertTrue(accounts.all { it.openingBalanceMinor == 0L && it.currentBalanceMinor == 0L })

        listOf("RECEIPT", "PO", "REFUND", "Z_REPORT").forEach { key ->
            val seq = metaDao.getSequence(key)
            assertNotNull("Expected sequence $key", seq)
            assertEquals(1L, seq?.nextNumber)
        }
    }

    @Test
    fun `partial unique barcode index blocks active duplicates but allows reuse after soft delete`() = runBlocking {
        val now = 1_700_000_000_000L
        db.categoryDao().insert(
            CategoryEntity(id = "cat_1", name = "Kitchen", createdAtEpochMs = now, updatedAtEpochMs = now)
        )

        val p1 = ProductEntity(
            id = "p_1",
            productCode = "SKU-001",
            barcode = "8850000111222",
            name = "Plastic Bowl",
            categoryId = "cat_1",
            baseUnitName = "pcs",
            createdAtEpochMs = now,
            updatedAtEpochMs = now
        )
        db.productDao().insert(p1)

        // Duplicate active barcode must fail
        val p2Dup = p1.copy(id = "p_2", productCode = "SKU-002", name = "Duplicate Bowl")
        var dupFailed = false
        try {
            db.productDao().insert(p2Dup)
        } catch (_: SQLiteConstraintException) {
            dupFailed = true
        }
        assertTrue("Expected SQLiteConstraintException for duplicate active barcode", dupFailed)

        // Soft-delete p1 -> barcode must become reusable
        db.productDao().update(p1.copy(isDeleted = true, updatedAtEpochMs = now + 1000L))
        db.productDao().insert(p2Dup)

        val active = db.productDao().getActiveByBarcode("8850000111222")
        assertNotNull(active)
        assertEquals("p_2", active?.id)
    }

    @Test
    fun `foreign key RESTRICT blocks deleting category referenced by product`() = runBlocking {
        val now = 1_700_000_000_000L
        db.categoryDao().insert(
            CategoryEntity(id = "cat_fk", name = "Storage", createdAtEpochMs = now, updatedAtEpochMs = now)
        )
        db.productDao().insert(
            ProductEntity(
                id = "p_fk",
                productCode = "SKU-FK",
                barcode = null,
                name = "Storage Box",
                categoryId = "cat_fk",
                baseUnitName = "pcs",
                createdAtEpochMs = now,
                updatedAtEpochMs = now
            )
        )

        var restrictFailed = false
        try {
            db.categoryDao().deleteById("cat_fk")
        } catch (_: SQLiteConstraintException) {
            restrictFailed = true
        }
        assertTrue("Expected SQLiteConstraintException from FK RESTRICT", restrictFailed)
    }

    @Test
    fun `clientRequestId uniqueness prevents duplicate sale submissions`() = runBlocking {
        val now = 1_700_000_000_000L
        val sale1 = SaleEntity(
            id = "sale_1",
            receiptNo = "RCP-000001",
            clientRequestId = "req-idem-001",
            priceTier = "RETAIL",
            subtotalMinor = 5000L,
            orderDiscountMinor = 0L,
            taxRateBps = 0L,
            taxInclusive = false,
            taxMinor = 0L,
            totalMinor = 5000L,
            paidMinor = 5000L,
            dueMinor = 0L,
            totalCogsSnapshotMinor = 3000L,
            status = "COMPLETED",
            soldAtEpochMs = now
        )
        db.saleDao().insert(sale1)

        var dupReqFailed = false
        try {
            db.saleDao().insert(sale1.copy(id = "sale_2", receiptNo = "RCP-000002"))
        } catch (_: SQLiteConstraintException) {
            dupReqFailed = true
        }
        assertTrue("Expected SQLiteConstraintException for duplicate clientRequestId", dupReqFailed)
    }
}
