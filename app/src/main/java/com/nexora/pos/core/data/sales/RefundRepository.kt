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
import com.nexora.pos.core.database.entity.PaymentEntity
import com.nexora.pos.core.database.entity.RefundEntity
import com.nexora.pos.core.database.entity.RefundItemEntity
import com.nexora.pos.core.database.entity.SaleLineItemEntity
import com.nexora.pos.core.database.entity.StockMovementEntity
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.model.AccountTxnType
import com.nexora.pos.core.domain.model.DEFAULT_CURRENCY_CODE
import com.nexora.pos.core.domain.model.Direction
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.NexoraCurrencyException
import com.nexora.pos.core.domain.model.NexoraOverflowException
import com.nexora.pos.core.domain.model.PaymentPurpose
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.SaleStatus
import com.nexora.pos.core.domain.model.StockMovementType
import kotlinx.coroutines.flow.Flow

data class RefundLineRequest(
    val saleItemId: String,
    val qtyBase: QtyMilli
)

data class RefundWithItems(
    val refund: RefundEntity,
    val items: List<RefundItemEntity>
)

/**
 * Clean-rebuild Phase 4 repository managing full, partial, and sequential line-level refunds.
 *
 * Guarantees:
 * - Zero Float/Double math.
 * - Exact sequential refund clamping via FinancialEngine.computeSequentialRefundAmount (zero 1 MMK drift).
 * - Preserves locked Sale invariant: paidMinor + dueMinor + creditReducedByRefundMinor == totalMinor.
 * - Credit-reduction priority: reduces sale.dueMinor and customer.receivableMinor before cash payout.
 * - Historical customer_payment_allocations are NEVER mutated or deleted.
 * - Cash refund payout posts REFUND_PAYOUT (OUT, affectsOperatingExpense = false), never OTHER_INCOME.
 * - Restock vs non-restock COGS rules strictly enforced.
 */
