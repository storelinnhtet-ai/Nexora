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
import com.nexora.pos.core.database.DatabaseSupport
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.YangonTimeBounds
import com.nexora.pos.core.database.entity.DailyClosingEntity
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.AccountType
import com.nexora.pos.core.domain.model.Direction
import com.nexora.pos.core.domain.model.MoneyMinor
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class FinanceAccountV2Test {

    private lateinit var db: NexoraDatabase
    private lateinit var accountRepo: FinanceAccountRepository
    private lateinit var incomeRepo: IncomeRepository
    private lateinit var expenseRepo: ExpenseRepository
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
        val ids = object : IdGenerator { override fun nextId(): String = "fa_${nextSeq++}" }
        val logger = LocalRingBufferLogger(isDebug = true, clock = clock)
        accountRepo = FinanceAccountRepository(db, clock, ids, logger)
        incomeRepo = IncomeRepository(db, clock, ids, logger)
        expenseRepo = ExpenseRepository(db, clock, ids, logger)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `multiple accounts of same type, editing preserves balances, archive hides from active`() = runBlocking {
        // Two KBZPay, two Bank, and one OTHER_MOBILE account
        val kbz2 = (accountRepo.saveAccount(
            null, "KBZPay Wholesale", AccountType.KBZ_PAY, "0940001111", MoneyMinor(100_000L)
        ) as NexoraResult.Success).value
        val bank1 = (accountRepo.saveAccount(
            null, "AYA Bank", AccountType.BANK, "1234-5678", MoneyMinor(500_000L)
        ) as NexoraResult.Success).value
        val bank2 = (accountRepo.saveAccount(
            null, "CB Bank", AccountType.BANK, "8765-4321", MoneyMinor(250_000L)
        ) as NexoraResult.Success).value
        val ayaPay = (accountRepo.saveAccount(
            null, "AYA Pay", AccountType.OTHER_MOBILE, "0999888777", MoneyMinor(50_000L)
        ) as NexoraResult.Success).value

        // Duplicate name case-insensitive rejected
        val dup = accountRepo.saveAccount(null, "aya bank", AccountType.BANK, "", MoneyMinor.ZERO)
        assertTrue(dup is NexoraResult.Failure && dup.error is NexoraError.DuplicateIdentifier)

        // Negative opening balance rejected
        val negOpen = accountRepo.saveAccount(null, "Bad Cash", AccountType.CASH, "", MoneyMinor(-1L))
        assertTrue(negOpen is NexoraResult.Failure && negOpen.error is NexoraError.ValidationError)

        // Edit name/number preserves openingBalanceMinor and currentBalanceMinor
        assertTrue(
            accountRepo.saveAccount(
                bank1, "AYA Bank Main", AccountType.BANK, "1234-9999", MoneyMinor(0L)
            ) is NexoraResult.Success
        )
        val edited = accountRepo.getById(bank1)!!
        assertEquals("AYA Bank Main", edited.name)
        assertEquals(500_000L, edited.openingBalanceMinor)
        assertEquals(500_000L, edited.currentBalanceMinor)

        // Opening balance is NOT double-counted in ledger
        val check = accountRepo.verifyAccountBalanceInvariant(kbz2)!!
        assertTrue(check.balanced)
        assertEquals(100_000L, check.openingBalanceMinor)
        assertEquals(0L, check.operationalLedgerNetMinor)
        assertEquals(100_000L, check.currentBalanceMinor)

        // Archive hides account from activeAccounts but preserves it in allAccounts
        assertTrue(accountRepo.setAccountActive(ayaPay, false) is NexoraResult.Success)
        assertFalse(accountRepo.activeAccounts.first().any { it.id == ayaPay })
        assertTrue(accountRepo.allAccounts.first().any { it.id == ayaPay })
        assertTrue(accountRepo.allAccounts.first().any { it.id == bank2 })
    }

    @Test
    fun `transfers are atomic, reject same-account, inactive, insufficient balance, overflow, and duplicates`() = runBlocking {
        val cash2 = (accountRepo.saveAccount(
            null, "Shop Safe Cash", AccountType.CASH, "", MoneyMinor(100_000L)
        ) as NexoraResult.Success).value
        val kbz2 = (accountRepo.saveAccount(
            null, "KBZPay Backup", AccountType.KBZ_PAY, "09123", MoneyMinor(20_000L)
        ) as NexoraResult.Success).value

        // Same-account transfer rejected
        val same = accountRepo.transferBetweenAccounts("tr-same", cash2, cash2, MoneyMinor(1_000L))
        assertTrue(same is NexoraResult.Failure && same.error is NexoraError.ValidationError)

        // Zero / negative amount rejected
        val badAmt = accountRepo.transferBetweenAccounts("tr-zero", cash2, kbz2, MoneyMinor.ZERO)
        assertTrue(badAmt is NexoraResult.Failure && badAmt.error is NexoraError.ValidationError)

        // Insufficient balance rejected and leaves both accounts unchanged
        val lowBal = accountRepo.transferBetweenAccounts("tr-low", cash2, kbz2, MoneyMinor(150_000L))
        assertTrue(lowBal is NexoraResult.Failure && lowBal.error is NexoraError.ValidationError)
        assertEquals(100_000L, accountRepo.getById(cash2)!!.currentBalanceMinor)
        assertEquals(20_000L, accountRepo.getById(kbz2)!!.currentBalanceMinor)

        // Valid transfer with trimmed clientRequestId
        val startMs = nowMs - 10L
        val groupId = (accountRepo.transferBetweenAccounts(
            "  tr-ok-1  ", cash2, kbz2, MoneyMinor(40_000L), "Bank deposit"
        ) as NexoraResult.Success).value

        // Duplicate idempotent retry returns same transferGroupId without double-posting
        val retryGroupId = (accountRepo.transferBetweenAccounts(
            "tr-ok-1", cash2, kbz2, MoneyMinor(40_000L), "Bank deposit"
        ) as NexoraResult.Success).value
        assertEquals(groupId, retryGroupId)

        assertEquals(60_000L, accountRepo.getById(cash2)!!.currentBalanceMinor)
        assertEquals(60_000L, accountRepo.getById(kbz2)!!.currentBalanceMinor)

        val legs = accountRepo.getTransactionsByTransferGroup(groupId)
        assertEquals(2, legs.size)
        assertTrue(legs.any { it.txnType == AccountTxnType.TRANSFER_OUT.name && it.direction == Direction.OUT.name })
        assertTrue(legs.any { it.txnType == AccountTxnType.TRANSFER_IN.name && it.direction == Direction.IN.name })
        assertTrue(legs.all { !it.affectsOperatingExpense })

        // Transfers must NOT be counted as Other Income or OpEx
        assertEquals(0L, incomeRepo.sumNetOtherIncome(startMs, nowMs + 100L))
        assertEquals(0L, expenseRepo.sumNetOperatingExpenses(startMs, nowMs + 100L))

        // Inactive destination rejected
        accountRepo.setAccountActive(kbz2, false)
        val inactiveRes = accountRepo.transferBetweenAccounts("tr-inactive", cash2, kbz2, MoneyMinor(5_000L))
        assertTrue(inactiveRes is NexoraResult.Failure && inactiveRes.error is NexoraError.ValidationError)

        // Overflow rejected safely
        accountRepo.setAccountActive(kbz2, true)
        val bigAcct = (accountRepo.saveAccount(
            null, "Overflow Bank", AccountType.BANK, "", MoneyMinor(Long.MAX_VALUE - 10L)
        ) as NexoraResult.Success).value
        val ovf = accountRepo.transferBetweenAccounts("tr-ovf", cash2, bigAcct, MoneyMinor(50L))
        assertTrue(ovf is NexoraResult.Failure && ovf.error is NexoraError.ArithmeticOverflow)
        assertEquals(60_000L, accountRepo.getById(cash2)!!.currentBalanceMinor)
    }

    @Test
    fun `reconciliation records auditable adjustments, handles zero diff, respects idempotency and closed period`() = runBlocking {
        val acct = (accountRepo.saveAccount(
            null, "Register Cash", AccountType.CASH, "", MoneyMinor(50_000L)
        ) as NexoraResult.Success).value

        // Negative actual balance rejected
        val neg = accountRepo.reconcileAccount("rec-neg", acct, MoneyMinor(-100L))
        assertTrue(neg is NexoraResult.Failure && neg.error is NexoraError.ValidationError)

        // Balanced reconciliation (0 diff) writes no adjustment row
        val balanced = (accountRepo.reconcileAccount("rec-zero", acct, MoneyMinor(50_000L), "Matched") as NexoraResult.Success).value
        assertEquals(0L, balanced.differenceMinor)
        assertNull(balanced.adjustmentTxnId)

        // Shortage reconciliation (-3,500)
        val startMs = nowMs - 10L
        val shortage = (accountRepo.reconcileAccount("  rec-short  ", acct, MoneyMinor(46_500L), "Missing change") as NexoraResult.Success).value
        assertEquals(50_000L, shortage.expectedBalanceMinor)
        assertEquals(46_500L, shortage.actualBalanceMinor)
        assertEquals(-3_500L, shortage.differenceMinor)
        assertEquals(46_500L, accountRepo.getById(acct)!!.currentBalanceMinor)

        // Idempotent retry returns same adjustment txn without double-adjusting
        val retry = (accountRepo.reconcileAccount("rec-short", acct, MoneyMinor(46_500L)) as NexoraResult.Success).value
        assertEquals(shortage.adjustmentTxnId, retry.adjustmentTxnId)
        assertEquals(46_500L, accountRepo.getById(acct)!!.currentBalanceMinor)

        // Overage reconciliation (+1,500)
        val overage = (accountRepo.reconcileAccount("rec-over", acct, MoneyMinor(48_000L), "Extra cash found") as NexoraResult.Success).value
        assertEquals(1_500L, overage.differenceMinor)
        assertEquals(48_000L, accountRepo.getById(acct)!!.currentBalanceMinor)

        // Reconciliation adjustments excluded from Income and OpEx
        assertEquals(0L, incomeRepo.sumNetOtherIncome(startMs, nowMs + 100L))
        assertEquals(0L, expenseRepo.sumNetOperatingExpenses(startMs, nowMs + 100L))

        // Account balance invariant still holds exactly
        val check = accountRepo.verifyAccountBalanceInvariant(acct)!!
        assertTrue(check.balanced)
        assertEquals(48_000L, check.expectedBalanceMinor)

        // Closed period rejects reconciliation and transfers
        val (dayStart, dayEnd) = YangonTimeBounds.dayBounds(nowMs)
        db.closingAndMetaDao().insertClosing(
            DailyClosingEntity(
                id = "z-fin",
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
        val recClosed = accountRepo.reconcileAccount("rec-closed", acct, MoneyMinor(40_000L))
        assertTrue(recClosed is NexoraResult.Failure && recClosed.error is NexoraError.ValidationError)
        assertEquals(48_000L, accountRepo.getById(acct)!!.currentBalanceMinor)

        val trClosed = accountRepo.transferBetweenAccounts("tr-closed", acct, NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(1_000L))
        assertTrue(trClosed is NexoraResult.Failure && trClosed.error is NexoraError.ValidationError)
    }

    @Test
    fun `unified ledger ordering is deterministic by occurredAtEpochMs DESC and id DESC`() = runBlocking {
        val acct = (accountRepo.saveAccount(null, "Ledger Test Cash", AccountType.CASH, "", MoneyMinor(0L)) as NexoraResult.Success).value
        val fixedTs = nowMs + 100L
        val t1 = (incomeRepo.recordOtherIncome("ord-1", acct, MoneyMinor(1_000L), "One", occurredAtEpochMs = fixedTs) as NexoraResult.Success).value
        val t2 = (incomeRepo.recordOtherIncome("ord-2", acct, MoneyMinor(2_000L), "Two", occurredAtEpochMs = fixedTs) as NexoraResult.Success).value
        val t3 = (incomeRepo.recordOtherIncome("ord-3", acct, MoneyMinor(3_000L), "Three", occurredAtEpochMs = fixedTs + 1L) as NexoraResult.Success).value

        val list = accountRepo.observeTransactionsForAccount(acct).first()
        assertEquals(listOf(t3, listOf(t1, t2).max(), listOf(t1, t2).min()), list.map { it.id })
    }
}
