package com.example.nexora.data.repo

import androidx.room.withTransaction
import com.example.nexora.data.db.AccountTransactionEntity
import com.example.nexora.data.db.AccountTransactionType
import com.example.nexora.data.db.CustomerEntity
import com.example.nexora.data.db.CustomerPaymentEntity
import com.example.nexora.data.db.DocumentSequenceEntity
import com.example.nexora.data.db.NexoraDatabase
import com.example.nexora.data.db.RefundEntity
import com.example.nexora.data.db.RefundItemEntity
import com.example.nexora.data.db.SaleEntity
import com.example.nexora.data.db.SaleItemEntity
import com.example.nexora.data.db.SalePaymentEntity
import com.example.nexora.data.db.SaleStatus
import com.example.nexora.data.db.StockMovementEntity
import com.example.nexora.data.db.StockMovementType
import com.example.nexora.data.db.TransactionDirection
import com.example.nexora.domain.CurrencyMismatchException
import com.example.nexora.domain.FinancialOverflowException
import com.example.nexora.domain.MoneyEngine
import com.example.nexora.domain.NexoraError
import com.example.nexora.domain.NexoraResult
import kotlinx.coroutines.flow.Flow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class CheckoutLineRequest(
    val productId: String,
    val unitName: String,
    val conversionFactorMilli: Long, // 1_000 for base unit
    val qtyMilli: Long,
    val unitPriceMinor: Long,
    val lineDiscountMinor: Long,
    val priceTier: String
)

data class PaymentLegRequest(
    val accountId: String,
    val amountMinor: Long
)

data class RefundLineRequest(
    val saleItemId: String,
    val qtyBaseMilli: Long
)

data class SaleDetailBundle(
    val sale: SaleEntity,
    val items: List<SaleItemEntity>,
    val payments: List<SalePaymentEntity>
)

class SalesRepository(private val db: NexoraDatabase) {

    val activeCustomers: Flow<List<CustomerEntity>> = db.customerDao().observeActive()
    val allCustomers: Flow<List<CustomerEntity>> = db.customerDao().observeAll()
    val totalReceivables: Flow<Long> =
        db.customerDao().observeTotalReceivables(MoneyEngine.DEFAULT_CURRENCY_CODE)
    val allSales: Flow<List<SaleEntity>> = db.saleDao().observeAll()
    val allRefunds: Flow<List<RefundEntity>> = db.refundDao().observeAll()
    val recentCustomerPayments: Flow<List<CustomerPaymentEntity>> =
        db.customerPaymentDao().observeRecent()

    fun observeSalesForCustomer(customerId: String): Flow<List<SaleEntity>> =
        db.saleDao().observeForCustomer(customerId)

    fun observePaymentsForCustomer(customerId: String): Flow<List<CustomerPaymentEntity>> =
        db.customerPaymentDao().observeForCustomer(customerId)

    fun observeRefundsForSale(saleId: String): Flow<List<RefundEntity>> =
        db.refundDao().observeForSale(saleId)

    suspend fun getSaleDetail(saleId: String): SaleDetailBundle? {
        val sale = db.saleDao().getById(saleId) ?: return null
        val items = db.saleItemDao().getForSale(saleId)
        val payments = db.salePaymentDao().getForSale(saleId)
        return SaleDetailBundle(sale, items, payments)
    }

