package com.nexora.pos.core

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.IdentifierKind
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.inventory.AuditCountInput
import com.nexora.pos.core.data.inventory.CatalogAndInventoryRepository
import com.nexora.pos.core.database.DatabaseSupport
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.YangonTimeBounds
import com.nexora.pos.core.database.entity.DailyClosingEntity
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PurchaseStatus
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.StockMovementType
import com.nexora.pos.core.domain.repository.PurchaseLineRequest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Calendar
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class InventoryRepositoryV2Test {

    private lateinit var db: NexoraDatabase
    private lateinit var repo: CatalogAndInventoryRepository
    private var nextSeq = 1
    private var nowMs = 1_735_000_000_000L

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        db.openHelper.writableDatabase

        val clock = object : Clock { override fun nowEpochMs(): Long = nowMs++ }
        val ids = object : IdGenerator { override fun nextId(): String = "id_${nextSeq++}" }
        repo = CatalogAndInventoryRepository(db, clock, ids, LocalRingBufferLogger(isDebug = true, clock = clock))
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun setAccountBalance(accountId: String, balance: Long) {
        val acct = db.financialAccountDao().getById(accountId)!!
        db.financialAccountDao().update(acct.copy(openingBalanceMinor = balance, currentBalanceMinor = balance))
    }

    // ─── D5: Multi-Item PO, Mixed Units, Partial Payment, Rollback & Guards ──

    @Test
    fun `multi-item PO with mixed units updates WAC, isolates OpEx, trims key, and is idempotent`() = runBlocking {
        setAccountBalance(NexoraDatabase.ACCOUNT_CASH_ID, 200_000L)

        val catId = (repo.saveCategory(null, "Kitchenware") as NexoraResult.Success).value
        val supId = (repo.saveSupplier(null, "Golden Plastics Co.", "091234567") as NexoraResult.Success).value
        val bowlId = (repo.saveProduct(
            null, "KP-01", "8851234567890", "Mixing Bowl", catId, supId, "pcs",
            MoneyMinor(1000L), MoneyMinor(1800L), MoneyMinor(1500L), QtyMilli.ofWhole(5),
            openingStock = QtyMilli.ofWhole(10)
        ) as NexoraResult.Success).value
        val cupId = (repo.saveProduct(
            null, "KP-02", null, "Plastic Cup", catId, supId, "pcs",
            MoneyMinor(200L), MoneyMinor(400L), MoneyMinor(350L), QtyMilli.ofWhole(10),
            openingStock = QtyMilli.ZERO
        ) as NexoraResult.Success).value

        // Bowl: 20 pcs @ 1,300 = 26,000 MMK; Cup: 2 dozen (factor 12_000) @ 3,000/dozen = 6,000 MMK (250/pc)
        // Total = 32,000 MMK; pay 12,000 now, 20,000 payable
        val poRes = repo.receivePurchaseOrder(
            clientRequestId = "  po-multi-1  ",
            supplierId = supId,
            lines = listOf(
                PurchaseLineRequest(bowlId, "pcs", 1_000L, QtyMilli.ofWhole(20), MoneyMinor(1300L)),
                PurchaseLineRequest(cupId, "dozen", 12_000L, QtyMilli.ofWhole(2), MoneyMinor(3000L))
            ),
            paidNow = MoneyMinor(12_000L),
            paymentAccountId = NexoraDatabase.ACCOUNT_CASH_ID,
            costingPolicy = CostingPolicy.WAC,
            note = "Mixed unit restock"
        )
        assertTrue(poRes is NexoraResult.Success)
        val poId = (poRes as NexoraResult.Success).value

        // Idempotency replay without extra spaces matches trimmed key
        val replay = repo.receivePurchaseOrder(
            clientRequestId = "po-multi-1",
            supplierId = supId,
            lines = listOf(PurchaseLineRequest(bowlId, "pcs", 1_000L, QtyMilli.ofWhole(20), MoneyMinor(1300L))),
            paidNow = MoneyMinor(12_000L),
            paymentAccountId = NexoraDatabase.ACCOUNT_CASH_ID,
            costingPolicy = CostingPolicy.WAC
        )
        assertEquals(poId, (replay as NexoraResult.Success).value)

        // Bowl WAC: (10*1000 + 20*1300) / 30 = 1200 MMK
        val bowl = db.productDao().getById(bowlId)!!
        assertEquals(30_000L, bowl.stockQtyMilli)
        assertEquals(1200L, bowl.avgCostMinor)
        assertEquals(1300L, bowl.lastPurchaseCostMinor)
        assertEquals(30_000L, db.stockMovementDao().sumDeltaForProduct(bowlId))

        // Cup: 0 -> 24 pcs @ 250 MMK/pc
        val cup = db.productDao().getById(cupId)!!
        assertEquals(24_000L, cup.stockQtyMilli)
        assertEquals(250L, cup.avgCostMinor)
        assertEquals(250L, cup.lastPurchaseCostMinor)
        assertEquals(24_000L, db.stockMovementDao().sumDeltaForProduct(cupId))

        // Financial integrity: payable == open PO due, OpEx isolated, Cash reduced by 12,000
        assertEquals(20_000L, db.supplierDao().getById(supId)!!.payableMinor)
        val openPos = db.purchaseOrderDao().getOpenForSupplier(supId)
        assertEquals(20_000L, openPos.sumOf { it.dueMinor })
        assertEquals(188_000L, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)

        val txns = db.accountTxnDao().observeForAccount(NexoraDatabase.ACCOUNT_CASH_ID).first()
        assertEquals(1, txns.size)
        assertFalse(txns[0].affectsOperatingExpense)
        assertEquals(AccountTxnType.SUPPLIER_PAYMENT.name, txns[0].txnType)
    }

    @Test
    fun `PO rolls back atomically on mid-transaction failure and enforces deleted-product and balance policies`() = runBlocking {
        setAccountBalance(NexoraDatabase.ACCOUNT_CASH_ID, 5_000L)
        val catId = (repo.saveCategory(null, "Tools") as NexoraResult.Success).value
        val supId = (repo.saveSupplier(null, "Supply One") as NexoraResult.Success).value
        val p1 = (repo.saveProduct(
            null, "TL-1", null, "Broom", catId, supId, "pcs",
            MoneyMinor(1000L), MoneyMinor(2000L), MoneyMinor(1800L), QtyMilli.ofWhole(2),
            openingStock = QtyMilli.ofWhole(5)
        ) as NexoraResult.Success).value
        val pDeleted = (repo.saveProduct(
            null, "TL-DEL", null, "Old Mop", catId, supId, "pcs",
            MoneyMinor(1000L), MoneyMinor(2000L), MoneyMinor(1800L), QtyMilli.ofWhole(2)
        ) as NexoraResult.Success).value
        repo.softDeleteProduct(pDeleted)

        // Line 2 is deleted -> entire PO must roll back (p1 stock stays 5, seq stays 1)
        val delRes = repo.receivePurchaseOrder(
            clientRequestId = "po-rollback-del",
            supplierId = supId,
            lines = listOf(
                PurchaseLineRequest(p1, "pcs", 1_000L, QtyMilli.ofWhole(10), MoneyMinor(1000L)),
                PurchaseLineRequest(pDeleted, "pcs", 1_000L, QtyMilli.ofWhole(2), MoneyMinor(1000L))
            ),
            paidNow = MoneyMinor.ZERO,
            paymentAccountId = null,
            costingPolicy = CostingPolicy.WAC
        )
        assertTrue(delRes is NexoraResult.Failure)
        val delErr = (delRes as NexoraResult.Failure).error as NexoraError.ValidationError
        assertEquals("deleted", delErr.rule)
        assertEquals(5_000L, db.productDao().getById(p1)!!.stockQtyMilli)
        assertEquals(5_000L, db.stockMovementDao().sumDeltaForProduct(p1))
        assertEquals(1L, db.closingAndMetaDao().getSequence(DatabaseSupport.SEQ_PO)!!.nextNumber)

        // Negative account balance policy blocked by default (cash is 5,000, paidNow is 10,000)
        val overpayRes = repo.receivePurchaseOrder(
            clientRequestId = "po-over-acct",
            supplierId = supId,
            lines = listOf(PurchaseLineRequest(p1, "pcs", 1_000L, QtyMilli.ofWhole(10), MoneyMinor(1000L))),
            paidNow = MoneyMinor(10_000L),
            paymentAccountId = NexoraDatabase.ACCOUNT_CASH_ID,
            costingPolicy = CostingPolicy.WAC,
            allowNegativeAccountBalance = false
        )
        assertTrue(overpayRes is NexoraResult.Failure)
        assertEquals(
            "insufficient_account_balance",
            ((overpayRes as NexoraResult.Failure).error as NexoraError.ValidationError).rule
        )

        // paidNow > totalMinor must roll back stock & sequence
        setAccountBalance(NexoraDatabase.ACCOUNT_CASH_ID, 50_000L)
        val exceedRes = repo.receivePurchaseOrder(
            clientRequestId = "po-exceed-total",
            supplierId = supId,
            lines = listOf(PurchaseLineRequest(p1, "pcs", 1_000L, QtyMilli.ofWhole(5), MoneyMinor(1000L))), // 5,000
            paidNow = MoneyMinor(6_000L),
            paymentAccountId = NexoraDatabase.ACCOUNT_CASH_ID,
            costingPolicy = CostingPolicy.WAC
        )
        assertTrue(exceedRes is NexoraResult.Failure)
        assertEquals(
            "exceeds_total",
            ((exceedRes as NexoraResult.Failure).error as NexoraError.ValidationError).rule
        )
        assertEquals(5_000L, db.productDao().getById(p1)!!.stockQtyMilli)
        assertEquals(50_000L, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)

        // Blank clientRequestId rejected
        val blankRes = repo.receivePurchaseOrder(
            "   ", supId, listOf(PurchaseLineRequest(p1, "pcs", 1_000L, QtyMilli.ONE, MoneyMinor(1000L))),
            MoneyMinor.ZERO, null, CostingPolicy.WAC
        )
        assertTrue(blankRes is NexoraResult.Failure)
    }

    // ─── D1: Supplier Return FIFO Payable Allocation & Cash-Back Refund ──────

    @Test
    fun `returnGoodsToSupplier FIFO-allocates PO payables and records SUPPLIER_RETURN_REFUND`() = runBlocking {
        setAccountBalance(NexoraDatabase.ACCOUNT_CASH_ID, 100_000L)
        val catId = (repo.saveCategory(null, "Buckets") as NexoraResult.Success).value
        val supId = (repo.saveSupplier(null, "MyanPlastic") as NexoraResult.Success).value
        val prodId = (repo.saveProduct(
            null, "BK-1", null, "Water Bucket", catId, supId, "pcs",
            MoneyMinor(1000L), MoneyMinor(1800L), MoneyMinor(1500L), QtyMilli.ofWhole(2)
        ) as NexoraResult.Success).value

        // Two unpaid POs: PO1 (10 pcs = 10,000 due), PO2 (5 pcs = 5,000 due) => total payable = 15,000
        val po1Id = (repo.receivePurchaseOrder(
            "po-ret-1", supId,
            listOf(PurchaseLineRequest(prodId, "pcs", 1_000L, QtyMilli.ofWhole(10), MoneyMinor(1000L))),
            MoneyMinor.ZERO, null, CostingPolicy.WAC
        ) as NexoraResult.Success).value
        val po2Id = (repo.receivePurchaseOrder(
            "po-ret-2", supId,
            listOf(PurchaseLineRequest(prodId, "pcs", 1_000L, QtyMilli.ofWhole(5), MoneyMinor(1000L))),
            MoneyMinor.ZERO, null, CostingPolicy.WAC
        ) as NexoraResult.Success).value

        // Return 12 pcs @ 1,000 = 12,000 MMK -> clears PO1 (10,000 -> PAID), reduces PO2 to 3,000 (UNPAID)
        val r1 = repo.returnGoodsToSupplier(
            clientRequestId = "ret-1",
            supplierId = supId,
            productId = prodId,
            baseQty = QtyMilli.ofWhole(12),
            unitCost = MoneyMinor(1000L),
            refundAccountId = null,
            reason = "Cracked rims"
        )
        assertTrue(r1 is NexoraResult.Success)

        val openAfterR1 = db.purchaseOrderDao().getOpenForSupplier(supId)
        assertEquals(1, openAfterR1.size)
        assertEquals(po2Id, openAfterR1[0].id)
        assertEquals(3_000L, openAfterR1[0].dueMinor)
        assertEquals(3_000L, db.supplierDao().getById(supId)!!.payableMinor)
        assertEquals(3_000L, db.productDao().getById(prodId)!!.stockQtyMilli)
        assertEquals(PurchaseStatus.PAID.name, db.purchaseOrderDao().getOpenForSupplier(supId).find { it.id == po1Id }?.status ?: PurchaseStatus.PAID.name)

        // Return 3 pcs @ 2,000 (credit memo value 6,000) -> clears PO2 (3,000), cashBack = 3,000!
        // Missing refund account must FAIL cleanly with ValidationError
        val missingAcct = repo.returnGoodsToSupplier(
            "ret-no-acct", supId, prodId, QtyMilli.ofWhole(3), MoneyMinor(2000L), null, "Cash back needed"
        )
        assertTrue(missingAcct is NexoraResult.Failure)
        assertEquals(
            "required",
            ((missingAcct as NexoraResult.Failure).error as NexoraError.ValidationError).rule
        )
        // Verify rollback kept PO2 due = 3,000 and stock = 3
        assertEquals(3_000L, db.supplierDao().getById(supId)!!.payableMinor)
        assertEquals(3_000L, db.productDao().getById(prodId)!!.stockQtyMilli)

        // Now supply Cash account -> cashBack 3,000 recorded as SUPPLIER_RETURN_REFUND (NOT OTHER_INCOME!)
        val r2 = repo.returnGoodsToSupplier(
            "ret-2", supId, prodId, QtyMilli.ofWhole(3), MoneyMinor(2000L),
            NexoraDatabase.ACCOUNT_CASH_ID, "Final return"
        )
        assertTrue(r2 is NexoraResult.Success)
        assertEquals(0L, db.supplierDao().getById(supId)!!.payableMinor)
        assertEquals(0, db.purchaseOrderDao().getOpenForSupplier(supId).size)
        assertEquals(0L, db.productDao().getById(prodId)!!.stockQtyMilli)
        assertEquals(0L, db.stockMovementDao().sumDeltaForProduct(prodId))
        assertEquals(103_000L, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)

        val txns = db.accountTxnDao().observeForAccount(NexoraDatabase.ACCOUNT_CASH_ID).first()
        assertEquals(1, txns.size)
        assertEquals(AccountTxnType.SUPPLIER_RETURN_REFUND.name, txns[0].txnType)
        assertFalse(txns[0].affectsOperatingExpense)
        assertEquals(3_000L, txns[0].amountMinor)
    }

    @Test
    fun `returnGoodsToSupplier rejects currency mismatch`() = runBlocking {
        val catId = (repo.saveCategory(null, "FX") as NexoraResult.Success).value
        val supId = (repo.saveSupplier(null, "USD Supplier") as NexoraResult.Success).value
        val prodId = (repo.saveProduct(
            null, "FX-1", null, "Imported Tray", catId, supId, "pcs",
            MoneyMinor(1000L), MoneyMinor(2000L), MoneyMinor(1800L), QtyMilli.ONE,
            openingStock = QtyMilli.ofWhole(5)
        ) as NexoraResult.Success).value

        // Force supplier currency to USD to test mismatch guard
        val sup = db.supplierDao().getById(supId)!!
        db.supplierDao().update(sup.copy(currencyCode = "USD"))

        val res = repo.returnGoodsToSupplier(
            "ret-fx", supId, prodId, QtyMilli.ONE, MoneyMinor(1000L), null, "fx"
        )
        assertTrue(res is NexoraResult.Failure)
        assertTrue((res as NexoraResult.Failure).error is NexoraError.CurrencyMismatch)
    }

    // ─── D2: Audit Dedup, Zero-Variance, Idempotency & Closed Period ─────────

    @Test
    fun `commitAuditSession rejects duplicate products, handles zero variance, is idempotent, and blocks closed periods`() = runBlocking {
        val catId = (repo.saveCategory(null, "Dining") as NexoraResult.Success).value
        val p1 = (repo.saveProduct(
            null, "DN-1", null, "Plate", catId, null, "pcs",
            MoneyMinor(400L), MoneyMinor(700L), MoneyMinor(600L), QtyMilli.ofWhole(3),
            openingStock = QtyMilli.ofWhole(5)
        ) as NexoraResult.Success).value
        val p2 = (repo.saveProduct(
            null, "DN-2", null, "Spoon", catId, null, "pcs",
            MoneyMinor(100L), MoneyMinor(200L), MoneyMinor(150L), QtyMilli.ofWhole(3),
            openingStock = QtyMilli.ofWhole(10)
        ) as NexoraResult.Success).value

        // Duplicate productId rejected cleanly (no crash)
        val dupRes = repo.commitAuditSession(
            "aud-dup", "Dup Audit", "",
            listOf(
                AuditCountInput(p1, QtyMilli.ofWhole(4), "a"),
                AuditCountInput(p1, QtyMilli.ofWhole(3), "b")
            )
        )
        assertTrue(dupRes is NexoraResult.Failure)
        assertTrue(
            ((dupRes as NexoraResult.Failure).error as NexoraError.ValidationError).rule.startsWith("duplicate_product")
        )

        // Blank idempotency key rejected
        assertTrue(
            repo.commitAuditSession("  ", "Blank", "", listOf(AuditCountInput(p1, QtyMilli.ofWhole(5), ""))) is NexoraResult.Failure
        )

        // Valid audit with 1 changed item (p1: 5 -> 4, variance -1) and 1 zero-variance item (p2: 10 -> 10)
        val okRes = repo.commitAuditSession(
            "aud-ok-1", "Evening Count", "1 cracked",
            listOf(
                AuditCountInput(p1, QtyMilli.ofWhole(4), "1 cracked"),
                AuditCountInput(p2, QtyMilli.ofWhole(10), "Exact")
            )
        )
        assertTrue(okRes is NexoraResult.Success)
        val sid = (okRes as NexoraResult.Success).value

        // Replay returns identical session ID without double-adjusting p1
        val replay = repo.commitAuditSession(
            " aud-ok-1 ", "Evening Count", "1 cracked",
            listOf(AuditCountInput(p1, QtyMilli.ofWhole(4), "1 cracked"))
        )
        assertEquals(sid, (replay as NexoraResult.Success).value)
        assertEquals(4_000L, db.productDao().getById(p1)!!.stockQtyMilli)
        assertEquals(4_000L, db.stockMovementDao().sumDeltaForProduct(p1))
        assertEquals(10_000L, db.productDao().getById(p2)!!.stockQtyMilli)

        val session = db.auditDao().getSessionById(sid)!!
        assertEquals(2, session.checkedCount)
        assertEquals(-1_000L, session.totalVarianceMilli)
        assertEquals(2, db.auditDao().getItemsForSession(sid).size)

        // Zero-variance item must not create a 0-delta stock movement
        val p2Moves = db.stockMovementDao().observeForProduct(p2).first()
        assertEquals(1, p2Moves.size) // only OPENING_STOCK

        // Closed Z-report period blocks future audit / PO / stock movement
        db.closingAndMetaDao().insertClosing(
            DailyClosingEntity(
                id = "z_1",
                zReportNo = "Z-000001",
                periodStartEpochMs = 0L,
                periodEndEpochMs = nowMs + 100_000L,
                totalSalesMinor = 0L,
                refundsMinor = 0L,
                netSalesMinor = 0L,
                cogsMinor = 0L,
                grossProfitMinor = 0L,
                operatingExpensesMinor = 0L,
                netProfitMinor = 0L,
                expectedCashMinor = 0L,
                countedCashMinor = 0L,
                varianceMinor = 0L,
                salesCount = 0,
                refundCount = 0,
                snapshotJson = "{}",
                closedAtEpochMs = nowMs + 100_000L
            )
        )
        val blockedAudit = repo.commitAuditSession(
            "aud-closed", "After Z", "",
            listOf(AuditCountInput(p1, QtyMilli.ofWhole(4), ""))
        )
        assertTrue(blockedAudit is NexoraResult.Failure)
        assertEquals(
            "closed_period",
            ((blockedAudit as NexoraResult.Failure).error as NexoraError.ValidationError).rule
        )
    }

    // ─── D3: Product Unit Safe Insert / Update / Duplicate / Deleted ─────────

    @Test
    fun `saveProductUnit blocks missing or deleted product, prevents duplicates, and updates safely`() = runBlocking {
        val catId = (repo.saveCategory(null, "Cups") as NexoraResult.Success).value
        val prodId = (repo.saveProduct(
            null, "CP-1", null, "Mug", catId, null, "pcs",
            MoneyMinor(500L), MoneyMinor(900L), MoneyMinor(750L), QtyMilli.ofWhole(5)
        ) as NexoraResult.Success).value

        // Missing product -> NotFound (no crash)
        val missingRes = repo.saveProductUnit(null, "missing-prod", "dozen", 12_000L, MoneyMinor(10_000L), MoneyMinor(8_500L))
        assertTrue(missingRes is NexoraResult.Failure)
        assertTrue((missingRes as NexoraResult.Failure).error is NexoraError.NotFound)

        // Valid insert
        val unitId = (repo.saveProductUnit(
            null, prodId, "Dozen", 12_000L, MoneyMinor(10_000L), MoneyMinor(8_500L)
        ) as NexoraResult.Success).value

        // Case-insensitive duplicate blocked safely (never silently REPLACEs ID)
        val dupRes = repo.saveProductUnit(
            null, prodId, "dozen", 12_000L, MoneyMinor(9_900L), MoneyMinor(8_000L)
        )
        assertTrue(dupRes is NexoraResult.Failure)
        assertTrue((dupRes as NexoraResult.Failure).error is NexoraError.DuplicateIdentifier)
        assertEquals(unitId, db.productUnitDao().getForProduct(prodId).single().id)

        // Explicit update preserves PK
        val updRes = repo.saveProductUnit(
            unitId, prodId, "Dozen", 12_000L, MoneyMinor(10_500L), MoneyMinor(8_800L)
        )
        assertEquals(unitId, (updRes as NexoraResult.Success).value)
        assertEquals(10_500L, db.productUnitDao().getById(unitId)!!.retailPriceMinor)

        // Deleted product blocks adding new units
        repo.softDeleteProduct(prodId)
        val delRes = repo.saveProductUnit(null, prodId, "Box", 24_000L, MoneyMinor(20_000L), MoneyMinor(17_000L))
        assertTrue(delRes is NexoraResult.Failure)
        assertEquals(
            "deleted",
            ((delRes as NexoraResult.Failure).error as NexoraError.ValidationError).rule
        )
    }

    // ─── D4 & D6: Sign Validation, Negative Stock Gate, Case-Insensitive Categories ─

    @Test
    fun `recordStockMovement enforces sign rules and negative stock gating`() = runBlocking {
        val catId = (repo.saveCategory(null, "Jars") as NexoraResult.Success).value
        val prodId = (repo.saveProduct(
            null, "JR-1", null, "Glass Jar", catId, null, "pcs",
            MoneyMinor(600L), MoneyMinor(1100L), MoneyMinor(950L), QtyMilli.ofWhole(3),
            openingStock = QtyMilli.ofWhole(5)
        ) as NexoraResult.Success).value

        // Positive delta on DAMAGED_WRITE_OFF must fail
        val badOut = repo.recordStockMovement(
            "m-bad-out", prodId, StockMovementType.DAMAGED_WRITE_OFF, QtyMilli.ofWhole(2), "wrong sign"
        )
        assertTrue(badOut is NexoraResult.Failure)

        // Negative delta on MANUAL_IN must fail
        val badIn = repo.recordStockMovement(
            "m-bad-in", prodId, StockMovementType.MANUAL_IN, QtyMilli.ofWhole(-2), "wrong sign"
        )
        assertTrue(badIn is NexoraResult.Failure)

        // Blank idempotency key fails
        val blankKey = repo.recordStockMovement(
            "  ", prodId, StockMovementType.MANUAL_IN, QtyMilli.ONE, "blank"
        )
        assertTrue(blankKey is NexoraResult.Failure)

        // Default blocks negative stock
        val blocked = repo.recordStockMovement(
            "m-neg-block", prodId, StockMovementType.MANUAL_OUT, QtyMilli.ofWhole(-8), "too much", allowNegativeStock = false
        )
        assertTrue(blocked is NexoraResult.Failure)
        assertTrue((blocked as NexoraResult.Failure).error is NexoraError.InsufficientStock)

        // Explicit allowNegativeStock permits -8 (5 -> -3)
        val allowed = repo.recordStockMovement(
            "m-neg-allow", prodId, StockMovementType.MANUAL_OUT, QtyMilli.ofWhole(-8), "override", allowNegativeStock = true
        )
        assertTrue(allowed is NexoraResult.Success)
        assertEquals(-3_000L, db.productDao().getById(prodId)!!.stockQtyMilli)
        assertEquals(-3_000L, db.stockMovementDao().sumDeltaForProduct(prodId))
    }

    @Test
    fun `saveCategory blocks case-insensitive duplicate inside transaction`() = runBlocking {
        val c1 = repo.saveCategory(null, "Kitchen")
        assertTrue(c1 is NexoraResult.Success)
        val c2 = repo.saveCategory(null, "kitchen")
        assertTrue(c2 is NexoraResult.Failure)
        assertEquals(IdentifierKind.NAME, ((c2 as NexoraResult.Failure).error as NexoraError.DuplicateIdentifier).kind)
    }

    @Test
    fun `restoreProduct surfaces active barcode collision cleanly`() = runBlocking {
        val catId = (repo.saveCategory(null, "Storage") as NexoraResult.Success).value
        val p1 = (repo.saveProduct(
            null, "ST-1", "999000111222", "Box A", catId, null, "pcs",
            MoneyMinor(500L), MoneyMinor(1000L), MoneyMinor(800L), QtyMilli.ofWhole(2)
        ) as NexoraResult.Success).value

        assertTrue(repo.softDeleteProduct(p1) is NexoraResult.Success)
        assertTrue(
            repo.saveProduct(
                null, "ST-2", "999000111222", "Box B", catId, null, "pcs",
                MoneyMinor(600L), MoneyMinor(1200L), MoneyMinor(950L), QtyMilli.ofWhole(2)
            ) is NexoraResult.Success
        )

        val restoreRes = repo.restoreProduct(p1)
        assertTrue(restoreRes is NexoraResult.Failure)
        val err = (restoreRes as NexoraResult.Failure).error as NexoraError.DuplicateIdentifier
        assertEquals(IdentifierKind.BARCODE, err.kind)
    }

    // ─── Timezone Boundaries (Day / Month / Year in Asia/Yangon) ─────────────

    @Test
    fun `YangonTimeBounds anchors day, month, and year boundaries to UTC+06_30`() {
        val tz = TimeZone.getTimeZone("Asia/Yangon")
        val cal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 23, 0, 15, 0) // 00:15 MMT = 17:45 UTC prior day
            set(Calendar.MILLISECOND, 0)
        }
        val (dStart, dEnd) = YangonTimeBounds.dayBounds(cal.timeInMillis)
        assertTrue(cal.timeInMillis in dStart..dEnd)
        assertEquals(86_399_999L, dEnd - dStart)

        val (mStart, mEnd) = YangonTimeBounds.monthBounds(cal.timeInMillis)
        assertTrue(cal.timeInMillis in mStart..mEnd)
        val msCal = Calendar.getInstance(tz).apply { timeInMillis = mStart }
        val meCal = Calendar.getInstance(tz).apply { timeInMillis = mEnd }
        assertEquals(1, msCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(Calendar.DECEMBER, msCal.get(Calendar.MONTH))
        assertEquals(31, meCal.get(Calendar.DAY_OF_MONTH))

        val (yStart, yEnd) = YangonTimeBounds.yearBounds(cal.timeInMillis)
        assertTrue(cal.timeInMillis in yStart..yEnd)
        val ysCal = Calendar.getInstance(tz).apply { timeInMillis = yStart }
        val yeCal = Calendar.getInstance(tz).apply { timeInMillis = yEnd }
        assertEquals(Calendar.JANUARY, ysCal.get(Calendar.MONTH))
        assertEquals(1, ysCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(Calendar.DECEMBER, yeCal.get(Calendar.MONTH))
        assertEquals(31, yeCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(2026, ysCal.get(Calendar.YEAR))
        assertEquals(2026, yeCal.get(Calendar.YEAR))
    }
}
