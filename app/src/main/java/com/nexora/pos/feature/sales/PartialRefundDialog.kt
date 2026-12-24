package com.nexora.pos.feature.sales

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.nexora.pos.app.di.CoreAppContainer
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.sales.RefundLineRequest
import com.nexora.pos.core.database.entity.FinancialAccountEntity
import com.nexora.pos.core.database.entity.RefundEntity
import com.nexora.pos.core.database.entity.SaleEntity
import com.nexora.pos.core.database.entity.SaleLineItemEntity
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.domain.engine.FinancialEngine
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.localization.LocalNexoraStrings
import com.nexora.pos.core.localization.NexoraHubStrings
import com.nexora.pos.core.localization.NexoraPhase10Strings
import kotlinx.coroutines.launch

/**
 * Phase 10 line-by-line Partial / Full Refund dialog.
 * - Shows original, already refunded, and remaining refundable quantity per sale line.
 * - Strictly blocks over-refunds and duplicate submissions via fixed `clientRequestId`.
 * - Previews deterministic integer-safe refund total, proportional tax & COGS reversal,
 *   credit-reduction priority, and cash payout before confirming.
 */
@Composable
fun PartialRefundDialog(
    container: CoreAppContainer,
    sale: SaleEntity,
    accounts: List<FinancialAccountEntity>,
    defaultAccountId: String?,
    settings: NexoraSettings,
    hub: NexoraHubStrings,
    p10: NexoraPhase10Strings,
    onFeedback: (String) -> Unit,
    onRefundSuccess: (refundId: String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val strings = LocalNexoraStrings.current
    val money: (Long) -> String = { strings.formatMoney(it, settings.currencyDisplayStyle) }

    var saleLines by remember { mutableStateOf<List<SaleLineItemEntity>>(emptyList()) }
    var priorRefunds by remember { mutableStateOf<List<RefundEntity>>(emptyList()) }
    val selectedLines = remember { mutableStateMapOf<String, Boolean>() }
    val qtyTexts = remember { mutableStateMapOf<String, String>() }

    var reason by remember { mutableStateOf("") }
    var restock by remember { mutableStateOf(true) }
    var acctId by remember { mutableStateOf(defaultAccountId ?: accounts.firstOrNull()?.id) }
    var isSubmitting by remember { mutableStateOf(false) }
    val clientRequestId = remember(sale.id) { container.idGenerator.nextId() }

    LaunchedEffect(sale.id) {
        val loaded = container.salesRepository.getLineItems(sale.id)
        saleLines = loaded
        priorRefunds = container.database.refundDao().getForSale(sale.id)
        loaded.forEach { li ->
            val rem = (li.baseQtyMilli - li.refundedBaseQtyMilli).coerceAtLeast(0L)
            if (rem > 0L) {
                selectedLines[li.id] = false
                qtyTexts[li.id] = QtyMilli(rem).format()
            }
        }
    }

    // Live deterministic integer-safe preview matching RefundRepository.processRefund
    val priorTaxReversed = priorRefunds.fold(0L) { acc, r -> acc + r.taxReversedMinor }
    val maxRemainingTax = (sale.taxMinor - priorTaxReversed).coerceAtLeast(0L)
    var hasOverRefund = false
    var previewRefundTotal = 0L
    var previewTaxReversal = 0L
    var previewCogsReversal = 0L
    val selectedRequests = ArrayList<RefundLineRequest>()

    for (li in saleLines) {
        if (selectedLines[li.id] != true) continue
        val rem = (li.baseQtyMilli - li.refundedBaseQtyMilli).coerceAtLeast(0L)
        if (rem <= 0L) continue
        val q = QtyMilli.parse(qtyTexts[li.id].orEmpty())
        if (q == null || q.value <= 0L || q.value > rem) {
            hasOverRefund = true
            continue
        }
        val lineRefund = FinancialEngine.computeSequentialRefundAmount(
            originalLineTotal = MoneyMinor(li.lineTotalMinor),
            originalBaseQty = QtyMilli(li.baseQtyMilli),
            alreadyRefundedBaseQty = QtyMilli(li.refundedBaseQtyMilli),
            alreadyRefundedAmount = MoneyMinor(li.refundedAmountMinor),
            refundBaseQty = q
        ).value
        previewRefundTotal += lineRefund

        if (li.lineTaxMinor > 0L && li.lineTotalMinor > 0L) {
            val taxPart = if (q.value == rem) {
                val estTaxAllPrev = FinancialEngine.mulDivHalfUp(li.lineTaxMinor, li.refundedBaseQtyMilli, li.baseQtyMilli)
                (li.lineTaxMinor - estTaxAllPrev).coerceAtLeast(0L)
            } else {
                FinancialEngine.mulDivHalfUp(li.lineTaxMinor, q.value, li.baseQtyMilli)
            }
            previewTaxReversal += taxPart
        }

        if (restock) {
            val cogsPart = if (q.value == rem) {
                val prevCogs = FinancialEngine.mulDivHalfUp(li.lineCogsSnapshotMinor, li.refundedBaseQtyMilli, li.baseQtyMilli)
                (li.lineCogsSnapshotMinor - prevCogs).coerceAtLeast(0L)
            } else {
                FinancialEngine.mulDivHalfUp(li.lineCogsSnapshotMinor, q.value, li.baseQtyMilli)
            }
            previewCogsReversal += cogsPart
        }
        selectedRequests.add(RefundLineRequest(li.id, q))
    }
    previewTaxReversal = previewTaxReversal.coerceAtMost(maxRemainingTax)
    val previewCreditReduced = minOf(sale.dueMinor.coerceAtLeast(0L), previewRefundTotal)
    val previewCashPayout = (previewRefundTotal - previewCreditReduced).coerceAtLeast(0L)

    AlertDialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        title = { Text("${p10.refundPartialTitle} — ${sale.receiptNo}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                saleLines.forEach { li ->
                    val rem = (li.baseQtyMilli - li.refundedBaseQtyMilli).coerceAtLeast(0L)
                    val checked = selectedLines[li.id] == true
                    val qText = qtyTexts[li.id].orEmpty()
                    val parsedQ = QtyMilli.parse(qText)
                    val invalidQty = checked && (parsedQ == null || parsedQ.value <= 0L || parsedQ.value > rem)

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                enabled = rem > 0L,
                                onCheckedChange = { selectedLines[li.id] = it },
                                modifier = Modifier.testTag("refund_line_check_${li.codeSnapshot}")
                            )
                            Column(Modifier.weight(1f)) {
                                Text("${li.nameSnapshot} (${li.unitSnapshot})", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                Text(
                                    "${p10.refundLineOriginal}: ${QtyMilli(li.baseQtyMilli).format()} • ${p10.refundLineRemaining}: ${QtyMilli(rem).format()} • ${money(li.lineTotalMinor)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (checked && rem > 0L) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = qText,
                                    onValueChange = { qtyTexts[li.id] = it },
                                    label = { Text(p10.refundQtyInput) },
                                    isError = invalidQty,
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.weight(1f).testTag("refund_line_qty_${li.codeSnapshot}")
                                )
                                TextButton(
                                    onClick = { qtyTexts[li.id] = QtyMilli(rem).format() },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                ) { Text(QtyMilli(rem).format()) }
                            }
                            if (invalidQty) {
                                Text(p10.refundExceedsRemaining, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                    HorizontalDivider()
                }

                // Deterministic refund breakdown preview
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("${p10.refundEstimatedTotal}: ${money(previewRefundTotal)}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text("${p10.refundCreditReduction}: ${money(previewCreditReduced)}", style = MaterialTheme.typography.bodySmall)
                    Text("${p10.refundCashPayout}: ${money(previewCashPayout)}", style = MaterialTheme.typography.bodySmall)
                    Text("${p10.refundTaxReversal}: ${money(previewTaxReversal)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("${p10.refundCogsReversal}: ${money(previewCogsReversal)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it },
                    label = { Text(hub.refundReason) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(hub.refundRestock, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    Switch(restock, { restock = it })
                }
                if (previewCashPayout > 0L && accounts.isNotEmpty()) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        accounts.forEach { a ->
                            FilterChip(
                                selected = acctId == a.id,
                                onClick = { acctId = a.id },
                                label = { Text(a.name) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    if (isSubmitting) return@Button
                    if (selectedRequests.isEmpty()) {
                        onFeedback(p10.refundNoLinesSelected)
                        return@Button
                    }
                    if (hasOverRefund) {
                        onFeedback(p10.refundExceedsRemaining)
                        return@Button
                    }
                    isSubmitting = true
                    scope.launch {
                        val res = container.refundRepository.processRefund(
                            clientRequestId = clientRequestId,
                            saleId = sale.id,
                            lines = selectedRequests,
                            refundAccountId = if (previewCashPayout > 0L) acctId else null,
                            restockItems = restock,
                            reason = reason
                        )
                        when (res) {
                            is NexoraResult.Success -> {
                                onFeedback(hub.refundDone)
                                onRefundSuccess(res.value)
                            }
                            is NexoraResult.Failure -> {
                                onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                            }
                        }
                        isSubmitting = false
                    }
                },
                enabled = !isSubmitting && selectedRequests.isNotEmpty() && !hasOverRefund,
                modifier = Modifier.heightIn(min = 48.dp).testTag("partial_refund_confirm_button")
            ) { Text(if (isSubmitting) p10.refundSubmitting else hub.refundConfirm) }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSubmitting,
                modifier = Modifier.heightIn(min = 48.dp)
            ) { Text(hub.cancel) }
        }
    )
}
