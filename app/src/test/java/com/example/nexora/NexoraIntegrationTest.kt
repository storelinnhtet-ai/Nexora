package com.example.nexora

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.example.nexora.data.db.NexoraDatabase
import com.example.nexora.data.db.PriceTier
import com.example.nexora.data.media.ImageStorageHelper
import com.example.nexora.data.repo.BackupAndToolsRepository
import com.example.nexora.data.repo.CheckoutLineRequest
import com.example.nexora.data.repo.FinanceRepository
import com.example.nexora.data.repo.InventoryRepository
import com.example.nexora.data.repo.PaymentLegRequest
import com.example.nexora.data.repo.RefundLineRequest
import com.example.nexora.data.repo.SalesRepository
import com.example.nexora.domain.NexoraError
import com.example.nexora.domain.NexoraResult
import com.example.nexora.platform.EscPosRasterEncoder
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NexoraIntegrationTest {

    private lateinit var context: Context
    private lateinit var db: NexoraDatabase
    private lateinit var invRepo: InventoryRepository
    private lateinit var salesRepo: SalesRepository
    private lateinit var finRepo: FinanceRepository
    private lateinit var backupRepo: BackupAndToolsRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(object : androidx.room.RoomDatabase.Callback() {
                override fun onCreate(sqDb: SupportSQLiteDatabase) {
                    super.onCreate(sqDb)
                    sqDb.execSQL("PRAGMA foreign_keys = ON;")
                    NexoraDatabase.seedStructuralDefaults(sqDb)
                }
            })
            .build()
        invRepo = InventoryRepository(db)
        salesRepo = SalesRepository(db)
        finRepo = FinanceRepository(db)
        backupRepo = BackupAndToolsRepository(context, db, ImageStorageHelper(context))
    }

    @After
    fun teardown() {
        db.close()
    }

    @Test
    fun `full business lifecycle preserves financial invariants and integrity`() = runTest {
        // 1. Structural accounts exist with zero fake transactions
        val cashStart = db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_ID_CASH)!!
        assertEquals(0L, cashStart.currentBalanceMinor)
        finRepo.saveAccount(NexoraDatabase.ACCOUNT_ID_CASH, "Cash", "CASH", "", 500_000L)

        // 2. Create category, supplier & product
        val cat = (invRepo.saveCategory(null, "Kitchen", "", null) as NexoraResult.Success).data
        val sup = (invRepo.saveSupplier(null, "Shwe Plastic", "09123456", "", "") as NexoraResult.Success).data
        val prod = (invRepo.saveProduct(
            id = null, productCode = "KT-01", barcode = "8850001", name = "Food Box",
            categoryId = cat.id, supplierId = sup.id, baseUnitName = "pcs",
            purchasePriceMinor = 1_000L, retailPriceMinor = 2_000L, wholesalePriceMinor = 1_700L,
            openingStockMilli = 10_000L, lowStockThresholdMilli = 3_000L, imagePath = null, note = ""
        ) as NexoraResult.Success).data

        // Duplicate barcode must be rejected
        val dupRes = invRepo.saveProduct(
            id = null, productCode = "KT-02", barcode = "8850001", name = "Other Box",
            categoryId = cat.id, supplierId = sup.id, baseUnitName = "pcs",
            purchasePriceMinor = 500L, retailPriceMinor = 900L, wholesalePriceMinor = 800L,
            openingStockMilli = 0L, lowStockThresholdMilli = 2_000L, imagePath = null, note = ""
        )
        assertTrue(dupRes is NexoraResult.Failure && dupRes.error is NexoraError.DuplicateBarcode)

        // 3. Purchase stock-in (5 pcs @ 1,000 = 5,000 paid Cash — NOT operating expense)
        val poRes = invRepo.recordPurchaseStockIn(prod.id, sup.id, 5_000L, 1_000L, 5_000L, NexoraDatabase.ACCOUNT_ID_CASH, "Restock")
        assertTrue(poRes is NexoraResult.Success)

        // 4. Split-payment checkout (4 pcs @ 2,000 = 8,000: 5,000 Cash + 3,000 KBZPay)
        val reqId = "checkout-req-001"
        val saleRes = salesRepo.completeCheckout(
            clientRequestId = reqId,
            customerId = null,
            priceTier = PriceTier.RETAIL,
            lines = listOf(CheckoutLineRequest(prod.id, "pcs", 1_000L, 4_000L, 2_000L, 0L, PriceTier.RETAIL)),
            orderDiscountMinor = 0L,
            taxEnabled = false, taxRateBps = 0L, taxInclusive = false,
            paymentLegs = listOf(
                PaymentLegRequest(NexoraDatabase.ACCOUNT_ID_CASH, 5_000L),
                PaymentLegRequest(NexoraDatabase.ACCOUNT_ID_KBZ, 3_000L)
            ),
            note = ""
        ) as NexoraResult.Success
        val sale = saleRes.data.sale
        assertEquals(8_000L, sale.totalMinor)
        assertEquals(4_000L, sale.totalCostSnapshotMinor)

        // Idempotency: re-submitting same clientRequestId returns same receipt without double deduction
        val dupCheckout = salesRepo.completeCheckout(
            clientRequestId = reqId,
            customerId = null,
            priceTier = PriceTier.RETAIL,
            lines = listOf(CheckoutLineRequest(prod.id, "pcs", 1_000L, 4_000L, 2_000L, 0L, PriceTier.RETAIL)),
            orderDiscountMinor = 0L,
            taxEnabled = false, taxRateBps = 0L, taxInclusive = false,
            paymentLegs = listOf(PaymentLegRequest(NexoraDatabase.ACCOUNT_ID_CASH, 8_000L)),
            note = ""
        ) as NexoraResult.Success
        assertEquals(sale.id, dupCheckout.data.sale.id)
        assertEquals(11_000L, db.productDao().getById(prod.id)!!.stockQtyMilli)

        // 5. Partial refund (1 pc restocked -> refund 2,000, COGS reversed 1,000)
        val itemId = saleRes.data.items.first().id
        val refRes = salesRepo.processRefund(
            saleId = sale.id,
            lines = listOf(RefundLineRequest(itemId, 1_000L)),
            refundAccountId = NexoraDatabase.ACCOUNT_ID_CASH,
            restockItems = true,
            reason = "Defective latch"
        )
        assertTrue(refRes is NexoraResult.Success)
        assertEquals(12_000L, db.productDao().getById(prod.id)!!.stockQtyMilli)

        // 6. Operating expense (electricity 500 MMK)
        val expRes = finRepo.recordOperatingExpense("exp_electric", NexoraDatabase.ACCOUNT_ID_CASH, "Electricity", 500L, "")
        assertTrue(expRes is NexoraResult.Success)

        // 7. Transfer conservation law (10,000 Cash -> WavePay)
        val totalBefore = db.financialAccountDao().getAll().sumOf { it.currentBalanceMinor }
        val trRes = finRepo.transferBetweenAccounts(NexoraDatabase.ACCOUNT_ID_CASH, NexoraDatabase.ACCOUNT_ID_WAVE, 10_000L, "Top-up")
        assertTrue(trRes is NexoraResult.Success)
        val totalAfter = db.financialAccountDao().getAll().sumOf { it.currentBalanceMinor }
        assertEquals(totalBefore, totalAfter)

        // 8. Verify P&L isolates supplier purchase (5,000) from Operating Expenses (500)
        val report = finRepo.computePeriodReport(0L, System.currentTimeMillis() + 10_000L)
        assertEquals(8_000L, report.profitLoss.totalSalesMinor)
        assertEquals(2_000L, report.profitLoss.refundsMinor)
        assertEquals(6_000L, report.profitLoss.netSalesMinor)
        assertEquals(3_000L, report.profitLoss.cogsMinor) // 4,000 sold - 1,000 restocked
        assertEquals(3_000L, report.profitLoss.grossProfitMinor)
        assertEquals(500L, report.profitLoss.operatingExpensesMinor) // Supplier payment excluded!
        assertEquals(2_500L, report.profitLoss.netProfitMinor)

        // 9. Z Report closing & Data Integrity Checker
        val zRes = finRepo.commitZReport(
            countedCashMinor = db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_ID_CASH)!!.currentBalanceMinor,
            varianceNote = "Balanced"
        )
        assertTrue(zRes is NexoraResult.Success)
        assertEquals(0L, (zRes as NexoraResult.Success).data.varianceMinor)

        val integrity = backupRepo.verifyDataIntegrity()
        assertTrue("Expected integrity pass, got ${integrity.issues}", integrity.passed)
    }

    @Test
    fun `esc pos raster encoder frames bitmap correctly`() {
        val bmp = Bitmap.createBitmap(16, 4, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.WHITE)
        bmp.setPixel(0, 0, Color.BLACK)
        val bytes = EscPosRasterEncoder.encodeBitmap(bmp, 16)
        // ESC @ header
        assertEquals(0x1B.toByte(), bytes[0])
        assertEquals(0x40.toByte(), bytes[1])
        // GS v 0 m header
        assertEquals(0x1D.toByte(), bytes[2])
        assertEquals(0x76.toByte(), bytes[3])
        assertEquals(0x30.toByte(), bytes[4])
        assertEquals(0x00.toByte(), bytes[5])
        // First pixel black => MSB set (0x80) at offset 10
        assertEquals(0x80.toByte(), bytes[10])
    }
}
