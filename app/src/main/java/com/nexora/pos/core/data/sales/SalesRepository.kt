package com.nexora.pos.core.data.sales

import android.database.sqlite.SQLiteConstraintException
import androidx.room.withTransaction
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.CreditViolationReason
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LogLevel
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraLogger
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.database.DatabaseSupport
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.database.entity.AccountTxnEntity
import com.nexora.pos.core.database.entity.CustomerPaymentAllocationEntity
import com.nexora.pos.core.database.entity.FinancialAccountEntity
import com.nexora.pos.core.database.entity.PaymentEntity
import com.nexora.pos.core.database.entity.ProductEntity
import com.nexora.pos.core.database.entity.SaleEntity
import com.nexora.pos.core.database.entity.SaleLineItemEntity
import com.nexora.pos.core.database.entity.StockMovementEntity
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.engine.InvoiceLineInput
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.AccountType
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.Direction
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.NexoraCurrencyException
import com.nexora.pos.core.domain.model.NexoraOverflowException
import com.nexora.pos.core.domain.model.PaymentPurpose
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QTY_SCALE_MILLI
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import com.nexora.pos.core.domain.model.SaleStatus
import com.nexora.pos.core.domain.model.StockMovementType
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import kotlinx.coroutines.flow.Flow

/**
 * Clean-rebuild Phase 4 repository managing atomic POS Checkout & Sale history.
 *
 * Guarantees:
 * - Zero Float/Double math; all totals, order discounts, taxes, and COGS via FinancialEngine.
 * - Full immutable snapshots on SaleLineItemEntity (name, SKU, unit, factor, price, cost, tax, tier).
 * - Multi-line duplicate-product stock accumulation preventing overselling inside a single cart.
 * - Room write-transaction serialization preventing concurrent checkout overselling.
 * - Strict split-tender validation, cashTendered/changeMinor calculation, and customer credit gating.
 * - Idempotency via trimmed clientRequestId and closed-period protection.
 */
