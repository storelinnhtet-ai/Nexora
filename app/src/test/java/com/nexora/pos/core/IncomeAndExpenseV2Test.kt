package com.nexora.pos.core

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.finance.ExpenseRepository
import com.nexora.pos.core.data.finance.FinanceAccountRepository
import com.nexora.pos.core.data.finance.IncomeRepository
import com.nexora.pos.core.data.inventory.CatalogAndInventoryRepository
import com.nexora.pos.core.data.sales.CustomerRepository
import com.nexora.pos.core.data.sales.RefundLineRequest
import com.nexora.pos.core.data.sales.RefundRepository
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.DatabaseSupport
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.YangonTimeBounds
import com.nexora.pos.core.database.entity.DailyClosingEntity
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.repository.PurchaseLineRequest
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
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
class IncomeAndExpenseV2Test {

    private lateinit var db: NexoraDatabase
    private lateinit var accountRepo: FinanceAccountRepository
    private lateinit var incomeRepo: IncomeRepository
    private lateinit var expenseRepo: ExpenseRepository
    private lateinit var inventoryRepo: CatalogAndInventoryRepository
    private lateinit var customerRepo: CustomerRepository
    private lateinit var salesRepo: SalesRepository
    private lateinit var refundRepo: RefundRepository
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
        val ids = object : IdGenerator { override fun nextId(): String = "ie_${nextSeq++}" }
        val logger = LocalRingBufferLogger(isDebug = true, clock = clock)
        accountRepo = FinanceAccountRepository(db, clock, ids, logger)
        incomeRepo = IncomeRepository(db, clock, ids, logger)
        expenseRepo = ExpenseRepository(db, clock, ids, logger)
        inventoryRepo = CatalogAndInventoryRepository(db, clock, ids, logger)
        customerRepo = CustomerRepository(db, clock, ids, logger)
        salesRepo = SalesRepository(db, clock, ids, logger)
        refundRepo = RefundRepository(db, clock, ids, logger)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `cash, KBZPay, and WavePay income entries update balances, stay idempotent, and support immutable reversals`() = runBlocking {
        val startMs = nowMs - 10L
        val incCash = (incomeRepo.recordOtherIncome(
            "  inc-cash-1  ", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(10_000L), "Empty carton sales", "Scrap"
        ) as NexoraResult.Success).value
        val incKbz = (incomeRepo.recordOtherIncome(
            "inc-kbz-1", NexoraDatabase.ACCOUNT_KBZ_ID, MoneyMinor(25_000L), "Display rebate", "Rebate"
        ) as NexoraResult.Success).value
        val incWave = (incomeRepo.recordOtherIncome(
            "inc-wave-1", NexoraDatabase.ACCOUNT_WAVE_ID, MoneyMinor(15_000L), "Cashback bonus", "Bonus"
        ) as NexoraResult.Success).value

        // Idempotent retry
        val retry = (incomeRepo.recordOtherIncome(
            "inc-cash-1", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(10_000L), "Empty carton sales"
        ) as NexoraResult.Success).value
        assertEquals(incCash, retry)

        assertEquals(10_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
        assertEquals(25_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_KBZ_ID)!!.currentBalanceMinor)
        assertEquals(15_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_WAVE_ID)!!.currentBalanceMinor)
        assertEquals(50_000L, incomeRepo.sumNetOtherIncome(startMs, nowMs + 100L))

        // Reverse WavePay income with compensating OUT entry (original row preserved)
        val revId = (incomeRepo.reverseOtherIncome("rev-wave-1", incWave, "Duplicate bonus") as NexoraResult.Success).value
        assertNotNull(db.accountTxnDao().getById(incWave))
        assertNotNull(db.accountTxnDao().getById(revId))
        assertEquals(0L, accountRepo.getById(NexoraDatabase.ACCOUNT_WAVE_ID)!!.currentBalanceMinor)
        assertEquals(35_000L, incomeRepo.sumNetOtherIncome(startMs, nowMs + 100L))

        // Second reversal blocked
        val revAgain = incomeRepo.reverseOtherIncome("rev-wave-2", incWave, "Again")
        assertTrue(revAgain is NexoraResult.Failure && revAgain.error is NexoraError.ValidationError)