    suspend fun saveCustomer(
        id: String?,
        name: String,
        phone: String,
        address: String,
        note: String,
        creditLimitMinor: Long
    ): NexoraResult<CustomerEntity> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return NexoraResult.Failure(NexoraError.Validation("name", "Required"))
        if (creditLimitMinor < 0L) {
            return NexoraResult.Failure(NexoraError.Validation("creditLimit", "Cannot be negative"))
        }
        val now = System.currentTimeMillis()
        return runCatching {
            val saved = if (id == null) {
                CustomerEntity(
                    id = UUID.randomUUID().toString(),
                    name = cleanName,
                    phone = phone.trim(),
                    address = address.trim(),
                    note = note.trim(),
                    creditLimitMinor = creditLimitMinor,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                ).also { db.customerDao().insert(it) }
            } else {
                val old = db.customerDao().getById(id)
                    ?: return NexoraResult.Failure(NexoraError.NotFound("Customer"))
                old.copy(
                    name = cleanName,
                    phone = phone.trim(),
                    address = address.trim(),
                    note = note.trim(),
                    creditLimitMinor = creditLimitMinor,
                    updatedAtEpochMs = now
                ).also { db.customerDao().update(it) }
            }
            NexoraResult.Success(saved)
        }.getOrElse { NexoraResult.Failure(NexoraError.StorageError(it.message ?: "Customer save failed")) }
    }

    /**
     * Atomic POS Checkout.
     * - Idempotent via unique clientRequestId.
     * - Snapshots unitCostSnapshotMinor from product.purchasePriceMinor at sale time.
     * - Enforces exact split payment sum + creditDue == totalMinor.
     * - Enforces customer presence and credit limit for credit sales.
     */
    suspend fun completeCheckout(
        clientRequestId: String,
        customerId: String?,
        priceTier: String,
        lines: List<CheckoutLineRequest>,
        orderDiscountMinor: Long,
        taxEnabled: Boolean,
        taxRateBps: Long,
        taxInclusive: Boolean,
        paymentLegs: List<PaymentLegRequest>,
        note: String,
        allowNegativeStock: Boolean = false
    ): NexoraResult<SaleDetailBundle> {
        if (lines.isEmpty()) return NexoraResult.Failure(NexoraError.Validation("cart", "Empty cart"))
        return try {
            db.withTransaction {
                // Idempotency check
                val existing = db.saleDao().getByRequestId(clientRequestId)
                if (existing != null) {
                    val items = db.saleItemDao().getForSale(existing.id)
                    val payments = db.salePaymentDao().getForSale(existing.id)
                    return@withTransaction NexoraResult.Success(SaleDetailBundle(existing, items, payments))
                }

                val now = System.currentTimeMillis()
                val saleId = UUID.randomUUID().toString()
                val currency = MoneyEngine.DEFAULT_CURRENCY_CODE

                val customer = if (customerId != null) {
                    db.customerDao().getById(customerId)
                        ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Customer"))
                } else null

                val builtItems = mutableListOf<SaleItemEntity>()
                val lineNets = mutableListOf<Long>()
                var totalCostSnapshot = 0L

                // Validate stock & calculate exact integer line totals
                val stockDeductions = mutableMapOf<String, Long>()
                for (line in lines) {
                    if (line.qtyMilli <= 0L) {
                        return@withTransaction NexoraResult.Failure(NexoraError.Validation("qty", "Must be positive"))
                    }
                    val product = db.productDao().getById(line.productId)
                        ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Product"))
                    MoneyEngine.assertSameCurrency(currency, product.currencyCode)
                    val baseQtyMilli = MoneyEngine.mulDivHalfUp(
                        line.qtyMilli,
                        line.conversionFactorMilli,
                        MoneyEngine.QTY_SCALE
                    )
                    val pendingOut = MoneyEngine.addExact(stockDeductions[product.id] ?: 0L, baseQtyMilli)
                    if (!allowNegativeStock && pendingOut > product.stockQtyMilli) {
                        return@withTransaction NexoraResult.Failure(
                            NexoraError.InsufficientStock(product.name, product.stockQtyMilli, pendingOut)
                        )
                    }
                    stockDeductions[product.id] = pendingOut

                    val calc = MoneyEngine.computeLineTotal(
                        unitPriceMinor = line.unitPriceMinor,
                        qtyMilli = line.qtyMilli,
                        lineDiscountMinor = line.lineDiscountMinor,
                        unitCostSnapshotMinor = 0L
                    )
                    val lineCogs = MoneyEngine.lineGrossMinor(product.purchasePriceMinor, baseQtyMilli)
                    lineNets.add(calc.netMinor)
                    totalCostSnapshot = MoneyEngine.addExact(totalCostSnapshot, lineCogs)

                    builtItems.add(
                        SaleItemEntity(
                            id = UUID.randomUUID().toString(),
                            saleId = saleId,
                            productId = product.id,
                            productNameSnapshot = product.name,
                            productCodeSnapshot = product.productCode,
                            unitNameSnapshot = line.unitName,
                            conversionFactorMilli = line.conversionFactorMilli,
                            qtyMilli = line.qtyMilli,
                            baseQtyMilli = baseQtyMilli,
                            unitPriceSnapshotMinor = line.unitPriceMinor,
                            unitCostSnapshotMinor = product.purchasePriceMinor,
                            lineDiscountMinor = calc.discountMinor,
                            lineTotalMinor = calc.netMinor,
                            lineCogsSnapshotMinor = lineCogs,
                            priceTier = line.priceTier
                        )
                    )
                }

                val invoice = MoneyEngine.computeInvoiceSummary(
                    lineNetsMinor = lineNets,
                    orderDiscountMinor = orderDiscountMinor,
                    taxRateBps = taxRateBps,
                    taxEnabled = taxEnabled,
                    taxInclusive = taxInclusive
                )

                var paidTotal = 0L
                val nonZeroLegs = paymentLegs.filter { it.amountMinor > 0L }
                for (leg in nonZeroLegs) {
                    paidTotal = MoneyEngine.addExact(paidTotal, leg.amountMinor)
                }
                if (paidTotal > invoice.totalMinor) {
                    return@withTransaction NexoraResult.Failure(
                        NexoraError.InvalidPaymentSplit(invoice.totalMinor, paidTotal)
                    )
                }
                val dueMinor = MoneyEngine.subtractExact(invoice.totalMinor, paidTotal)

                if (dueMinor > 0L) {
                    if (customer == null) {
                        return@withTransaction NexoraResult.Failure(
                            NexoraError.CustomerRequiredForCredit(dueMinor)
                        )
                    }
                    if (customer.creditLimitMinor > 0L) {
                        val projected = MoneyEngine.addExact(customer.receivableMinor, dueMinor)
                        if (projected > customer.creditLimitMinor) {
                            return@withTransaction NexoraResult.Failure(
                                NexoraError.CreditLimitExceeded(customer.creditLimitMinor, projected)
                            )
                        }
                    }
                }

                val receiptNo = nextFormattedNumber("RECEIPT", "NX", now)
                val sale = SaleEntity(
                    id = saleId,
                    receiptNo = receiptNo,
                    clientRequestId = clientRequestId,
                    customerId = customer?.id,
                    customerNameSnapshot = customer?.name,
                    priceTier = priceTier,
                    currencyCode = currency,
                    subtotalMinor = invoice.subtotalMinor,
                    orderDiscountMinor = invoice.orderDiscountMinor,
                    taxRateBps = if (taxEnabled) taxRateBps else 0L,
                    taxInclusive = taxInclusive,
                    taxMinor = invoice.taxMinor,
                    totalMinor = invoice.totalMinor,
                    paidMinor = paidTotal,
                    dueMinor = dueMinor,
                    totalCostSnapshotMinor = totalCostSnapshot,
                    status = SaleStatus.COMPLETED,
                    note = note.trim(),
                    soldAtEpochMs = now
                )
                db.saleDao().insert(sale)
                db.saleItemDao().insertAll(builtItems)

                // Deduct stock & record movement per item
                for (item in builtItems) {
                    db.productDao().adjustStock(item.productId, -item.baseQtyMilli, now)
                    db.stockMovementDao().insert(
                        StockMovementEntity(
                            id = UUID.randomUUID().toString(),
                            productId = item.productId,
                            movementType = StockMovementType.SALE_OUT,
                            qtyDeltaMilli = -item.baseQtyMilli,
                            unitCostSnapshotMinor = item.unitCostSnapshotMinor,
                            currencyCode = currency,
                            referenceType = "SALE",
                            referenceId = saleId,
                            reason = receiptNo,
                            clientRequestId = "sale_mv_${item.id}",
                            createdAtEpochMs = now
                        )
                    )
                }

                // Post payment legs to accounts
                val builtPayments = mutableListOf<SalePaymentEntity>()
                nonZeroLegs.forEachIndexed { idx, leg ->
                    val acct = db.financialAccountDao().getById(leg.accountId)
                        ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Account"))
                    MoneyEngine.assertSameCurrency(currency, acct.currencyCode)
                    val spId = UUID.randomUUID().toString()
                    builtPayments.add(
                        SalePaymentEntity(
                            id = spId,
                            saleId = saleId,
                            accountId = acct.id,
                            accountNameSnapshot = acct.name,
                            accountTypeSnapshot = acct.type,
                            currencyCode = currency,
                            amountMinor = leg.amountMinor,
                            paidAtEpochMs = now
                        )
                    )
                    db.financialAccountDao().adjustBalance(acct.id, leg.amountMinor, now)
                    db.accountTransactionDao().insert(
                        AccountTransactionEntity(
                            id = UUID.randomUUID().toString(),
                            accountId = acct.id,
                            txnType = AccountTransactionType.SALE_PAYMENT,
                            direction = TransactionDirection.IN,
                            amountMinor = leg.amountMinor,
                            currencyCode = currency,
                            referenceType = "SALE",
                            referenceId = saleId,
                            affectsOperatingExpense = false,
                            description = "Sale $receiptNo",
                            clientRequestId = "sale_pay_${clientRequestId}_$idx",
                            occurredAtEpochMs = now
                        )
                    )
                }
                if (builtPayments.isNotEmpty()) {
                    db.salePaymentDao().insertAll(builtPayments)
                }

                // Post customer receivable
                if (dueMinor > 0L && customer != null) {
                    db.customerDao().adjustReceivable(customer.id, dueMinor, now)
                }

                NexoraResult.Success(SaleDetailBundle(sale, builtItems, builtPayments))
            }
        } catch (e: CurrencyMismatchException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch("MMK", e.message ?: ""))
        } catch (e: FinancialOverflowException) {
            NexoraResult.Failure(NexoraError.Overflow(e.message ?: "Overflow"))
        } catch (e: IllegalArgumentException) {
            NexoraResult.Failure(NexoraError.Validation("checkout", e.message ?: "Invalid input"))
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Checkout failed"))
        }
    }

    suspend fun collectCustomerPayment(
        customerId: String,
        saleId: String?,
        accountId: String,
        amountMinor: Long,
        note: String,
        clientRequestId: String = UUID.randomUUID().toString()
    ): NexoraResult<Unit> {
        if (amountMinor <= 0L) return NexoraResult.Failure(NexoraError.Validation("amount", "Must be positive"))
        return try {
            db.withTransaction {
                if (db.customerPaymentDao().getByRequestId(clientRequestId) != null) {
                    return@withTransaction NexoraResult.Success(Unit)
                }
                val customer = db.customerDao().getById(customerId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Customer"))
                val account = db.financialAccountDao().getById(accountId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Account"))
                MoneyEngine.assertSameCurrency(customer.currencyCode, account.currencyCode)
                if (amountMinor > customer.receivableMinor) {
                    return@withTransaction NexoraResult.Failure(
                        NexoraError.Validation("amount", "Exceeds customer balance")
                    )
                }
                val now = System.currentTimeMillis()
                db.customerDao().adjustReceivable(customerId, -amountMinor, now)
                if (saleId != null) {
                    val sale = db.saleDao().getById(saleId)
                    if (sale != null && sale.dueMinor > 0L) {
                        val applied = minOf(amountMinor, sale.dueMinor)
                        db.saleDao().update(
                            sale.copy(
                                paidMinor = MoneyEngine.addExact(sale.paidMinor, applied),
                                dueMinor = MoneyEngine.subtractExact(sale.dueMinor, applied)
                            )
                        )
                    }
                }
                val cpId = UUID.randomUUID().toString()
                db.customerPaymentDao().insert(
                    CustomerPaymentEntity(
                        id = cpId,
                        customerId = customerId,
                        saleId = saleId,
                        accountId = accountId,
                        currencyCode = customer.currencyCode,
                        amountMinor = amountMinor,
                        note = note.trim(),
                        clientRequestId = clientRequestId,
                        paidAtEpochMs = now
                    )
                )
                db.financialAccountDao().adjustBalance(accountId, amountMinor, now)
                db.accountTransactionDao().insert(
                    AccountTransactionEntity(
                        id = UUID.randomUUID().toString(),
                        accountId = accountId,
                        txnType = AccountTransactionType.CUSTOMER_CREDIT_PAYMENT,
                        direction = TransactionDirection.IN,
                        amountMinor = amountMinor,
                        currencyCode = account.currencyCode,
                        referenceType = "CUSTOMER_PAYMENT",
                        referenceId = cpId,
                        affectsOperatingExpense = false,
                        description = note.ifBlank { "Credit payment: ${customer.name}" },
                        clientRequestId = "cp_txn_$clientRequestId",
                        occurredAtEpochMs = now
                    )
                )
                NexoraResult.Success(Unit)
            }
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Payment collection failed"))
        }
    }

    /**
     * Atomic Refund & Return.
     * - Reverses historical unitCostSnapshotMinor for restocked items.
     * - Reduces customer receivable first when sale still has due balance, refunding remainder from account.
     */
    suspend fun processRefund(
        saleId: String,
        lines: List<RefundLineRequest>,
        refundAccountId: String?,
        restockItems: Boolean,
        reason: String,
        clientRequestId: String = UUID.randomUUID().toString()
    ): NexoraResult<RefundEntity> {
        val validLines = lines.filter { it.qtyBaseMilli > 0L }
        if (validLines.isEmpty()) {
            return NexoraResult.Failure(NexoraError.Validation("refund", "Select at least one item"))
        }
        return try {
            db.withTransaction {
                val existing = db.refundDao().getByRequestId(clientRequestId)
                if (existing != null) return@withTransaction NexoraResult.Success(existing)

                val sale = db.saleDao().getById(saleId)
                    ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Sale"))
                val saleItems = db.saleItemDao().getForSale(saleId).associateBy { it.id }

                val now = System.currentTimeMillis()
                val refundId = UUID.randomUUID().toString()
                var refundTotalMinor = 0L
                var costReversalMinor = 0L
                val builtRefundItems = mutableListOf<RefundItemEntity>()

                for (req in validLines) {
                    val item = saleItems[req.saleItemId]
                        ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("SaleItem"))
                    val remaining = MoneyEngine.subtractExact(item.baseQtyMilli, item.refundedBaseQtyMilli)
                    if (req.qtyBaseMilli > remaining) {
                        return@withTransaction NexoraResult.Failure(
                            NexoraError.Validation("qty", "Exceeds refundable quantity")
                        )
                    }
                    // Proportional refund amount of lineTotalMinor based on base quantity
                    val lineRefund = MoneyEngine.mulDivHalfUp(
                        item.lineTotalMinor,
                        req.qtyBaseMilli,
                        item.baseQtyMilli
                    )
                    // Reverse historical cost snapshot for restocked goods
                    val lineCostRev = if (restockItems) {
                        MoneyEngine.lineGrossMinor(item.unitCostSnapshotMinor, req.qtyBaseMilli)
                    } else 0L

                    refundTotalMinor = MoneyEngine.addExact(refundTotalMinor, lineRefund)
                    costReversalMinor = MoneyEngine.addExact(costReversalMinor, lineCostRev)

                    builtRefundItems.add(
                        RefundItemEntity(
                            id = UUID.randomUUID().toString(),
                            refundId = refundId,
                            saleItemId = item.id,
                            productId = item.productId,
                            qtyBaseMilli = req.qtyBaseMilli,
                            refundAmountMinor = lineRefund,
                            costReversalMinor = lineCostRev,
                            restocked = restockItems
                        )
                    )
                }

                // Allocate order-level discount proportionally across refund if orderDiscount > 0
                if (sale.orderDiscountMinor > 0L && sale.subtotalMinor > 0L) {
                    val discShare = MoneyEngine.mulDivHalfUp(
                        refundTotalMinor,
                        sale.orderDiscountMinor,
                        sale.subtotalMinor
                    )
                    refundTotalMinor = MoneyEngine.subtractExact(refundTotalMinor, discShare).coerceAtLeast(0L)
                }

                // Reduce credit due first before paying out cash/wallet
                val creditReduced = minOf(refundTotalMinor, sale.dueMinor)
                val cashRefunded = MoneyEngine.subtractExact(refundTotalMinor, creditReduced)
                if (cashRefunded > 0L && refundAccountId == null) {
                    return@withTransaction NexoraResult.Failure(
                        NexoraError.Validation("account", "Select refund payment account")
                    )
                }

                val refundNo = nextFormattedNumber("REFUND", "RF", now)
                val refund = RefundEntity(
                    id = refundId,
                    refundNo = refundNo,
                    saleId = saleId,
                    refundAccountId = if (cashRefunded > 0L) refundAccountId else null,
                    currencyCode = sale.currencyCode,
                    refundTotalMinor = refundTotalMinor,
                    cashRefundedMinor = cashRefunded,
                    creditReducedMinor = creditReduced,
                    costReversalMinor = costReversalMinor,
                    restockItems = restockItems,
                    reason = reason.trim(),
                    clientRequestId = clientRequestId,
                    refundedAtEpochMs = now
                )
                db.refundDao().insert(refund)
                db.refundDao().insertItems(builtRefundItems)

                // Update sale items & stock
                for (ri in builtRefundItems) {
                    db.saleItemDao().addRefundedQty(ri.saleItemId, ri.qtyBaseMilli)
                    if (restockItems) {
                        val orig = saleItems[ri.saleItemId]!!
                        db.productDao().adjustStock(ri.productId, ri.qtyBaseMilli, now)
                        db.stockMovementDao().insert(
                            StockMovementEntity(
                                id = UUID.randomUUID().toString(),
                                productId = ri.productId,
                                movementType = StockMovementType.REFUND_RESTOCK,
                                qtyDeltaMilli = ri.qtyBaseMilli,
                                unitCostSnapshotMinor = orig.unitCostSnapshotMinor,
                                currencyCode = sale.currencyCode,
                                referenceType = "REFUND",
                                referenceId = refundId,
                                reason = refundNo,
                                clientRequestId = "rf_mv_${ri.id}",
                                createdAtEpochMs = now
                            )
                        )
                    }
                }

                // Update customer receivable
                if (creditReduced > 0L && sale.customerId != null) {
                    db.customerDao().adjustReceivable(sale.customerId, -creditReduced, now)
                }

                // Post cash refund transaction
                if (cashRefunded > 0L && refundAccountId != null) {
                    val acct = db.financialAccountDao().getById(refundAccountId)
                        ?: return@withTransaction NexoraResult.Failure(NexoraError.NotFound("Account"))
                    MoneyEngine.assertSameCurrency(sale.currencyCode, acct.currencyCode)
                    db.financialAccountDao().adjustBalance(acct.id, -cashRefunded, now)
                    db.accountTransactionDao().insert(
                        AccountTransactionEntity(
                            id = UUID.randomUUID().toString(),
                            accountId = acct.id,
                            txnType = AccountTransactionType.REFUND_OUT,
                            direction = TransactionDirection.OUT,
                            amountMinor = cashRefunded,
                            currencyCode = sale.currencyCode,
                            referenceType = "REFUND",
                            referenceId = refundId,
                            affectsOperatingExpense = false,
                            description = "Refund $refundNo (${sale.receiptNo})",
                            clientRequestId = "rf_txn_$clientRequestId",
                            occurredAtEpochMs = now
                        )
                    )
                }

                // Update sale status
                val updatedItems = db.saleItemDao().getForSale(saleId)
                val allRefunded = updatedItems.all { it.refundedBaseQtyMilli >= it.baseQtyMilli }
                val newStatus = if (allRefunded) SaleStatus.REFUNDED else SaleStatus.PARTIALLY_REFUNDED
                db.saleDao().update(
                    sale.copy(
                        dueMinor = MoneyEngine.subtractExact(sale.dueMinor, creditReduced),
                        status = newStatus
                    )
                )

                NexoraResult.Success(refund)
            }
        } catch (e: Exception) {
            NexoraResult.Failure(NexoraError.StorageError(e.message ?: "Refund failed"))
        }
    }

    private suspend fun nextFormattedNumber(key: String, prefix: String, nowMs: Long): String {
        val current = db.documentSequenceDao().get(key)?.nextNumber ?: 1L
        db.documentSequenceDao().upsert(DocumentSequenceEntity(key, current + 1L))
        val dateStr = SimpleDateFormat("yyMMdd", Locale.US).format(Date(nowMs))
        return "$prefix-$dateStr-${current.toString().padStart(4, '0')}"
    }
}
