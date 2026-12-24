package com.nexora.pos.core.data.sales

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LogLevel
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraLogger
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.database.DatabaseSupport
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.entity.AccountTxnEntity
import com.nexora.pos.core.database.entity.CustomerEntity
import com.nexora.pos.core.database.entity.CustomerPaymentAllocationEntity
import com.nexora.pos.core.database.entity.PaymentEntity
import com.nexora.pos.core.database.entity.SaleEntity
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.engine.InvoiceAllocation
import com.nexora.pos.core.domain.engine.OpenInvoice
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.Direction
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.NexoraOverflowException
import com.nexora.pos.core.domain.model.PaymentPurpose
import kotlinx.coroutines.flow.Flow

/**
 * Clean-rebuild Phase 4 repository managing Customers and FIFO/manual Customer Credit Payments.
 *
 * Guarantees:
 * - Zero Float/Double math.
 * - Strict allowCredit + nullable creditLimitMinor validation (null = unlimited when allowCredit = true).
 * - Cannot delete customers with outstanding balances or linked sales/payments.
 * - Deterministic FIFO ordering: soldAtEpochMs ASC, id ASC.
 * - Overpayment rejected safely (Schema v1 has no unapplied customer advance wallet table).
 * - All mutations run inside Room withTransaction with trimmed clientRequestId idempotency.
 */
