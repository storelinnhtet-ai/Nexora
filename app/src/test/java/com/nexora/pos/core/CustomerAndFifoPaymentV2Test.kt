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
import com.nexora.pos.core.data.sales.CustomerRepository
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.DatabaseSupport
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.YangonTimeBounds
import com.nexora.pos.core.database.entity.DailyClosingEntity
import com.nexora.pos.core.domain.engine.InvoiceAllocation
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PaymentPurpose
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class CustomerAndFifoPaymentV2Test {

    private lateinit var db: NexoraDatabase
    private lateinit var inventoryRepo: CatalogAndInventoryRepository
    private lateinit var customerRepo: CustomerRepository
    private lateinit var salesRepo: SalesRepository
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
        val logger = LocalRingBufferLogger(isDebug = true, clock = clock)
        inventoryRepo = CatalogAndInventoryRepository(db, clock, ids, logger)
        customerRepo = CustomerRepository(db, clock, ids, logger)
        salesRepo = SalesRepository(db, clock, ids, logger)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedProduct(stockWhole: Long = 100L, price: Long = 1_000L): String {
        val catId = (inventoryRepo.saveCategory(null, "General") as NexoraResult.Success).value
        return (inventoryRepo.saveProduct(
            null, "P-01", null, "Plastic Basket", catId, null, "pcs",
            MoneyMinor(600L), MoneyMinor(price), MoneyMinor(850L), QtyMilli.ofWhole(5),
            openingStock = QtyMilli.ofWhole(stockWhole)
        ) as NexoraResult.Success).value
    }

    private suspend fun createCreditSale(
        reqId: String,
        customerId: String,
        productId: String,
        qtyWhole: Long,
        unitPrice: Long,
        paidNow: Long = 0L
    ): String {
        val legs = if (paidNow > 0L) {
            listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(paidNow)))
        } else {
            emptyList()
        }
        val res = salesRepo.completeSale(
            clientRequestId = reqId,
            customerId = customerId,
            priceTier = PriceTier.RETAIL,
            lines = listOf(
                SaleRequestLine(
                    productId = productId,
                    unitName = "pcs",
                    factorMilli = 1_000L,
                    qty = QtyMilli.ofWhole(qtyWhole),
                    unitPrice = MoneyMinor(unitPrice),
                    lineDiscount = MoneyMinor.ZERO,
                    priceTier = PriceTier.RETAIL
                )
            ),
            paymentLegs = legs
        )
        assertTrue("Expected credit sale $reqId to succeed, got $res", res is NexoraResult.Success)
        return (res as NexoraResult.Success).value
    }

    @Test
    fun `customer CRUD, search, archive, and credit limit guards work accurately`() = runBlocking {
        // Reject positive limit when credit is disabled
        val badLimit = customerRepo.saveCustomer(
            existingId = null,
            name = "Walk-in",
            allowCredit = false,
            creditLimit = MoneyMinor(50_000L)
        )
        assertTrue(badLimit is NexoraResult.Failure && badLimit.error is NexoraError.ValidationError)

        // Create valid customer with credit allowed and 20,000 MMK limit
        val c1 = (customerRepo.saveCustomer(
            existingId = null,
            name = "Daw Mya",
            phone = "0945001122",
            address = "Yangon",
            allowCredit = true,
            creditLimit = MoneyMinor(20_000L)
        ) as NexoraResult.Success).value

        val found = customerRepo.searchActive("094500").first()
        assertEquals(1, found.size)
        assertEquals("Daw Mya", found.first().name)

        // Delete unused customer succeeds
        val cTemp = (customerRepo.saveCustomer(null, "Temp Customer") as NexoraResult.Success).value
        assertTrue(customerRepo.deleteCustomer(cTemp) is NexoraResult.Success)
        assertNull(customerRepo.getById(cTemp))

        // Archive hides customer from activeCustomers
        assertTrue(customerRepo.setCustomerArchived(c1, true) is NexoraResult.Success)
        assertTrue(customerRepo.activeCustomers.first().isEmpty())
        assertEquals(1, customerRepo.allCustomers.first().size)
    }

    @Test
    fun `cannot disable credit, lower limit below balance, or delete customer with linked records`() = runBlocking {
        val prodId = seedProduct()
        val cId = (customerRepo.saveCustomer(
            null, "U Ba", "0911122233", allowCredit = true, creditLimit = MoneyMinor(30_000L)
        ) as NexoraResult.Success).value

        val saleId = createCreditSale("sale-u-ba-1", cId, prodId, qtyWhole = 10, unitPrice = 1_500L)
        assertEquals(15_000L, customerRepo.getById(cId)!!.receivableMinor)

        // Disable credit blocked
        val disableRes = customerRepo.saveCustomer(cId, "U Ba", allowCredit = false, creditLimit = null)
        assertTrue(disableRes is NexoraResult.Failure && disableRes.error is NexoraError.ValidationError)

        // Lower limit below 15,000 blocked
        val lowerRes = customerRepo.saveCustomer(cId, "U Ba", allowCredit = true, creditLimit = MoneyMinor(10_000L))
        assertTrue(lowerRes is NexoraResult.Failure && lowerRes.error is NexoraError.ValidationError)

        // Lower limit to exact 15,000 allowed
        assertTrue(customerRepo.saveCustomer(cId, "U Ba", allowCredit = true, creditLimit = MoneyMinor(15_000L)) is NexoraResult.Success)

        // Delete blocked while receivable > 0
        val delDue = customerRepo.deleteCustomer(cId)
        assertTrue(delDue is NexoraResult.Failure && delDue.error is NexoraError.ValidationError)

        // Settle debt completely
        val payRes = customerRepo.recordCustomerPayment("pay-settle", cId, NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(15_000L))
        assertTrue(payRes is NexoraResult.Success)
        assertEquals(0L, customerRepo.getById(cId)!!.receivableMinor)
        assertEquals(0L, salesRepo.getSaleById(saleId)!!.dueMinor)

        // Delete still blocked because linked sales/payments exist
        val delLinked = customerRepo.deleteCustomer(cId)
        assertTrue(delLinked is NexoraResult.Failure && delLinked.error is NexoraError.ReferentialIntegrityViolation)
    }

    @Test
    fun `FIFO customer payments settle oldest first, tie-break by id, support partial and multi-step`() = runBlocking {
        val prodId = seedProduct()
        val cId = (customerRepo.saveCustomer(null, "Ko Aung", allowCredit = true, creditLimit = null) as NexoraResult.Success).value

        val s1 = createCreditSale("fifo-s1", cId, prodId, qtyWhole = 10, unitPrice = 1_000L) // due 10,000
        val s2 = createCreditSale("fifo-s2", cId, prodId, qtyWhole = 15, unitPrice = 1_000L) // due 15,000
        val s3 = createCreditSale("fifo-s3", cId, prodId, qtyWhole = 20, unitPrice = 1_000L) // due 20,000

        // Force exact same timestamp on s1 and s2 (older than s3) to verify deterministic id ASC tie-breaking
        val e1 = db.saleDao().getById(s1)!!
        val e2 = db.saleDao().getById(s2)!!
        val tiedTs = e1.soldAtEpochMs
        db.saleDao().update(e2.copy(soldAtEpochMs = tiedTs))
        val firstById = listOf(s1, s2).min()
        val secondById = listOf(s1, s2).max()
        val firstDue = db.saleDao().getById(firstById)!!.dueMinor

        // First payment: settles firstById completely + 4,000 into secondById
        val p1Amount = firstDue + 4_000L
        val p1Id = (customerRepo.recordCustomerPayment(
            clientRequestId = "  cust-pay-1  ",
            customerId = cId,
            accountId = NexoraDatabase.ACCOUNT_CASH_ID,
            amount = MoneyMinor(p1Amount)
        ) as NexoraResult.Success).value

        // Idempotent retry returns same paymentId with zero double-posting
        val p1Retry = (customerRepo.recordCustomerPayment(
            clientRequestId = "cust-pay-1",
            customerId = cId,
            accountId = NexoraDatabase.ACCOUNT_CASH_ID,
            amount = MoneyMinor(p1Amount)
        ) as NexoraResult.Success).value
        assertEquals(p1Id, p1Retry)

        val allocs1 = db.paymentDao().getCustomerAllocations(p1Id).associate { it.saleId to it.allocatedMinor }
        assertEquals(firstDue, allocs1[firstById])
        assertEquals(4_000L, allocs1[secondById])
        assertEquals(0L, db.saleDao().getById(firstById)!!.dueMinor)
        assertEquals(4_000L, db.saleDao().getById(secondById)!!.paidMinor)

        // Ledger integrity: CUSTOMER_CREDIT_PAYMENT, affectsOperatingExpense = false
        val payEntity = db.paymentDao().getByRequestId("cust-pay-1")!!
        assertEquals(PaymentPurpose.CUSTOMER_CREDIT.name, payEntity.purpose)
        val txn = db.accountTxnDao().getByRequestId("cust-pay-1-txn")!!
        assertEquals(AccountTxnType.CUSTOMER_CREDIT_PAYMENT.name, txn.txnType)
        assertEquals(false, txn.affectsOperatingExpense)
        assertEquals(p1Amount, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)

        // Remaining balance = 45,000 - p1Amount
        val remaining = 45_000L - p1Amount
        assertEquals(remaining, customerRepo.getById(cId)!!.receivableMinor)

        // Overpayment rejected safely and rolls back cleanly
        val overpay = customerRepo.recordCustomerPayment(
            clientRequestId = "cust-pay-over",
            customerId = cId,
            accountId = NexoraDatabase.ACCOUNT_CASH_ID,
            amount = MoneyMinor(remaining + 1L)
        )
        assertTrue(overpay is NexoraResult.Failure && overpay.error is NexoraError.PaymentAllocationMismatch)
        assertEquals(remaining, customerRepo.getById(cId)!!.receivableMinor)

        // Second payment settles all remaining invoices completely
        assertTrue(
            customerRepo.recordCustomerPayment(
                clientRequestId = "cust-pay-2",
                customerId = cId,
                accountId = NexoraDatabase.ACCOUNT_CASH_ID,
                amount = MoneyMinor(remaining)
            ) is NexoraResult.Success
        )
        assertEquals(0L, customerRepo.getById(cId)!!.receivableMinor)
        assertEquals(0L, db.saleDao().getById(s1)!!.dueMinor)
        assertEquals(0L, db.saleDao().getById(s2)!!.dueMinor)
        assertEquals(0L, db.saleDao().getById(s3)!!.dueMinor)
        assertEquals(45_000L, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
    }

    @Test
    fun `manual allocation rejects sum mismatch and duplicate invoice ids and closed period blocks payment`() = runBlocking {
        val prodId = seedProduct()
        val cId = (customerRepo.saveCustomer(null, "Ma Hla", allowCredit = true) as NexoraResult.Success).value
        val s1 = createCreditSale("man-s1", cId, prodId, 5, 1_000L)
        val s2 = createCreditSale("man-s2", cId, prodId, 5, 1_000L)

        // Sum mismatch
        val mismatch = customerRepo.recordCustomerPayment(
            "man-bad-sum", cId, NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(6_000L),
            manualAllocations = listOf(InvoiceAllocation(s1, MoneyMinor(3_000L)), InvoiceAllocation(s2, MoneyMinor(2_000L)))
        )
        assertTrue(mismatch is NexoraResult.Failure && mismatch.error is NexoraError.PaymentAllocationMismatch)
        assertEquals(10_000L, customerRepo.getById(cId)!!.receivableMinor)

        // Duplicate sale id in manual allocations
        val dup = customerRepo.recordCustomerPayment(
            "man-bad-dup", cId, NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(4_000L),
            manualAllocations = listOf(InvoiceAllocation(s1, MoneyMinor(2_000L)), InvoiceAllocation(s1, MoneyMinor(2_000L)))
        )
        assertTrue(dup is NexoraResult.Failure && dup.error is NexoraError.ValidationError)

        // Valid manual allocation targets s2 only
        assertTrue(
            customerRepo.recordCustomerPayment(
                "man-ok", cId, NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(5_000L),
                manualAllocations = listOf(InvoiceAllocation(s2, MoneyMinor(5_000L)))
            ) is NexoraResult.Success
        )
        assertEquals(5_000L, db.saleDao().getById(s1)!!.dueMinor)
        assertEquals(0L, db.saleDao().getById(s2)!!.dueMinor)

        // Closed period blocks payment
        val (dayStart, dayEnd) = YangonTimeBounds.dayBounds(nowMs)
        db.closingAndMetaDao().insertClosing(
            DailyClosingEntity(
                id = "z-1",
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
        val closedRes = customerRepo.recordCustomerPayment("pay-closed", cId, NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(1_000L))
        assertTrue(closedRes is NexoraResult.Failure && closedRes.error is NexoraError.ValidationError)
        assertEquals(5_000L, customerRepo.getById(cId)!!.receivableMinor)
    }
}
