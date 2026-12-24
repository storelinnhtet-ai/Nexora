package com.nexora.pos.core

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.inventory.CatalogAndInventoryRepository
import com.nexora.pos.core.data.receipt.ReceiptRepository
import com.nexora.pos.core.data.receipt.ReceiptTextFormatter
import com.nexora.pos.core.data.receipt.ReceiptType
import com.nexora.pos.core.data.sales.CustomerRepository
import com.nexora.pos.core.data.sales.RefundLineRequest
import com.nexora.pos.core.data.sales.RefundRepository
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.domain.model.AccountType
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import com.nexora.pos.core.export.ReceiptImageExporter
import com.nexora.pos.core.printer.AndroidBluetoothEscPosPrinter
import com.nexora.pos.core.printer.EscPosEncoder
import com.nexora.pos.core.printer.PairedPrinterDevice
import com.nexora.pos.core.printer.PrinterConnectionState
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class ReceiptAndPrinterV2Test {

    private lateinit var context: Context
    private lateinit var db: NexoraDatabase
    private lateinit var inventoryRepo: CatalogAndInventoryRepository
    private lateinit var customerRepo: CustomerRepository
    private lateinit var salesRepo: SalesRepository
    private lateinit var refundRepo: RefundRepository
    private lateinit var receiptRepo: ReceiptRepository
    private var nextSeq = 1
    private var nowMs = 1_735_000_000_000L // 2024-12-24 08:36 MMT approx

    private val defaultSettings = NexoraSettings(
        businessName = "လင်းထက်စတိုး",
        businessDescription = "Household Plastic & Kitchenware",
        businessPhone = "09-440011223",
        businessAddress = "No.12, Main Rd, Yangon",
        receiptFooter = "ကျေးဇူးတင်ပါသည်။"
    )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase

        val clock = object : Clock { override fun nowEpochMs(): Long = nowMs++ }
        val ids = object : IdGenerator { override fun nextId(): String = "id_${nextSeq++}" }
        val logger = LocalRingBufferLogger(isDebug = true, clock = clock)
        inventoryRepo = CatalogAndInventoryRepository(db, clock, ids, logger)
        customerRepo = CustomerRepository(db, clock, ids, logger)
        salesRepo = SalesRepository(db, clock, ids, logger)
        refundRepo = RefundRepository(db, clock, ids, logger)
        receiptRepo = ReceiptRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedSampleSale(): Triple<String, String, String> {
        val catId = (inventoryRepo.saveCategory(null, "Kitchen") as NexoraResult.Success).value
        val prodId = (inventoryRepo.saveProduct(
            null, "KT-100", "8850001001", "ပလတ်စတစ်ဗူး", catId, null, "pcs",
            MoneyMinor(1_000L), MoneyMinor(2_000L), MoneyMinor(1_800L), QtyMilli.ofWhole(5),
            openingStock = QtyMilli.ofWhole(50)
        ) as NexoraResult.Success).value
        val kbzId = (db.financialAccountDao().getAll().first { it.type == AccountType.KBZ_PAY.name }).id
        val custId = (customerRepo.saveCustomer(null, "ဒေါ်မြ", phone = "09-777000111", allowCredit = true) as NexoraResult.Success).value

        // 3 pcs @ 2,000 = 6,000; line disc 500 -> 5,500; order disc 500 -> 5,000; 5% excl tax = 250 -> total 5,250
        // Split tender: Cash 2,000 + KBZPay 1,250 = 3,250 paid, 2,000 credit due, cashTendered = 3,000 -> change 1,000
        val saleId = (salesRepo.completeSale(
            clientRequestId = "rcpt-sale-1",
            customerId = custId,
            priceTier = PriceTier.RETAIL,
            lines = listOf(
                SaleRequestLine(
                    productId = prodId,
                    unitName = "pcs",
                    factorMilli = QtyMilli.ONE.value,
                    qty = QtyMilli.ofWhole(3),
                    unitPrice = MoneyMinor(2_000L),
                    lineDiscount = MoneyMinor(500L),
                    priceTier = PriceTier.RETAIL
                )
            ),
            orderDiscount = MoneyMinor(500L),
            taxEnabled = true,
            taxRate = RateBps.fromWholePercent(5L),
            taxInclusive = false,
            paymentLegs = listOf(
                SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(2_000L)),
                SalePaymentLeg(kbzId, MoneyMinor(1_250L))
            ),
            cashTendered = MoneyMinor(3_000L),
            note = "VIP customer"
        ) as NexoraResult.Success).value

        return Triple(catId, prodId, saleId)
    }

    private fun countRows(table: String): Int =
        db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }

    @Test
    fun `sale receipt preserves immutable snapshot even after product rename and reprice`() = runBlocking {
        val (catId, prodId, saleId) = seedSampleSale()

        // Mutate product name, SKU, and price after sale completed
        val renamed = inventoryRepo.saveProduct(
            prodId, "KT-999-NEW", "8859999999", "NEW RENAMED BOX", catId, null, "box",
            MoneyMinor(3_500L), MoneyMinor(9_900L), MoneyMinor(8_800L), QtyMilli.ofWhole(5)
        )
        assertTrue(renamed is NexoraResult.Success)

        val saleRes = receiptRepo.buildSaleReceipt(saleId, defaultSettings, isReprint = false)
        assertTrue(saleRes is NexoraResult.Success)
        val doc = (saleRes as NexoraResult.Success).value

        assertEquals(ReceiptType.SALE, doc.type)
        assertFalse(doc.isReprint)
        assertTrue(doc.formattedDateTimeYangon.endsWith(" MMT"))
        assertEquals("လင်းထက်စတိုး", doc.businessName)
        assertEquals("09-440011223", doc.businessPhone)
        assertEquals("ဒေါ်မြ", doc.customerName)
        assertEquals(1, doc.lines.size)

        // MUST reflect original historical snapshot, NOT updated product data!
        val line = doc.lines.single()
        assertEquals("ပလတ်စတစ်ဗူး", line.productName)
        assertEquals("KT-100", line.sku)
        assertEquals("pcs", line.unitName)
        assertEquals(2_000L, line.unitPriceMinor)
        assertEquals(500L, line.lineDiscountMinor)
        assertEquals(500L, line.allocatedOrderDiscountMinor)

        assertEquals(5_500L, doc.subtotalMinor)
        assertEquals(500L, doc.orderDiscountMinor)
        assertEquals(250L, doc.taxMinor)
        assertEquals(5_250L, doc.totalMinor)
        assertEquals(2, doc.payments.size)
        assertEquals(3_000L, doc.cashTenderedMinor)
        assertEquals(1_000L, doc.changeMinor)
        assertEquals(2_000L, doc.dueMinor)
        assertEquals(2_000L, doc.customerReceivableBalanceMinor)

        // 58mm vs 80mm text formatter width checks
        val text58 = ReceiptTextFormatter.formatPlainText(doc, paperWidthMm = 58, isBurmese = true)
        val text80 = ReceiptTextFormatter.formatPlainText(doc, paperWidthMm = 80, isBurmese = false)
        assertTrue(text58.contains("=".repeat(32)))
        assertTrue(text80.contains("=".repeat(48)))
        assertTrue(text58.contains("ပလတ်စတစ်ဗူး"))
        assertTrue(text80.contains("SALE RECEIPT"))
        assertTrue(text80.contains("Cash Tendered"))
    }

    @Test
    fun `refund receipt uses immutable snapshot and reprint never mutates database state`() = runBlocking {
        val (catId, prodId, saleId) = seedSampleSale()
        val lineItem = salesRepo.getLineItems(saleId).single()

        val refundId = (refundRepo.processRefund(
            clientRequestId = "rcpt-ref-1",
            saleId = saleId,
            lines = listOf(RefundLineRequest(lineItem.id, QtyMilli.ONE)),
            refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID,
            restockItems = true,
            reason = "Lid cracked"
        ) as NexoraResult.Success).value

        // Mutate product again AFTER refund
        inventoryRepo.saveProduct(
            prodId, "KT-AFTER-REF", null, "MODIFIED AGAIN", catId, null, "pcs",
            MoneyMinor(4_000L), MoneyMinor(12_000L), MoneyMinor(10_000L), QtyMilli.ofWhole(5)
        )

        // Snapshot DB counts & cash balance before reprint calls
        val salesBefore = countRows("sales")
        val refundsBefore = countRows("refunds")
        val paymentsBefore = countRows("payments")
        val txnsBefore = countRows("account_txns")
        val cashBefore = db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor

        val saleReprint = (receiptRepo.buildSaleReceipt(saleId, defaultSettings, isReprint = true) as NexoraResult.Success).value
        val refundReprint = (receiptRepo.buildRefundReceipt(refundId, defaultSettings, isReprint = true) as NexoraResult.Success).value

        assertTrue(saleReprint.isReprint)
        assertTrue(refundReprint.isReprint)
        assertEquals(ReceiptType.REFUND, refundReprint.type)
        assertEquals(saleReprint.receiptNo, refundReprint.originalReceiptNo)
        assertEquals("Lid cracked", refundReprint.refundReason)
        assertEquals("ပလတ်စတစ်ဗူး", refundReprint.lines.single().productName)
        assertEquals("KT-100", refundReprint.lines.single().sku)
        assertEquals(2_000L, refundReprint.lines.single().unitPriceMinor)
        assertEquals(true, refundReprint.lines.single().restocked)
        assertTrue(refundReprint.creditReducedMinor > 0L)

        val textEnReprint = ReceiptTextFormatter.formatPlainText(refundReprint, 80, isBurmese = false)
        assertTrue(textEnReprint.contains("REFUND RECEIPT (REPRINT)"))
        assertTrue(textEnReprint.contains("Restocked"))
        assertTrue(textEnReprint.contains("Credit Reduced"))

        // Verify strictly read-only reprint
        assertEquals(salesBefore, countRows("sales"))
        assertEquals(refundsBefore, countRows("refunds"))
        assertEquals(paymentsBefore, countRows("payments"))
        assertEquals(txnsBefore, countRows("account_txns"))
        assertEquals(cashBefore, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)

        // Missing sale/refund ID returns NotFound
        val missingSale = receiptRepo.buildSaleReceipt("no-such-sale", defaultSettings)
        val missingRefund = receiptRepo.buildRefundReceipt("no-such-refund", defaultSettings)
        assertTrue(missingSale is NexoraResult.Failure && missingSale.error is NexoraError.NotFound)
        assertTrue(missingRefund is NexoraResult.Failure && missingRefund.error is NexoraError.NotFound)
    }

    @Test
    fun `EscPosEncoder detects Burmese, encodes plain text, and builds valid GS v 0 raster bands`() {
        assertTrue(EscPosEncoder.containsBurmese("လင်းထက်စတိုး"))
        assertFalse(EscPosEncoder.containsBurmese("NEXORA POS 58mm"))
        assertEquals(384, EscPosEncoder.dotWidthForPaper(58))
        assertEquals(576, EscPosEncoder.dotWidthForPaper(80))

        val plain = EscPosEncoder.encodePlainText("NEXORA TEST", cutPaper = true)
        assertEquals(0x1B.toByte(), plain[0])
        assertEquals(0x40.toByte(), plain[1])
        assertEquals(0x00.toByte(), plain.last()) // cut terminator

        val bmp = ReceiptImageExporter.renderTextBlockBitmap("လင်းထက်စတိုး\nTOTAL 5,250 MMK", targetWidthPx = 384)
        val raster = try {
            EscPosEncoder.encodeBitmapRaster(bmp, density = 4, maxBandHeight = 64, cutPaper = true)
        } finally {
            bmp.recycle()
        }
        assertTrue(raster.size > 128)
        // Header starts with INIT (1B 40) + ALIGN_CENTER (1B 61 01) + GS v 0 00 (1D 76 30 00)
        assertEquals(0x1B.toByte(), raster[0])
        assertEquals(0x40.toByte(), raster[1])
        assertEquals(0x1D.toByte(), raster[5])
        assertEquals(0x76.toByte(), raster[6])
        assertEquals(0x30.toByte(), raster[7])
        assertEquals(0x00.toByte(), raster[8])
        // Width in bytes for 384 dots = 48 (0x30)
        assertEquals(48.toByte(), raster[9])
        assertEquals(0.toByte(), raster[10])
    }

    @Test
    fun `AndroidBluetoothEscPosPrinter never falsely reports success when disconnected or unavailable`() = runBlocking {
        val printer = AndroidBluetoothEscPosPrinter(context = context, connectTimeoutMs = 200L)
        assertEquals(PrinterConnectionState.DISCONNECTED, printer.connectionState.value)

        val (_, _, saleId) = seedSampleSale()
        val doc = (receiptRepo.buildSaleReceipt(saleId, defaultSettings) as NexoraResult.Success).value

        val printWhileDisconnected = printer.printReceipt(doc, defaultSettings, isBurmese = true)
        assertTrue(printWhileDisconnected is NexoraResult.Failure)
        assertEquals(
            "not_connected",
            ((printWhileDisconnected as NexoraResult.Failure).error as NexoraError.HardwareError).safeDetail
        )

        val testWhileDisconnected = printer.printTestPage(defaultSettings, isBurmese = true)
        assertTrue(testWhileDisconnected is NexoraResult.Failure)

        val connectFail = printer.connect(PairedPrinterDevice("Fake Printer", "INVALID-MAC"))
        assertTrue(connectFail is NexoraResult.Failure)
        assertEquals(PrinterConnectionState.ERROR, printer.connectionState.value)

        printer.disconnect()
        assertEquals(PrinterConnectionState.DISCONNECTED, printer.connectionState.value)
        assertNotNull(printer.listPairedDevices()) // Returns Failure cleanly on Robolectric without BT hardware
    }
}
