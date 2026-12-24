package com.nexora.pos.feature.inventory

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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexora.pos.app.di.CoreAppContainer
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.inventory.AuditCountInput
import com.nexora.pos.core.data.receipt.ReceiptTimeFormatter
import com.nexora.pos.core.database.entity.AuditItemEntity
import com.nexora.pos.core.database.entity.AuditSessionEntity
import com.nexora.pos.core.database.entity.ProductEntity
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.localization.LocalNexoraStrings
import com.nexora.pos.core.localization.NexoraHubStrings
import com.nexora.pos.core.localization.NexoraPhase10Strings
import kotlinx.coroutines.launch

/**
 * Phase 10 Physical Inventory Audit UI exposing `commitAuditSession` and auditable session history.
 */
@Composable
fun InventoryAuditSection(
    container: CoreAppContainer,
    products: List<ProductEntity>,
    settings: NexoraSettings,
    hub: NexoraHubStrings,
    p10: NexoraPhase10Strings,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val auditSessions by container.inventoryRepository.auditSessions.collectAsStateWithLifecycle(emptyList())
    val activeProducts = remember(products) { products.filter { !it.isDeleted } }

    var sessionTitle by remember { mutableStateOf("") }
    var sessionNote by remember { mutableStateOf("") }
    var fullInventoryMode by remember { mutableStateOf(true) }
    val selectedIds = remember { mutableStateMapOf<String, Boolean>() }
    val countedTexts = remember { mutableStateMapOf<String, String>() }
    val reasonTexts = remember { mutableStateMapOf<String, String>() }

    var showReviewDialog by remember { mutableStateOf(false) }
    var reviewInputs by remember { mutableStateOf<List<Pair<ProductEntity, AuditCountInput>>>(emptyList()) }
    var auditRequestId by remember { mutableStateOf(container.idGenerator.nextId()) }
    var isSubmitting by remember { mutableStateOf(false) }

    var viewingSession by remember { mutableStateOf<AuditSessionEntity?>(null) }
    var viewingItems by remember { mutableStateOf<List<AuditItemEntity>>(emptyList()) }

    LaunchedEffect(viewingSession) {
        viewingItems = viewingSession?.let { container.database.auditDao().getItemsForSession(it.id) } ?: emptyList()
    }

    val auditedProducts = if (fullInventoryMode) {
        activeProducts
    } else {
        activeProducts.filter { selectedIds[it.id] == true }
    }

    LazyColumn(
        modifier = modifier.fillMaxWidth().testTag("inventory_audit_list"),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(p10.auditStartTitle, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    OutlinedTextField(
                        value = sessionTitle,
                        onValueChange = { sessionTitle = it },
                        label = { Text(p10.auditSessionTitle) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("audit_title_input")
                    )
                    OutlinedTextField(
                        value = sessionNote,
                        onValueChange = { sessionNote = it },
                        label = { Text(p10.auditSessionNote) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = fullInventoryMode,
                            onClick = { fullInventoryMode = true },
                            label = { Text(p10.auditModeAll) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("audit_mode_all")
                        )
                        FilterChip(
                            selected = !fullInventoryMode,
                            onClick = { fullInventoryMode = false },
                            label = { Text(p10.auditModeSelected) },
                            modifier = Modifier.heightIn(min = 48.dp).testTag("audit_mode_selected")
                        )
                    }
                    if (!fullInventoryMode) {
                        Text(p10.auditSelectProducts, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }

        if (activeProducts.isEmpty()) {
            item { Text(hub.noProductsYet, modifier = Modifier.padding(vertical = 12.dp)) }
        } else {
            items(activeProducts, key = { "audit_${it.id}" }) { p ->
                val isIncluded = fullInventoryMode || selectedIds[p.id] == true
                val countedStr = countedTexts[p.id] ?: QtyMilli(p.stockQtyMilli).format()
                val parsedCount = QtyMilli.parse(countedStr)
                val varianceMilli = if (parsedCount != null) parsedCount.value - p.stockQtyMilli else null

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(
                        1.dp,
                        if (isIncluded && varianceMilli != null && varianceMilli != 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outlineVariant
                    )
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            if (!fullInventoryMode) {
                                Checkbox(
                                    checked = selectedIds[p.id] == true,
                                    onCheckedChange = { selectedIds[p.id] = it }
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(p.name, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${p.productCode} • ${p10.auditExpectedStock}: ${QtyMilli(p.stockQtyMilli).format()} ${p.baseUnitName}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isIncluded && varianceMilli != null) {
                                val sign = if (varianceMilli > 0L) "+" else ""
                                Text(
                                    "$sign${QtyMilli(varianceMilli).format()}",
                                    fontWeight = FontWeight.Bold,
                                    color = if (varianceMilli == 0L) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                                )
                            }
                        }

                        if (isIncluded) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = countedStr,
                                    onValueChange = { countedTexts[p.id] = it },
                                    label = { Text(p10.auditCountedStock) },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    modifier = Modifier.weight(1f).testTag("audit_count_${p.productCode}")
                                )
                                OutlinedTextField(
                                    value = reasonTexts[p.id].orEmpty(),
                                    onValueChange = { reasonTexts[p.id] = it },
                                    label = { Text(p10.auditReasonHint) },
                                    singleLine = true,
                                    modifier = Modifier.weight(1.4f)
                                )
                            }
                        }
                    }
                }
            }

            item {
                Button(
                    onClick = {
                        if (auditedProducts.isEmpty()) {
                            onFeedback(p10.auditSelectProducts)
                            return@Button
                        }
                        val prepared = ArrayList<Pair<ProductEntity, AuditCountInput>>()
                        for (p in auditedProducts) {
                            val raw = countedTexts[p.id] ?: QtyMilli(p.stockQtyMilli).format()
                            val parsed = QtyMilli.parse(raw)
                            if (parsed == null || parsed.value < 0L) {
                                onFeedback("${p10.invalidInput} (${p.name})")
                                return@Button
                            }
                            prepared.add(p to AuditCountInput(p.id, parsed, reasonTexts[p.id].orEmpty()))
                        }
                        reviewInputs = prepared
                        auditRequestId = container.idGenerator.nextId()
                        showReviewDialog = true
                    },
                    enabled = auditedProducts.isNotEmpty() && !isSubmitting,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("audit_review_commit_button")
                ) {
                    Text(p10.auditReviewCommit)
                }
            }
        }

        item {
            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
            Text(p10.auditHistoryTitle, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
        }

        if (auditSessions.isEmpty()) {
            item {
                Text(p10.auditHistoryEmpty, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            items(auditSessions, key = { it.id }) { session ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewingSession = session }
                        .testTag("audit_history_item_${session.id}"),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(session.title, fontWeight = FontWeight.Bold)
                            val sign = if (session.totalVarianceMilli > 0L) "+" else ""
                            Text(
                                "${p10.auditNetVarianceLabel}: $sign${QtyMilli(session.totalVarianceMilli).format()}",
                                fontWeight = FontWeight.SemiBold,
                                color = if (session.totalVarianceMilli != 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }
                        Text(
                            "${ReceiptTimeFormatter.formatYangon(session.auditedAtEpochMs, settings.dateDisplayFormat, settings.timeDisplayFormat)} • ${p10.auditCheckedLabel}: ${session.checkedCount}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showReviewDialog) {
        val diffs = reviewInputs.filter { (p, input) -> input.countedQty.value != p.stockQtyMilli }
        val netVar = reviewInputs.sumOf { (p, input) -> input.countedQty.value - p.stockQtyMilli }
        AlertDialog(
            onDismissRequest = { if (!isSubmitting) showReviewDialog = false },
            title = { Text(p10.auditConfirmTitle) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(p10.auditConfirmBody, style = MaterialTheme.typography.bodySmall)
                    Text("${p10.auditCheckedLabel}: ${reviewInputs.size} • ${p10.auditDiscrepancy}: ${diffs.size}", fontWeight = FontWeight.SemiBold)
                    Text("${p10.auditNetVarianceLabel}: ${if (netVar > 0) "+" else ""}${QtyMilli(netVar).format()}", fontWeight = FontWeight.Bold)
                    HorizontalDivider()
                    diffs.forEach { (p, input) ->
                        val delta = input.countedQty.value - p.stockQtyMilli
                        val sign = if (delta > 0L) "+" else ""
                        Text(
                            "• ${p.name}: ${QtyMilli(p.stockQtyMilli).format()} → ${input.countedQty.format()} ($sign${QtyMilli(delta).format()})",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isSubmitting) return@Button
                        isSubmitting = true
                        scope.launch {
                            val res = container.inventoryRepository.commitAuditSession(
                                clientRequestId = auditRequestId,
                                title = sessionTitle.ifBlank { p10.auditStartTitle },
                                note = sessionNote,
                                counts = reviewInputs.map { it.second }
                            )
                            when (res) {
                                is NexoraResult.Success -> {
                                    showReviewDialog = false
                                    sessionTitle = ""
                                    sessionNote = ""
                                    countedTexts.clear()
                                    reasonTexts.clear()
                                    selectedIds.clear()
                                    onFeedback(p10.auditCommitSuccess)
                                }
                                is NexoraResult.Failure -> onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                            }
                            isSubmitting = false
                        }
                    },
                    enabled = !isSubmitting,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("audit_confirm_commit")
                ) { Text(p10.confirm) }
            },
            dismissButton = {
                TextButton(
                    onClick = { showReviewDialog = false },
                    enabled = !isSubmitting,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(hub.cancel) }
            }
        )
    }

    viewingSession?.let { session ->
        val prodById = remember(products) { products.associateBy { it.id } }
        AlertDialog(
            onDismissRequest = { viewingSession = null },
            title = { Text(session.title) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        ReceiptTimeFormatter.formatYangon(
                            session.auditedAtEpochMs,
                            settings.dateDisplayFormat,
                            settings.timeDisplayFormat
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (session.note.isNotBlank()) {
                        Text(session.note, style = MaterialTheme.typography.bodySmall)
                    }
                    HorizontalDivider()
                    viewingItems.forEach { item ->
                        val pName = prodById[item.productId]?.name ?: item.productId
                        val sign = if (item.varianceQtyMilli > 0L) "+" else ""
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(pName, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                            Text(
                                "${p10.auditExpectedStock}: ${QtyMilli(item.systemQtyMilli).format()} • ${p10.auditCountedStock}: ${QtyMilli(item.countedQtyMilli).format()} • ${p10.auditDiscrepancy}: $sign${QtyMilli(item.varianceQtyMilli).format()}",
                                style = MaterialTheme.typography.labelSmall
                            )
                            if (item.reason.isNotBlank()) {
                                Text(item.reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewingSession = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(hub.close)
                }
            }
        )
    }
}

/**
 * Reusable dialog to view, add, and edit alternate units (Dozen, Box, Pack, custom) for a product.
 */
@Composable
fun ProductUnitsDialog(
    container: CoreAppContainer,
    product: ProductEntity,
    settings: NexoraSettings,
    hub: NexoraHubStrings,
    p10: NexoraPhase10Strings,
    onFeedback: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val strings = LocalNexoraStrings.current
    val money: (Long) -> String = { strings.formatMoney(it, settings.currencyDisplayStyle) }
    val units by container.inventoryRepository.observeUnitsForProduct(product.id).collectAsStateWithLifecycle(emptyList())

    var editingId by remember { mutableStateOf<String?>(null) }
    var unitName by remember { mutableStateOf("") }
    var factorText by remember { mutableStateOf("12") }
    var retailText by remember { mutableStateOf((product.retailPriceMinor * 12L).toString()) }
    var wholesaleText by remember { mutableStateOf((product.wholesalePriceMinor * 12L).toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${p10.manageUnits} — ${product.name}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    "${hub.baseUnit}: ${product.baseUnitName} (1) • ${money(product.retailPriceMinor)}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold
                )
                if (units.isEmpty()) {
                    Text(p10.noAltUnits, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    units.forEach { u ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("${u.unitName} = ${QtyMilli(u.conversionFactorMilli).format()} ${product.baseUnitName}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                                Text("${hub.retailPrice}: ${money(u.retailPriceMinor)} • ${hub.wholesalePrice}: ${money(u.wholesalePriceMinor)}", style = MaterialTheme.typography.labelSmall)
                            }
                            TextButton(
                                onClick = {
                                    editingId = u.id
                                    unitName = u.unitName
                                    factorText = QtyMilli(u.conversionFactorMilli).format()
                                    retailText = u.retailPriceMinor.toString()
                                    wholesaleText = u.wholesalePriceMinor.toString()
                                },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) { Text(p10.edit) }
                        }
                    }
                }

                HorizontalDivider()
                Text(if (editingId == null) p10.addUnit else p10.edit, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("Dozen" to 12L, "Box" to 24L, "Pack" to 10L).forEach { (preset, mult) ->
                        OutlinedButton(
                            onClick = {
                                editingId = null
                                unitName = preset
                                factorText = mult.toString()
                                retailText = (product.retailPriceMinor * mult).toString()
                                wholesaleText = (product.wholesalePriceMinor * mult).toString()
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) { Text(preset) }
                    }
                }
                OutlinedTextField(unitName, { unitName = it }, label = { Text(p10.unitName) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    factorText,
                    { factorText = it },
                    label = { Text(p10.unitFactor) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    retailText,
                    { retailText = it },
                    label = { Text(hub.retailPrice) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    wholesaleText,
                    { wholesaleText = it },
                    label = { Text(hub.wholesalePrice) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val factor = QtyMilli.parse(factorText)
                    val retail = MoneyMinor.parse(retailText)
                    val wholesale = MoneyMinor.parse(wholesaleText)
                    if (factor == null || factor.value <= 0L || retail == null || wholesale == null) {
                        onFeedback(p10.invalidInput)
                        return@Button
                    }
                    scope.launch {
                        val res = container.inventoryRepository.saveProductUnit(
                            existingId = editingId,
                            productId = product.id,
                            unitName = unitName,
                            conversionFactorMilli = factor.value,
                            retailPrice = retail,
                            wholesalePrice = wholesale
                        )
                        when (res) {
                            is NexoraResult.Success -> {
                                editingId = null
                                unitName = ""
                                factorText = "12"
                                onFeedback(hub.successSaved)
                            }
                            is NexoraResult.Failure -> onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                        }
                    }
                },
                modifier = Modifier.heightIn(min = 48.dp).testTag("product_unit_save_button")
            ) { Text(hub.save) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.close) }
        }
    )
}