class CustomerRepository(
    private val db: NexoraDatabase,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val logger: NexoraLogger
) {
    val activeCustomers: Flow<List<CustomerEntity>> = db.customerDao().observeActive()
    val allCustomers: Flow<List<CustomerEntity>> = db.customerDao().observeAll()

    fun searchActive(query: String): Flow<List<CustomerEntity>> =
        db.customerDao().searchActive(query.trim())

    fun observeSalesForCustomer(customerId: String): Flow<List<SaleEntity>> =
        db.saleDao().observeForCustomer(customerId)

    fun observePaymentsForCustomer(customerId: String): Flow<List<PaymentEntity>> =
        db.paymentDao().observeForCustomer(customerId)

    suspend fun getById(customerId: String): CustomerEntity? =
        db.customerDao().getById(customerId)

    suspend fun saveCustomer(
        existingId: String?,
        name: String,
        phone: String = "",
        address: String = "",
        note: String = "",
        allowCredit: Boolean = false,
        creditLimit: MoneyMinor? = null
    ): NexoraResult<String> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("customer.name", "required"))
        }
        if (creditLimit != null && creditLimit.value < 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("customer.creditLimit", "non_negative"))
        }
        if (!allowCredit && creditLimit != null && creditLimit.value > 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("customer.creditLimit", "credit_disabled"))
        }

        return try {
            val id = db.withTransaction {
                val now = clock.nowEpochMs()
                if (existingId == null) {
                    val newId = idGenerator.nextId()
                    db.customerDao().insert(
                        CustomerEntity(
                            id = newId,
                            name = cleanName,
                            phone = phone.trim(),
                            address = address.trim(),
                            note = note.trim(),
                            allowCredit = allowCredit,
                            creditLimitMinor = if (allowCredit) creditLimit?.value else null,
                            receivableMinor = 0L,
                            createdAtEpochMs = now,
                            updatedAtEpochMs = now
                        )
                    )
                    newId
                } else {
                    val cur = db.customerDao().getById(existingId)
                        ?: throw MissingEntitySignal("customer")
                    if (!allowCredit && cur.receivableMinor > 0L) {
                        throw ValidationSignal("customer.allowCredit", "has_outstanding_balance")
                    }
                    if (allowCredit && creditLimit != null && cur.receivableMinor > creditLimit.value) {
                        throw ValidationSignal("customer.creditLimit", "below_outstanding_balance")
                    }
                    db.customerDao().update(
                        cur.copy(
                            name = cleanName,
                            phone = phone.trim(),
                            address = address.trim(),
                            note = note.trim(),
                            allowCredit = allowCredit,
                            creditLimitMinor = if (allowCredit) creditLimit?.value else null,
                            updatedAtEpochMs = now
                        )
                    )
                    existingId
                }
            }
            NexoraResult.Success(id)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    suspend fun setCustomerArchived(customerId: String, archived: Boolean): NexoraResult<Unit> {
        return try {
            db.withTransaction {
                val cur = db.customerDao().getById(customerId)
                    ?: throw MissingEntitySignal("customer")
                db.customerDao().update(cur.copy(isArchived = archived, updatedAtEpochMs = clock.nowEpochMs()))
            }
            NexoraResult.Success(Unit)
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        }
    }

    suspend fun deleteCustomer(customerId: String): NexoraResult<Unit> = try {
        db.withTransaction {
            val cur = db.customerDao().getById(customerId)
                ?: throw MissingEntitySignal("customer")
            if (cur.receivableMinor > 0L) {
                throw ValidationSignal("customer.delete", "has_outstanding_balance")
            }
            if (db.customerDao().countLinkedSales(customerId) > 0 ||
                db.customerDao().countLinkedPayments(customerId) > 0
            ) {
                throw LinkedRecordSignal("customer")
            }
            db.customerDao().deleteById(customerId)
        }
        NexoraResult.Success(Unit)
    } catch (v: ValidationSignal) {
        NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
    } catch (m: MissingEntitySignal) {
        NexoraResult.Failure(NexoraError.NotFound(m.entity))
    } catch (l: LinkedRecordSignal) {
        NexoraResult.Failure(NexoraError.ReferentialIntegrityViolation(l.entity))
    } catch (_: SQLiteConstraintException) {
        NexoraResult.Failure(NexoraError.ReferentialIntegrityViolation("customer"))
    }

    /**
     * Records a full or partial customer credit payment with deterministic FIFO allocation
     * (`soldAtEpochMs ASC, id ASC`) or validated manual allocations.
     *
     * Overpayment policy: Rejected safely when [amount] exceeds eligible open invoice balance,
     * because Room Schema v1 does not define an unapplied customer advance balance column.
     */
    suspend fun recordCustomerPayment(
        clientRequestId: String,
        customerId: String,
        accountId: String,
        amount: MoneyMinor,
        manualAllocations: List<InvoiceAllocation>? = null,
        note: String = ""
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("payment.clientRequestId", "required"))
        }
        if (amount.value <= 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("payment.amount", "positive"))
        }

        return try {
            val paymentId = db.withTransaction {
                val existing = db.paymentDao().getByRequestId(cleanReqId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                if (DatabaseSupport.isInClosedPeriod(db, now)) {
                    throw ValidationSignal("payment.date", "closed_period")
                }

                val customer = db.customerDao().getById(customerId)
                    ?: throw MissingEntitySignal("customer")
                if (customer.currencyCode != DEFAULT_CURRENCY_CODE) {
                    throw CurrencyMismatchSignal(DEFAULT_CURRENCY_CODE, customer.currencyCode)
                }

                val account = db.financialAccountDao().getById(accountId)
                    ?: throw MissingEntitySignal("financial_account")
                if (account.currencyCode != DEFAULT_CURRENCY_CODE) {
                    throw CurrencyMismatchSignal(DEFAULT_CURRENCY_CODE, account.currencyCode)
                }

                // Deterministic FIFO order: soldAtEpochMs ASC, id ASC
                val openSales = db.saleDao().getOpenForCustomer(customer.id)
                    .filter { it.currencyCode == DEFAULT_CURRENCY_CODE && it.dueMinor > 0L }
                    .sortedWith(compareBy<SaleEntity> { it.soldAtEpochMs }.thenBy { it.id })

                if (openSales.isEmpty()) {
                    throw AllocationMismatchSignal(expected = 0L, allocated = amount.value)
                }

                val totalOpenDue = openSales.fold(0L) { acc, s -> Math.addExact(acc, s.dueMinor) }
                if (amount.value > totalOpenDue) {
                    throw AllocationMismatchSignal(expected = totalOpenDue, allocated = amount.value)
                }

                val saleById = openSales.associateBy { it.id }
                val allocations: List<InvoiceAllocation> = if (manualAllocations == null) {
                    FinancialEngine.allocateFifo(
                        paymentAmount = amount,
                        openInvoices = openSales.mapIndexed { idx, s ->
                            // Preserve exact tie-broken ordering even when soldAtEpochMs ties
                            OpenInvoice(s.id, idx.toLong(), MoneyMinor(s.dueMinor))
                        }
                    )
                } else {
                    if (manualAllocations.isEmpty()) {
                        throw ValidationSignal("payment.allocations", "empty")
                    }
                    val seen = HashSet<String>(manualAllocations.size)
                    var sum = 0L
                    for (alloc in manualAllocations) {
                        if (!seen.add(alloc.invoiceId)) {
                            throw ValidationSignal("payment.allocations", "duplicate_sale:${alloc.invoiceId}")
                        }
                        if (alloc.allocated.value <= 0L) {
                            throw ValidationSignal("payment.allocations", "positive")
                        }
                        val targetSale = saleById[alloc.invoiceId]
                            ?: throw ValidationSignal("payment.allocations", "ineligible_sale:${alloc.invoiceId}")
                        if (alloc.allocated.value > targetSale.dueMinor) {
                            throw AllocationMismatchSignal(targetSale.dueMinor, alloc.allocated.value)
                        }
                        sum = Math.addExact(sum, alloc.allocated.value)
                    }
                    if (sum != amount.value) {
                        throw AllocationMismatchSignal(expected = amount.value, allocated = sum)
                    }
                    manualAllocations
                }

                val allocatedSum = allocations.fold(0L) { acc, a -> Math.addExact(acc, a.allocated.value) }
                if (allocatedSum != amount.value) {
                    throw AllocationMismatchSignal(expected = amount.value, allocated = allocatedSum)
                }

                val payId = idGenerator.nextId()
                db.paymentDao().insert(
                    PaymentEntity(
                        id = payId,
                        clientRequestId = cleanReqId,
                        purpose = PaymentPurpose.CUSTOMER_CREDIT.name,
                        accountId = account.id,
                        direction = Direction.IN.name,
                        amountMinor = amount.value,
                        customerId = customer.id,
                        note = note.trim(),
                        paidAtEpochMs = now
                    )
                )

                val allocEntities = ArrayList<CustomerPaymentAllocationEntity>(allocations.size)
                for (alloc in allocations) {
                    val sale = saleById[alloc.invoiceId]!!
                    val nextPaid = Math.addExact(sale.paidMinor, alloc.allocated.value)
                    val nextDue = Math.subtractExact(sale.dueMinor, alloc.allocated.value)
                    db.saleDao().update(sale.copy(paidMinor = nextPaid, dueMinor = nextDue))
                    allocEntities.add(
                        CustomerPaymentAllocationEntity(
                            id = idGenerator.nextId(),
                            paymentId = payId,
                            saleId = sale.id,
                            allocatedMinor = alloc.allocated.value
                        )
                    )
                }
                db.paymentDao().insertCustomerAllocations(allocEntities)

                val nextReceivable = Math.subtractExact(customer.receivableMinor, amount.value)
                if (nextReceivable < 0L) {
                    throw AllocationMismatchSignal(expected = customer.receivableMinor, allocated = amount.value)
                }
                db.customerDao().update(customer.copy(receivableMinor = nextReceivable, updatedAtEpochMs = now))

                db.accountTxnDao().insert(
                    AccountTxnEntity(
                        id = idGenerator.nextId(),
                        clientRequestId = "$cleanReqId-txn",
                        accountId = account.id,
                        txnType = AccountTxnType.CUSTOMER_CREDIT_PAYMENT.name,
                        direction = Direction.IN.name,
                        amountMinor = amount.value,
                        affectsOperatingExpense = false,
                        referenceType = "PAYMENT",
                        referenceId = payId,
                        description = "Customer payment: ${customer.name}",
                        occurredAtEpochMs = now
                    )
                )
                db.financialAccountDao().adjustBalance(account.id, amount.value, now)

                logger.log(LogLevel.INFO, "CUST", "Recorded customer payment (${allocations.size} allocations)")
                payId
            }
            NexoraResult.Success(paymentId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (c: CurrencyMismatchSignal) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(c.expected, c.actual))
        } catch (a: AllocationMismatchSignal) {
            NexoraResult.Failure(NexoraError.PaymentAllocationMismatch(a.expected, a.allocated))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("recordCustomerPayment"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("recordCustomerPayment"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    private class MissingEntitySignal(val entity: String) : RuntimeException()
    private class ValidationSignal(val field: String, val rule: String) : RuntimeException()
    private class LinkedRecordSignal(val entity: String) : RuntimeException()
    private class CurrencyMismatchSignal(val expected: String, val actual: String) : RuntimeException()
    private class AllocationMismatchSignal(val expected: Long, val allocated: Long) : RuntimeException()
}