        // Invalid amount rejected
        val badInc = incomeRepo.recordOtherIncome("inc-bad", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(0L), "Zero")
        assertTrue(badInc is NexoraResult.Failure && badInc.error is NexoraError.ValidationError)

        assertTrue(accountRepo.verifyAllAccountBalances().all { it.balanced })
        assertNotNull(incKbz)
    }

    @Test
    fun `expense recording, insufficient balance rollback, immutable edits, and cancellation work cleanly`() = runBlocking {
        // Seed Cash with 50,000 via Other Income
        val startMs = nowMs - 10L
        incomeRepo.recordOtherIncome("seed-inc", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(50_000L), "Initial float")

        // Custom category + duplicate check
        val catId = (expenseRepo.saveCategory("Shop Internet") as NexoraResult.Success).value
        val dupCat = expenseRepo.saveCategory("shop internet")
        assertTrue(dupCat is NexoraResult.Failure && dupCat.error is NexoraError.DuplicateIdentifier)

        // Insufficient balance rejected and rolls back
        val tooBig = expenseRepo.recordExpense(
            "exp-big", catId, NexoraDatabase.ACCOUNT_CASH_ID, "Annual fiber", MoneyMinor(80_000L)
        )
        assertTrue(tooBig is NexoraResult.Failure && tooBig.error is NexoraError.ValidationError)
        assertEquals(50_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)

        // Valid expense with trimmed clientRequestId
        val expId = (expenseRepo.recordExpense(
            "  exp-net-1  ", catId, NexoraDatabase.ACCOUNT_CASH_ID, "Monthly Fiber", MoneyMinor(20_000L), "Inv #101"
        ) as NexoraResult.Success).value
        val retryId = (expenseRepo.recordExpense(
            "exp-net-1", catId, NexoraDatabase.ACCOUNT_CASH_ID, "Monthly Fiber", MoneyMinor(20_000L)
        ) as NexoraResult.Success).value
        assertEquals(expId, retryId)
        assertEquals(30_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
        assertEquals(20_000L, expenseRepo.sumNetOperatingExpenses(startMs, nowMs + 100L))

        // Edit expense UP from 20,000 -> 25,000 (appends immutable delta OUT 5,000)
        assertTrue(
            expenseRepo.editExpense("exp-edit-1", expId, catId, "Monthly Fiber + Router", MoneyMinor(25_000L), "Adjusted")
                is NexoraResult.Success
        )
        assertEquals(25_000L, expenseRepo.getExpenseById(expId)!!.amountMinor)
        assertEquals(25_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
        assertEquals(25_000L, expenseRepo.sumNetOperatingExpenses(startMs, nowMs + 100L))

        // Edit expense DOWN from 25,000 -> 18,000 (appends immutable delta IN 7,000)
        assertTrue(
            expenseRepo.editExpense("exp-edit-2", expId, catId, "Monthly Fiber", MoneyMinor(18_000L), "Discount")
                is NexoraResult.Success
        )
        assertEquals(32_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
        assertEquals(18_000L, expenseRepo.sumNetOperatingExpenses(startMs, nowMs + 100L))

        // Edit that would overdraft account rejected
        val editTooHigh = expenseRepo.editExpense("exp-edit-bad", expId, catId, "Too high", MoneyMinor(90_000L))
        assertTrue(editTooHigh is NexoraResult.Failure && editTooHigh.error is NexoraError.ValidationError)
        assertEquals(32_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)

        // Cancel expense posts immutable compensating IN reversal (18,000) and preserves original row
        assertFalse(expenseRepo.isExpenseCancelled(expId))
        val revId = (expenseRepo.cancelExpense("exp-cancel-1", expId, "Entered wrong store") as NexoraResult.Success).value
        assertNotNull(revId)
        assertTrue(expenseRepo.isExpenseCancelled(expId))
        assertNotNull(expenseRepo.getExpenseById(expId))
        assertEquals(50_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
        assertEquals(0L, expenseRepo.sumNetOperatingExpenses(startMs, nowMs + 100L))

        // Cannot cancel or edit after cancellation
        assertTrue(expenseRepo.cancelExpense("exp-cancel-2", expId, "Again") is NexoraResult.Failure)
        assertTrue(expenseRepo.editExpense("exp-edit-after", expId, catId, "Nope", MoneyMinor(5_000L)) is NexoraResult.Failure)

        assertTrue(accountRepo.verifyAllAccountBalances().all { it.balanced })
    }

    @Test
    fun `full cross-domain isolation audit verifies supplier payments, refunds, sales, transfers, and reconciliation never double-count`() = runBlocking {
        val startMs = nowMs - 10L

        // Seed initial cash via legitimate Other Income = 100,000
        incomeRepo.recordOtherIncome("iso-inc", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(100_000L), "Commission")
        // Record legitimate Operating Expense = 5,000
        expenseRepo.recordExpense("iso-exp", "exp_utilities", NexoraDatabase.ACCOUNT_CASH_ID, "Electric bill", MoneyMinor(5_000L))

        // 1. Purchase order paid in Cash (30,000) -> SUPPLIER_PAYMENT, MUST NOT hit OpEx
        val catId = (inventoryRepo.saveCategory(null, "Plastics") as NexoraResult.Success).value
        val supId = (inventoryRepo.saveSupplier(null, "Yangon Supplier") as NexoraResult.Success).value
        val prodId = (inventoryRepo.saveProduct(
            null, "ISO-1", null, "Bucket", catId, supId, "pcs",
            MoneyMinor(1_000L), MoneyMinor(2_000L), MoneyMinor(1_800L), QtyMilli.ofWhole(5),
            openingStock = QtyMilli.ZERO
        ) as NexoraResult.Success).value
        assertTrue(
            inventoryRepo.receivePurchaseOrder(
                "iso-po", supId,
                listOf(PurchaseLineRequest(prodId, "pcs", 1_000L, QtyMilli.ofWhole(30), MoneyMinor(1_000L))),
                paidNow = MoneyMinor(30_000L),
                paymentAccountId = NexoraDatabase.ACCOUNT_CASH_ID,
                costingPolicy = CostingPolicy.WAC
            ) is NexoraResult.Success
        )

        // 2. Supplier return refund in Cash (5,000) -> SUPPLIER_RETURN_REFUND, MUST NOT hit Other Income
        assertTrue(
            inventoryRepo.returnGoodsToSupplier(
                "iso-sret", supId, prodId, QtyMilli.ofWhole(5), MoneyMinor(1_000L),
                refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, reason = "Damaged batch"
            ) is NexoraResult.Success
        )

        // 3. Sale paid in Cash (10,000) + credit (6,000) + later customer credit payment (4,000) -> MUST NOT hit Other Income
        val custId = (customerRepo.saveCustomer(null, "Ko Min", allowCredit = true) as NexoraResult.Success).value
        val saleId = (salesRepo.completeSale(
            "iso-sale", custId, PriceTier.RETAIL,
            listOf(SaleRequestLine(prodId, "pcs", 1_000L, QtyMilli.ofWhole(8), MoneyMinor(2_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
            paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(10_000L)))
        ) as NexoraResult.Success).value
        assertTrue(
            customerRepo.recordCustomerPayment("iso-cpay", custId, NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(4_000L))
                is NexoraResult.Success
        )

        // 4. Customer refund payout (2,000 credit reduced + 2,000 cash out) -> REFUND_PAYOUT, MUST NOT hit Income or OpEx
        val lineItem = salesRepo.getLineItems(saleId).single()
        assertTrue(
            refundRepo.processRefund(
                "iso-ref", saleId, listOf(RefundLineRequest(lineItem.id, QtyMilli.ofWhole(2))),
                refundAccountId = NexoraDatabase.ACCOUNT_CASH_ID, restockItems = true
            ) is NexoraResult.Success
        )

        // 5. Transfer Cash -> KBZPay (12,000) -> MUST NOT hit Income or OpEx
        assertTrue(
            accountRepo.transferBetweenAccounts("iso-tr", NexoraDatabase.ACCOUNT_CASH_ID, NexoraDatabase.ACCOUNT_KBZ_ID, MoneyMinor(12_000L))
                is NexoraResult.Success
        )

        // 6. Reconciliation adjustment on Cash (-1,000) -> MUST NOT hit Income or OpEx
        val cashBeforeRec = accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor
        assertTrue(
            accountRepo.reconcileAccount("iso-rec", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(cashBeforeRec - 1_000L))
                is NexoraResult.Success
        )

        val endMs = nowMs + 100L
        // Verify EXACT isolation: ONLY the 100,000 commission is Other Income; ONLY the 5,000 electric bill is OpEx!
        assertEquals(100_000L, incomeRepo.sumNetOtherIncome(startMs, endMs))
        assertEquals(5_000L, expenseRepo.sumNetOperatingExpenses(startMs, endMs))

        // Verify ALL account balance invariants hold exactly to 1 MMK!
        val checks = accountRepo.verifyAllAccountBalances()
        assertTrue(checks.all { it.balanced })
        // Expected Cash = 100k - 5k - 30k + 5k + 10k + 4k - 2k - 12k - 1k = 69,000 MMK
        assertEquals(69_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
        assertEquals(12_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_KBZ_ID)!!.currentBalanceMinor)

        // Confirm txnType flags
        assertEquals(false, db.accountTxnDao().getByRequestId("iso-po-txn")!!.affectsOperatingExpense)
        assertEquals(AccountTxnType.SUPPLIER_RETURN_REFUND.name, db.accountTxnDao().getByRequestId("iso-sret-in")!!.txnType)
        assertEquals(AccountTxnType.REFUND_PAYOUT.name, db.accountTxnDao().getByRequestId("iso-ref-txn")!!.txnType)
    }

    @Test
    fun `closed period rejects income, income reversal, expense, edit, and cancellation`() = runBlocking {
        incomeRepo.recordOtherIncome("cp-seed", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(50_000L), "Seed")
        val incId = (incomeRepo.recordOtherIncome("cp-inc", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(5_000L), "Bonus") as NexoraResult.Success).value
        val expId = (expenseRepo.recordExpense("cp-exp", "exp_rent", NexoraDatabase.ACCOUNT_CASH_ID, "Rent", MoneyMinor(10_000L)) as NexoraResult.Success).value

        val (dayStart, dayEnd) = YangonTimeBounds.dayBounds(nowMs)
        db.closingAndMetaDao().insertClosing(
            DailyClosingEntity(
                id = "z-ie",
                zReportNo = DatabaseSupport.nextDocumentNumber(db, DatabaseSupport.SEQ_Z_REPORT, "Z"),
                periodStartEpochMs = dayStart,
                periodEndEpochMs = dayEnd + 60_000L,
                totalSalesMinor = 0L, refundsMinor = 0L, netSalesMinor = 0L,
                cogsMinor = 0L, grossProfitMinor = 0L, operatingExpensesMinor = 0L,
                netProfitMinor = 0L, expectedCashMinor = 0L, countedCashMinor = 0L,
                varianceMinor = 0L, salesCount = 0, refundCount = 0,
                snapshotJson = "{}", closedAtEpochMs = nowMs
            )
        )

        assertTrue(incomeRepo.recordOtherIncome("cp-inc2", NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(1_000L), "Blocked") is NexoraResult.Failure)
        assertTrue(incomeRepo.reverseOtherIncome("cp-irev", incId, "Blocked") is NexoraResult.Failure)
        assertTrue(expenseRepo.recordExpense("cp-exp2", "exp_rent", NexoraDatabase.ACCOUNT_CASH_ID, "Blocked", MoneyMinor(1_000L)) is NexoraResult.Failure)
        assertTrue(expenseRepo.editExpense("cp-eedit", expId, "exp_rent", "Blocked", MoneyMinor(12_000L)) is NexoraResult.Failure)
        assertTrue(expenseRepo.cancelExpense("cp-ecanc", expId, "Blocked") is NexoraResult.Failure)
        assertEquals(45_000L, accountRepo.getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
    }
}
