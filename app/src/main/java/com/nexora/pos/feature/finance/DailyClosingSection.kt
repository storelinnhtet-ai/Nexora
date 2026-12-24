package com.nexora.pos.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexora.pos.app.di.CoreAppContainer
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.receipt.ReceiptTimeFormatter
import com.nexora.pos.core.data.reports.DailyClosingRepository
import com.nexora.pos.core.data.reports.DailyClosingSnapshot
import com.nexora.pos.core.database.entity.DailyClosingEntity
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.localization.LocalNexoraStrings
import com.nexora.pos.core.localization.NexoraHubStrings
import com.nexora.pos.core.localization.NexoraPhase10Strings
import kotlinx.coroutines.launch

/**
 * Phase 10 X / Z Daily Closing view backed by the existing `daily_closings` table.
 * - Live X Report (non-final preview, does not lock the period).
 * - Z Report finalization with counted-cash variance preview, duplicate-close guard,
 *   and Asia/Yangon business date boundaries.
 * - Immutable closed Z Report history viewer.
 */
@Composable
fun DailyClosingSection(
    container: CoreAppContainer,
    settings: NexoraSettings,
    hub: NexoraHubStrings,
    p10: NexoraPhase10Strings,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val strings = LocalNexoraStrings.current
    val money: (Long) -> String = { strings.formatMoney(it, settings.currencyDisplayStyle) }

    val history by container.dailyClosingRepository.closingHistory.collectAsStateWithLifecycle(emptyList())
    var refreshTick by remember { mutableIntStateOf(0) }
    var xSnapshot by remember { mutableStateOf<DailyClosingSnapshot?>(null) }
    var alreadyClosed by remember { mutableStateOf(false) }
    var showZConfirm by remember { mutableStateOf(false) }
    var viewingEntity by remember { mutableStateOf<DailyClosingEntity?>(null) }
    var isSubmitting by remember { mutableStateOf(false) }
    var zRequestId by remember { mutableStateOf(container.idGenerator.nextId()) }

    LaunchedEffect(refreshTick, history.size) {
        val now = container.clock.nowEpochMs()
        xSnapshot = container.dailyClosingRepository.buildXReport(now)
        alreadyClosed = container.dailyClosingRepository.isDateAlreadyClosed(now)
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth().testTag("daily_closing_list"),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth().testTag("x_report_card"),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(p10.xReportTitle, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (alreadyClosed) p10.closingAlreadyClosed else p10.xReportSubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (alreadyClosed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = { refreshTick++ },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("x_report_refresh")
                        ) {
                            Icon(Icons.Outlined.Refresh, contentDescription = p10.xReportTitle)
                        }
                    }

                    xSnapshot?.let { snap ->
                        ClosingSnapshotBody(snap = snap, money = money, p10 = p10)
                    }

                    if (alreadyClosed) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(Icons.Outlined.Lock, contentDescription = null)
                                Text(p10.closingAlreadyClosed, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else {
                        Button(
                            onClick = {
                                zRequestId = container.idGenerator.nextId()
                                showZConfirm = true
                            },
                            enabled = xSnapshot != null && !isSubmitting,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("close_day_z_button")
                        ) {
                            Icon(Icons.Outlined.Lock, contentDescription = null)
                            Text("  ${p10.closeDayAction}")
                        }
                    }
                }
            }
        }

        item {
            Text(
                p10.closingHistoryTitle,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 6.dp)
            )
        }

        if (history.isEmpty()) {
            item {
                Text(
                    p10.closingEmpty,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
        } else {
            items(history, key = { it.id }) { entity ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewingEntity = entity }
                        .testTag("z_report_history_item_${entity.zReportNo}"),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(entity.zReportNo, fontWeight = FontWeight.Bold)
                            Text(money(entity.netSalesMinor), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        }
                        Text(
                            "${ReceiptTimeFormatter.formatYangon(entity.closedAtEpochMs, settings.dateDisplayFormat, settings.timeDisplayFormat)} • ${entity.timezoneId}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${p10.expectedCash}: ${money(entity.expectedCashMinor)}", style = MaterialTheme.typography.labelSmall)
                            Text(
                                "${p10.cashVariance}: ${signedMoney(entity.varianceMinor, money)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (entity.varianceMinor != 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    if (showZConfirm) {
        val snap = xSnapshot
        var countedText by remember(snap) { mutableStateOf((snap?.expectedCashMinor ?: 0L).toString()) }
        var note by remember { mutableStateOf("") }
        val parsedCounted = MoneyMinor.parse(countedText)
        val previewVariance = if (parsedCounted != null && snap != null) {
            parsedCounted.value - snap.expectedCashMinor
        } else null

        AlertDialog(
            onDismissRequest = { if (!isSubmitting) showZConfirm = false },
            title = { Text(p10.closingConfirmTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(p10.closingConfirmBody, style = MaterialTheme.typography.bodySmall)
                    snap?.let {
                        Text("${p10.expectedCash}: ${money(it.expectedCashMinor)}", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedTextField(
                        value = countedText,
                        onValueChange = { countedText = it },
                        label = { Text(p10.countedCash) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        modifier = Modifier.fillMaxWidth().testTag("z_report_counted_input")
                    )
                    previewVariance?.let { v ->
                        Text(
                            "${p10.cashVariance}: ${signedMoney(v, money)}",
                            fontWeight = FontWeight.Bold,
                            color = if (v != 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                        )
                    }
                    OutlinedTextField(
                        value = note,
                        onValueChange = { note = it },
                        label = { Text(p10.varianceNote) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("z_report_note_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val counted = MoneyMinor.parse(countedText)
                        if (counted == null || counted.value < 0L) {
                            onFeedback(p10.invalidInput)
                            return@Button
                        }
                        if (isSubmitting) return@Button
                        isSubmitting = true
                        scope.launch {
                            val res = container.dailyClosingRepository.closeZReport(
                                clientRequestId = zRequestId,
                                anchorEpochMs = container.clock.nowEpochMs(),
                                countedCash = counted,
                                varianceNote = note
                            )
                            when (res) {
                                is NexoraResult.Success -> {
                                    showZConfirm = false
                                    refreshTick++
                                    viewingEntity = res.value
                                    onFeedback(p10.closingSuccess)
                                }
                                is NexoraResult.Failure -> {
                                    onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                                }
                            }
                            isSubmitting = false
                        }
                    },
                    enabled = !isSubmitting && parsedCounted != null && parsedCounted.value >= 0L,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("z_report_confirm_button")
                ) { Text(p10.confirm) }
            },
            dismissButton = {
                TextButton(
                    onClick = { showZConfirm = false },
                    enabled = !isSubmitting,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(hub.cancel) }
            }
        )
    }

    viewingEntity?.let { entity ->
        val parsed = remember(entity) { DailyClosingRepository.parseSnapshot(entity) }
        AlertDialog(
            onDismissRequest = { viewingEntity = null },
            title = { Text("${p10.zReportTitle} — ${entity.zReportNo}") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        ReceiptTimeFormatter.formatYangon(
                            entity.closedAtEpochMs,
                            settings.dateDisplayFormat,
                            settings.timeDisplayFormat
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (parsed != null) {
                        ClosingSnapshotBody(snap = parsed, money = money, p10 = p10)
                    } else {
                        ClosingRow(p10.expectedCash, money(entity.expectedCashMinor), true)
                        ClosingRow(p10.countedCash, money(entity.countedCashMinor), false)
                        ClosingRow(p10.cashVariance, signedMoney(entity.varianceMinor, money), entity.varianceMinor != 0L)
                    }
                    if (entity.varianceNote.isNotBlank()) {
                        Text("${p10.varianceNote}: ${entity.varianceNote}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewingEntity = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(hub.close)
                }
            }
        )
    }
}

@Composable
private fun ClosingSnapshotBody(
    snap: DailyClosingSnapshot,
    money: (Long) -> String,
    p10: NexoraPhase10Strings
) {
    val strings = LocalNexoraStrings.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${snap.businessDate} (${snap.timezoneId})", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
        HorizontalDivider()
        ClosingRow(p10.openingCash, money(snap.openingCashMinor), false)
        ClosingRow(p10.cashSales, "+${money(snap.cashSalesMinor)}", false)
        ClosingRow(p10.cashCreditCollected, "+${money(snap.cashCustomerCreditMinor)}", false)
        ClosingRow(p10.cashOtherIncome, "+${money(snap.cashOtherIncomeMinor)}", false)
        ClosingRow(p10.cashRefunds, "-${money(snap.cashRefundsMinor)}", false)
        ClosingRow(p10.cashExpenses, "-${money(snap.cashOperatingExpensesMinor)}", false)
        ClosingRow(p10.cashSupplierPayments, "-${money(snap.cashSupplierPaymentsMinor)}", false)
        ClosingRow(p10.cashTransfersIn, "+${money(snap.cashTransfersInMinor)}", false)
        ClosingRow(p10.cashTransfersOut, "-${money(snap.cashTransfersOutMinor)}", false)
        ClosingRow(p10.cashReconAdj, signedMoney(snap.cashReconciliationAdjustmentMinor, money), false)
        HorizontalDivider()
        ClosingRow(p10.expectedCash, money(snap.expectedCashMinor), true)
        snap.countedCashMinor?.let { counted ->
            ClosingRow(p10.countedCash, money(counted), false)
        }
        snap.varianceMinor?.let { v ->
            ClosingRow(p10.cashVariance, signedMoney(v, money), true)
        }

        HorizontalDivider()
        Text(p10.channelBalancesTitle, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
        ClosingRow("Cash", money(snap.cashAccountsTotalMinor), false)
        ClosingRow("KBZPay", money(snap.kbzPayTotalMinor), false)
        ClosingRow("WavePay", money(snap.wavePayTotalMinor), false)
        ClosingRow(p10.bankBalance, money(snap.bankTotalMinor), false)
        if (snap.otherMobileTotalMinor != 0L) {
            ClosingRow(p10.otherMobileBalance, money(snap.otherMobileTotalMinor), false)
        }

        HorizontalDivider()
        Text(p10.pnlSummaryTitle, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
        ClosingRow("${strings.reportsGrossSales} (${snap.salesCount})", money(snap.totalSalesMinor), false)
        ClosingRow("${strings.reportsRefunds} (${snap.refundCount})", "-${money(snap.refundsMinor)}", false)
        ClosingRow(strings.reportsNetSales, money(snap.netSalesMinor), true)
        ClosingRow("COGS", "-${money(snap.cogsMinor)}", false)
        ClosingRow(strings.reportsGrossProfit, money(snap.grossProfitMinor), true)
        ClosingRow(strings.reportsOperatingExpenses, "-${money(snap.operatingExpensesMinor)}", false)
        ClosingRow(strings.reportsOtherIncome, "+${money(snap.otherIncomeMinor)}", false)
        ClosingRow(strings.reportsNetProfit, money(snap.netProfitMinor), true)
        Text(
            p10.supplierNonOpExNote,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

@Composable
private fun ClosingRow(label: String, value: String, bold: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (bold) FontWeight.Bold else FontWeight.Medium,
            color = if (bold) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun signedMoney(value: Long, money: (Long) -> String): String = when {
    value > 0L -> "+${money(value)}"
    value < 0L -> "-${money(-value)}"
    else -> money(0L)
}