class RefundRepository(
    private val db: NexoraDatabase,
    private val clock: Clock,
    private val idGenerator: IdGenerator,
    private val logger: NexoraLogger
) {
    fun observeRefundsForSale(saleId: String): Flow<List<RefundEntity>> =
        db.refundDao().observeForSale(saleId)

    suspend fun getRefundWithItems(refundId: String): RefundWithItems? {
        val refund = db.refundDao().getById(refundId) ?: return null
        val items = db.refundDao().getItemsForRefund(refundId)
        return RefundWithItems(refund, items)
    }

    suspend fun processRefund(
        clientRequestId: String,
        saleId: String,
        lines: List<RefundLineRequest>,
        refundAccountId: String?,
        restockItems: Boolean,
        reason: String = ""
    ): NexoraResult<String> {
        val cleanReqId = clientRequestId.trim()
        if (cleanReqId.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("refund.clientRequestId", "required"))
        }
        if (lines.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("refund.lines", "empty"))
        }

        val seenLineIds = HashSet<String>(lines.size)
        for ((idx, line) in lines.withIndex()) {
            if (!seenLineIds.add(line.saleItemId)) {
                return NexoraResult.Failure(
                    NexoraError.ValidationError("refund.lines[$idx].saleItemId", "duplicate")
                )
            }
            if (line.qtyBase.value <= 0L) {
                return NexoraResult.Failure(
                    NexoraError.ValidationError("refund.lines[$idx].qtyBase", "positive")
                )
            }
        }

        return try {
            val refundId = db.withTransaction {
                val existing = db.refundDao().getByRequestId(cleanReqId)
                if (existing != null) return@withTransaction existing.id

                val now = clock.nowEpochMs()
                if (DatabaseSupport.isInClosedPeriod(db, now)) {
                    throw ValidationSignal("refund.date", "closed_period")
                }

                val sale = db.saleDao().getById(saleId)
                    ?: throw MissingEntitySignal("sale")
                FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, sale.currencyCode)

                val allSaleItems = db.saleDao().getLineItems(sale.id)
                val saleItemById = allSaleItems.associateBy { it.id }
                val priorRefunds = db.refundDao().getForSale(sale.id)

                val priorRefundTotal = priorRefunds.fold(0L) { acc, r -> Math.addExact(acc, r.refundTotalMinor) }
                val priorTaxReversed = priorRefunds.fold(0L) { acc, r -> Math.addExact(acc, r.taxReversedMinor) }
                val maxRemainingTaxOnSale = (sale.taxMinor - priorTaxReversed).coerceAtLeast(0L)

                var refundTotal = 0L
                var totalCogsReversal = 0L
                var proportionalTaxTotal = 0L
                val refundedNowByLine = HashMap<String, Long>(lines.size)
                val preparedItems = ArrayList<PreparedRefundItem>(lines.size)

                for ((idx, req) in lines.withIndex()) {
                    val saleItem = saleItemById[req.saleItemId]
                        ?: throw ValidationSignal("refund.lines[$idx].saleItemId", "not_in_sale")
                    val remainingBase = Math.subtractExact(saleItem.baseQtyMilli, saleItem.refundedBaseQtyMilli)
                    if (req.qtyBase.value > remainingBase) {
                        throw ValidationSignal("refund.lines[$idx].qtyBase", "exceeds_remaining")
                    }

                    val lineRefundAmount = FinancialEngine.computeSequentialRefundAmount(
                        originalLineTotal = MoneyMinor(saleItem.lineTotalMinor),
                        originalBaseQty = QtyMilli(saleItem.baseQtyMilli),
                        alreadyRefundedBaseQty = QtyMilli(saleItem.refundedBaseQtyMilli),
                        alreadyRefundedAmount = MoneyMinor(saleItem.refundedAmountMinor),
                        refundBaseQty = req.qtyBase
                    ).value

                    val costReversal = if (restockItems) {
                        val priorLineRefundItems = db.refundDao().getItemsForSaleItem(saleItem.id)
                        val priorRestockedQty = priorLineRefundItems
                            .filter { it.restocked }
                            .fold(0L) { acc, item -> Math.addExact(acc, item.qtyBaseMilli) }
                        val priorCostReversed = priorLineRefundItems
                            .fold(0L) { acc, item -> Math.addExact(acc, item.costReversalMinor) }
                        val maxRemainingCogs = (saleItem.lineCogsSnapshotMinor - priorCostReversed).coerceAtLeast(0L)
                        val remainingAfter = Math.subtractExact(remainingBase, req.qtyBase.value)
                        if (remainingAfter == 0L && priorRestockedQty == saleItem.refundedBaseQtyMilli) {
                            maxRemainingCogs
                        } else {
                            val propCogs = FinancialEngine.mulDivHalfUp(
                                saleItem.lineCogsSnapshotMinor,
                                req.qtyBase.value,
                                saleItem.baseQtyMilli
                            )
                            minOf(propCogs, maxRemainingCogs)
                        }
                    } else {
                        0L
                    }

                    val lineTaxProp = if (saleItem.lineTaxMinor > 0L) {
                        FinancialEngine.mulDivHalfUp(
                            saleItem.lineTaxMinor,
                            req.qtyBase.value,
                            saleItem.baseQtyMilli
                        )
                    } else {
                        0L
                    }

                    refundTotal = Math.addExact(refundTotal, lineRefundAmount)
                    totalCogsReversal = Math.addExact(totalCogsReversal, costReversal)
                    proportionalTaxTotal = Math.addExact(proportionalTaxTotal, lineTaxProp)
                    refundedNowByLine[saleItem.id] = req.qtyBase.value

                    preparedItems.add(
                        PreparedRefundItem(
                            saleItem = saleItem,
                            qtyBaseMilli = req.qtyBase.value,
                            refundAmountMinor = lineRefundAmount,
                            costReversalMinor = costReversal
                        )
                    )
                }

                // Cap total cumulative refund at original sale total
                val maxRefundableOnSale = Math.subtractExact(sale.totalMinor, priorRefundTotal)
                if (refundTotal > maxRefundableOnSale) {
                    throw AllocationMismatchSignal(expected = maxRefundableOnSale, allocated = refundTotal)
                }

                // Check whether all line items across the sale are now completely refunded
                val allFullyRefunded = allSaleItems.all { item ->
                    val nowQty = refundedNowByLine[item.id] ?: 0L
                    Math.addExact(item.refundedBaseQtyMilli, nowQty) >= item.baseQtyMilli
                }
                val taxReversed = if (allFullyRefunded) {
                    maxRemainingTaxOnSale
                } else {
                    minOf(proportionalTaxTotal, maxRemainingTaxOnSale)
                }

                // Credit-reduction priority: reduce open due before issuing cash payout
                val creditReduced = minOf(sale.dueMinor, refundTotal)
                val cashRefunded = Math.subtractExact(refundTotal, creditReduced)

                val customer = if (creditReduced > 0L) {
                    val cId = sale.customerId ?: throw ValidationSignal("refund.customer", "missing_for_credit")
                    val found = db.customerDao().getById(cId) ?: throw MissingEntitySignal("customer")
                    FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, found.currencyCode)
                    if (found.receivableMinor < creditReduced) {
                        throw AllocationMismatchSignal(expected = found.receivableMinor, allocated = creditReduced)
                    }
                    found
                } else {
                    null
                }

                val payoutAccount = if (cashRefunded > 0L) {
                    val cleanAccountId = refundAccountId?.trim()
                    if (cleanAccountId.isNullOrEmpty()) {
                        throw ValidationSignal("refund.accountId", "required")
                    }
                    val found = db.financialAccountDao().getById(cleanAccountId)
                        ?: throw MissingEntitySignal("financial_account")
                    FinancialEngine.assertSameCurrency(DEFAULT_CURRENCY_CODE, found.currencyCode)
                    found
                } else {
                    null
                }

                val newRefundId = idGenerator.nextId()
                val refundNo = DatabaseSupport.nextDocumentNumber(db, DatabaseSupport.SEQ_REFUND, "REF")

                db.refundDao().insert(
                    RefundEntity(
                        id = newRefundId,
                        refundNo = refundNo,
                        clientRequestId = cleanReqId,
                        saleId = sale.id,
                        currencyCode = DEFAULT_CURRENCY_CODE,
                        refundTotalMinor = refundTotal,
                        cashRefundedMinor = cashRefunded,
                        creditReducedMinor = creditReduced,
                        taxReversedMinor = taxReversed,
                        cogsReversalMinor = totalCogsReversal,
                        refundAccountId = payoutAccount?.id,
                        restockItems = restockItems,
                        reason = reason.trim(),
                        refundedAtEpochMs = now
                    )
                )

                val refundItemEntities = ArrayList<RefundItemEntity>(preparedItems.size)
                for (item in preparedItems) {
                    refundItemEntities.add(
                        RefundItemEntity(
                            id = idGenerator.nextId(),
                            refundId = newRefundId,
                            saleItemId = item.saleItem.id,
                            productId = item.saleItem.productId,
                            qtyBaseMilli = item.qtyBaseMilli,
                            refundAmountMinor = item.refundAmountMinor,
                            costReversalMinor = item.costReversalMinor,
                            restocked = restockItems
                        )
                    )
                }
                db.refundDao().insertItems(refundItemEntities)

                for ((idx, item) in preparedItems.withIndex()) {
                    val nextRefundedQty = Math.addExact(item.saleItem.refundedBaseQtyMilli, item.qtyBaseMilli)
                    val nextRefundedAmt = Math.addExact(item.saleItem.refundedAmountMinor, item.refundAmountMinor)
                    db.saleDao().updateLineItem(
                        item.saleItem.copy(
                            refundedBaseQtyMilli = nextRefundedQty,
                            refundedAmountMinor = nextRefundedAmt
                        )
                    )

                    if (restockItems) {
                        db.productDao().adjustStock(item.saleItem.productId, item.qtyBaseMilli, now)
                        db.stockMovementDao().insert(
                            StockMovementEntity(
                                id = idGenerator.nextId(),
                                productId = item.saleItem.productId,
                                movementType = StockMovementType.REFUND_RESTOCK.name,
                                qtyDeltaMilli = item.qtyBaseMilli,
                                unitCostSnapshotMinor = item.saleItem.unitCostSnapshotMinor,
                                referenceType = "REFUND",
                                referenceId = newRefundId,
                                reason = "Refund $refundNo",
                                clientRequestId = "$cleanReqId-stk-$idx",
                                createdAtEpochMs = now
                            )
                        )
                    }
                }

                if (creditReduced > 0L && customer != null) {
                    db.customerDao().adjustReceivable(customer.id, -creditReduced, now)
                }

                if (cashRefunded > 0L && payoutAccount != null) {
                    val payId = idGenerator.nextId()
                    db.paymentDao().insert(
                        PaymentEntity(
                            id = payId,
                            clientRequestId = "$cleanReqId-pay",
                            purpose = PaymentPurpose.REFUND.name,
                            accountId = payoutAccount.id,
                            direction = Direction.OUT.name,
                            amountMinor = cashRefunded,
                            saleId = sale.id,
                            customerId = sale.customerId,
                            refundId = newRefundId,
                            note = "Refund $refundNo",
                            paidAtEpochMs = now
                        )
                    )
                    db.accountTxnDao().insert(
                        AccountTxnEntity(
                            id = idGenerator.nextId(),
                            clientRequestId = "$cleanReqId-txn",
                            accountId = payoutAccount.id,
                            txnType = AccountTxnType.REFUND_PAYOUT.name,
                            direction = Direction.OUT.name,
                            amountMinor = cashRefunded,
                            affectsOperatingExpense = false,
                            referenceType = "REFUND",
                            referenceId = newRefundId,
                            description = "Refund payout $refundNo",
                            occurredAtEpochMs = now
                        )
                    )
                    db.financialAccountDao().adjustBalance(payoutAccount.id, -cashRefunded, now)
                }

                val nextDue = Math.subtractExact(sale.dueMinor, creditReduced)
                val nextCreditReduced = Math.addExact(sale.creditReducedByRefundMinor, creditReduced)
                val invariantCheck = Math.addExact(Math.addExact(sale.paidMinor, nextDue), nextCreditReduced)
                if (invariantCheck != sale.totalMinor) {
                    throw AllocationMismatchSignal(expected = sale.totalMinor, allocated = invariantCheck)
                }

                db.saleDao().update(
                    sale.copy(
                        dueMinor = nextDue,
                        creditReducedByRefundMinor = nextCreditReduced,
                        status = if (allFullyRefunded) SaleStatus.REFUNDED.name else SaleStatus.PARTIAL_REFUND.name
                    )
                )

                logger.log(LogLevel.INFO, "REFUND", "Processed refund $refundNo (${preparedItems.size} lines)")
                newRefundId
            }
            NexoraResult.Success(refundId)
        } catch (v: ValidationSignal) {
            NexoraResult.Failure(NexoraError.ValidationError(v.field, v.rule))
        } catch (m: MissingEntitySignal) {
            NexoraResult.Failure(NexoraError.NotFound(m.entity))
        } catch (a: AllocationMismatchSignal) {
            NexoraResult.Failure(NexoraError.PaymentAllocationMismatch(a.expected, a.allocated))
        } catch (cur: NexoraCurrencyException) {
            NexoraResult.Failure(NexoraError.CurrencyMismatch(DEFAULT_CURRENCY_CODE, cur.message ?: "unknown"))
        } catch (_: NexoraOverflowException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("processRefund"))
        } catch (_: ArithmeticException) {
            NexoraResult.Failure(NexoraError.ArithmeticOverflow("processRefund"))
        } catch (e: SQLiteConstraintException) {
            NexoraResult.Failure(NexoraError.DatabaseFailure("CONSTRAINT", e.message ?: "constraint"))
        }
    }

    private data class PreparedRefundItem(
        val saleItem: SaleLineItemEntity,
        val qtyBaseMilli: Long,
        val refundAmountMinor: Long,
        val costReversalMinor: Long
    )

    private class MissingEntitySignal(val entity: String) : RuntimeException()
    private class ValidationSignal(val field: String, val rule: String) : RuntimeException()
    private class AllocationMismatchSignal(val expected: Long, val allocated: Long) : RuntimeException()
}