class SalesRepository(
    private val db: NexoraDatabase,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val logger: NexoraLogger
) {
    val allSales: Flow<List<SaleEntity>> = db.saleDao().observeAll()

    suspend fun getSaleById(saleId: String): SaleEntity? = db.saleDao().getById(saleId)

    suspend fun getLineItems(saleId: String): List<SaleLineItemEntity> =
        db.saleDao().getLineItems(saleId)

    suspend fun getAllocationsForSale(saleId: String): List<CustomerPaymentAllocationEntity> =
        db.paymentDao().getCustomerAllocationsForSale(saleId)

    suspend fun completeSale(
        clientRequestId: String,
        customerId: String?,
        priceTier: PriceTier,
        lines: List<SaleRequestLine>,
        orderDiscount: MoneyMinor = MoneyMinor.ZERO,
        taxEnabled: Boolean = false,
        taxRate: RateBps = RateBps.ZERO,
        taxInclusive: Boolean = false,
        paymentLegs: List<SalePaymentLeg>,
        cashTendered: MoneyMinor? = null,
        costingPolicy: CostingPolicy = CostingPolicy.WAC,
        note: String = "",
        allowNegativeStock: Boolean = false
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("sale.clientRequestId", "required"))
        }
        if (lines.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("sale.lines", "empty"))
        }
        if (orderDiscount.value < 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("sale.orderDiscount", "non_negative"))
        }
        if (cashTendered != null && cashTendered.value < 0L) {
            return NexoraResult.Failure(NexoraError.ValidationError("sale.cashTendered", "non_negative"))
        }

        return try {
            val saleId = db.withTransaction {
                val existing = db.saleDao().getByRequestId(cleanReqId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                if (DatabaseSupport.isInClosedPeriod(db, now)) {
                    throw ValidationSignal("sale.date", "closed_period")
                }

                // 1. Validate lines, snapshot products, and enforce cumulative stock availability
                val productCache = HashMap<String, ProductEntity>()
                val deductedByProduct = HashMap<String, Long>()
                val preparedLines = ArrayList<PreparedSaleLine>(lines.size)

                for ((idx, line) in lines.withIndex()) {
                    val cleanUnit = line.unitName.trim()
                    if (cleanUnit.isEmpty()) {
                        throw ValidationSignal("sale.lines[$idx].unitName", "required")
                    }
                    if (line.factorMilli <= 0L) {
                        throw ValidationSignal("sale.lines[$idx].factorMilli", "positive")
                    }
                    if (line.qty.value <= 0L) {
                        throw ValidationSignal("sale.lines[$idx].qty", "positive")
                    }
                    if (line.unitPrice.value < 0L) {
                        throw ValidationSignal("sale.lines[$idx].unitPrice", "non_negative")
                    }
                    if (line.lineDiscount.value < 0L) {
                        throw ValidationSignal("sale.lines[$idx].lineDiscount", "non_negative")
                    }

                    val product = productCache.getOrPut(line.productId) {
                        db.productDao().getById(line.productId)
                            ?: throw MissingEntitySignal("product:${line.productId}")
                    }
                    if (product.isDeleted) {
                        throw ValidationSignal("sale.lines[$idx].productId", "deleted")
                    }
                    FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, product.currencyCode)

                    val baseQtyMilli = FinancialEngine.mulDivHalfUp(
                        line.qty.value,
                        line.factorMilli,
                        QTY_SCALE_MILLI
                    )
                    if (baseQtyMilli <= 0L) {
                        throw ValidationSignal("sale.lines[$idx].baseQty", "positive")
                    }

                    val cumulativeDeducted = Math.addExact(
                        deductedByProduct[product.id] ?: 0L,
                        baseQtyMilli
                    )
                    if (!allowNegativeStock && product.stockQtyMilli < cumulativeDeducted) {
                        throw InsufficientStockSignal(
                            productName = product.name,
                            availableMilli = product.stockQtyMilli,
                            requestedMilli = cumulativeDeducted
                        )
                    }
                    deductedByProduct[product.id] = cumulativeDeducted

                    val unitCostSnapshot = when (costingPolicy) {
                        CostingPolicy.WAC -> product.avgCostMinor
                        CostingPolicy.LAST_PURCHASE_COST -> product.lastPurchaseCostMinor
                    }

                    preparedLines.add(
                        PreparedSaleLine(
                            request = line,
                            cleanUnit = cleanUnit,
                            product = product,
                            baseQtyMilli = baseQtyMilli,
                            unitCostSnapshotMinor = unitCostSnapshot
                        )
                    )
                }

                // 2. Compute exact invoice totals and line-level allocations
                val computedInvoice = FinancialEngine.computeInvoice(
                    lines = preparedLines.map {
                        InvoiceLineInput(
                            unitPrice = it.request.unitPrice,
                            qty = it.request.qty,
                            lineDiscount = it.request.lineDiscount,
                            baseQty = QtyMilli(it.baseQtyMilli),
                            unitCostSnapshot = MoneyMinor(it.unitCostSnapshotMinor)
                        )
                    },
                    orderDiscount = orderDiscount,
                    taxEnabled = taxEnabled,
                    taxRate = taxRate,
                    taxInclusive = taxInclusive
                )

                // 3. Validate split-tender payment legs & cash change
                val seenAccounts = HashSet<String>(paymentLegs.size)
                val validatedLegs = ArrayList<ValidatedPaymentLeg>(paymentLegs.size)
                var totalPaid = 0L
                var cashApplied = 0L

                for ((idx, leg) in paymentLegs.withIndex()) {
                    if (!seenAccounts.add(leg.accountId)) {
                        throw ValidationSignal("sale.paymentLegs[$idx].accountId", "duplicate")
                    }
                    if (leg.amount.value <= 0L) {
                        throw ValidationSignal("sale.paymentLegs[$idx].amount", "positive")
                    }
                    val account = db.financialAccountDao().getById(leg.accountId)
                        ?: throw MissingEntitySignal("financial_account:${leg.accountId}")
                    FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, account.currencyCode)
                    totalPaid = Math.addExact(totalPaid, leg.amount.value)
                    if (account.type == AccountType.CASH.name) {
                        cashApplied = Math.addExact(cashApplied, leg.amount.value)
                    }
                    validatedLegs.add(ValidatedPaymentLeg(account, leg.amount.value))
                }

                val grandTotal = computedInvoice.grandTotal.value
                if (totalPaid > grandTotal) {
                    throw AllocationMismatchSignal(expected = grandTotal, allocated = totalPaid)
                }

                val recordedCashTendered: Long
                val changeMinor: Long
                if (cashTendered != null) {
                    if (cashTendered.value > 0L && cashApplied == 0L) {
                        throw ValidationSignal("sale.cashTendered", "no_cash_leg")
                    }
                    changeMinor = if (cashApplied > 0L) {
                        FinancialEngine.computeCashChange(MoneyMinor(cashApplied), cashTendered).value
                    } else {
                        0L
                    }
                    recordedCashTendered = cashTendered.value
                } else {
                    recordedCashTendered = cashApplied
                    changeMinor = 0L
                }

                // 4. Validate customer & credit policy
                val dueMinor = Math.subtractExact(grandTotal, totalPaid)
                val customer = if (customerId != null) {
                    val found = db.customerDao().getById(customerId)
                        ?: throw MissingEntitySignal("customer")
                    FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, found.currencyCode)
                    found
                } else {
                    null
                }

                if (dueMinor > 0L) {
                    val violation = FinancialEngine.validateCustomerCredit(
                        hasCustomer = customer != null,
                        allowCredit = customer?.allowCredit ?: false,
                        creditLimit = customer?.creditLimitMinor?.let(::MoneyMinor),
                        currentReceivable = MoneyMinor(customer?.receivableMinor ?: 0L),
                        newDue = MoneyMinor(dueMinor)
                    )
                    if (violation != null) {
                        throw CreditViolationSignal(violation)
                    }
                }

                // 5. Persist sale header, immutable line snapshots, stock deductions, and ledger entries
                val newSaleId = idGenerator.nextId()
                val receiptNo = DatabaseSupport.nextDocumentNumber(db, DatabaseSupport.SEQ_RECEIPT, "RCP")

                db.saleDao().insert(
                    SaleEntity(
                        id = newSaleId,
                        receiptNo = receiptNo,
                        clientRequestId = cleanReqId,
                        customerId = customer?.id,
                        customerNameSnapshot = customer?.name,
                        priceTier = priceTier.name,
                        currencyCode = DEFAULT_CURRENCY_CODE,
                        subtotalMinor = computedInvoice.subtotal.value,
                        orderDiscountMinor = computedInvoice.orderDiscount.value,
                        taxRateBps = if (taxEnabled) taxRate.value else 0L,
                        taxInclusive = taxInclusive,
                        taxMinor = computedInvoice.taxTotal.value,
                        totalMinor = grandTotal,
                        cashTenderedMinor = recordedCashTendered,
                        changeMinor = changeMinor,
                        paidMinor = totalPaid,
                        dueMinor = dueMinor,
                        creditReducedByRefundMinor = 0L,
                        totalCogsSnapshotMinor = computedInvoice.totalCogsSnapshot.value,
                        status = SaleStatus.COMPLETED.name,
                        note = note.trim(),
                        soldAtEpochMs = now
                    )
                )

                val lineEntities = ArrayList<SaleLineItemEntity>(preparedLines.size)
                for (i in preparedLines.indices) {
                    val prep = preparedLines[i]
                    val comp = computedInvoice.lines[i]
                    lineEntities.add(
                        SaleLineItemEntity(
                            id = idGenerator.nextId(),
                            saleId = newSaleId,
                            productId = prep.product.id,
                            nameSnapshot = prep.product.name,
                            codeSnapshot = prep.product.productCode,
                            unitSnapshot = prep.cleanUnit,
                            factorMilli = prep.request.factorMilli,
                            qtyMilli = prep.request.qty.value,
                            baseQtyMilli = prep.baseQtyMilli,
                            refundedBaseQtyMilli = 0L,
                            refundedAmountMinor = 0L,
                            unitPriceSnapshotMinor = prep.request.unitPrice.value,
                            unitCostSnapshotMinor = prep.unitCostSnapshotMinor,
                            lineDiscountMinor = comp.lineDiscount.value,
                            allocatedOrderDiscountMinor = comp.allocatedOrderDiscount.value,
                            lineTaxMinor = comp.allocatedTax.value,
                            lineTotalMinor = comp.finalTotal.value,
                            lineCogsSnapshotMinor = comp.cogsSnapshot.value,
                            priceTier = prep.request.priceTier.name
                        )
                    )
                }
                db.saleDao().insertLineItems(lineEntities)

                for ((idx, prep) in preparedLines.withIndex()) {
                    db.productDao().adjustStock(prep.product.id, -prep.baseQtyMilli, now)
                    db.stockMovementDao().insert(
                        StockMovementEntity(
                            id = idGenerator.nextId(),
                            productId = prep.product.id,
                            movementType = StockMovementType.SALE_OUT.name,
                            qtyDeltaMilli = -prep.baseQtyMilli,
                            unitCostSnapshotMinor = prep.unitCostSnapshotMinor,
                            referenceType = "SALE",
                            referenceId = newSaleId,
                            reason = "Sale $receiptNo",
                            clientRequestId = "$cleanReqId-stk-$idx",
                            createdAtEpochMs = now
                        )
                    )
                }

                for ((idx, leg) in validatedLegs.withIndex()) {
                    val payId = idGenerator.nextId()
                    db.paymentDao().insert(
                        PaymentEntity(
                            id = payId,
                            clientRequestId = "$cleanReqId-pay-$idx",
                            purpose = PaymentPurpose.SALE.name,
                            accountId = leg.account.id,
                            direction = Direction.IN.name,
                            amountMinor = leg.amountMinor,
                            saleId = newSaleId,
                            customerId = customer?.id,
                            note = "Sale $receiptNo",
                            paidAtEpochMs = now
                        )
                    )
                    db.accountTxnDao().insert(
                        AccountTxnEntity(
                            id = idGenerator.nextId(),
                            clientRequestId = "$cleanReqId-txn-$idx",
                            accountId = leg.account.id,
                            txnType = AccountTxnType.SALE_PAYMENT.name,
                            direction = Direction.IN.name,
                            amountMinor = leg.amountMinor,
                            affectsOperatingExpense = false,
                            referenceType = "PAYMENT",
                            referenceId = payId,
                            description = "Sale payment $receiptNo",
                            occurredAtEpochMs = now
                        )
                    )
                    db.financialAccountDao().adjustBalance(leg.account.id, leg.amountMinor, now)
                }

                if (dueMinor > 0L && customer != null) {
                    db.customerDao().adjustReceivable(customer.id, dueMinor, now)
                }

                logger.log(LogLevel.INFO, "SALE", "Completed sale $receiptNo (${preparedLines.size} lines)")
                newSaleId
            }
            NexoraResult.Success(saleId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (s: InsufficientStockSignal) {
            NexoraResult.Failure(
                NexoraError.InsufficientStock(s.productName, s.availableMilli, s.requestedMilli)
            )
        } catch (c: CreditViolationSignal) {
            NexoraResult.Failure(NexoraError.CreditPolicyViolation(c.reason))
        } catch (a: AllocationMismatchSignal) {
            NexoraResult.Failure(NexoraError.PaymentAllocationMismatch(a.expected, a.allocated))
        } catch (cur: NexoraCurrencyException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(DEFAULT_CURRENCY_CODE, cur.message ?: "unknown"))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("completeSale"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("completeSale"))
        } catch (e: IllegalArgumentException) {
            NexoraResult.Failure(NexoraError.ValidationError("sale.calculation", e.message ?: "invalid"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    private data class PreparedSaleLine(
        val request: SaleRequestLine,
        val cleanUnit: String,
        val product: ProductEntity,
        val baseQtyMilli: Long,
        val unitCostSnapshotMinor: Long
    )

    private data class ValidatedPaymentLeg(
        val account: FinancialAccountEntity,
        val amountMinor: Long
    )

    private class MissingEntitySignal(val entity: String) : RuntimeException()
    private class ValidationSignal(val field: String, val rule: String) : RuntimeException()
    private class InsufficientStockSignal(
        val productName: String,
        val availableMilli: Long,
        val requestedMilli: Long
    ) : RuntimeException()
    private class CreditViolationSignal(val reason: CreditViolationReason) : RuntimeException()
    private class AllocationMismatchSignal(val expected: Long, val allocated: Long) : RuntimeException()
}
