package com.example.nexora.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.ReceiptLong
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.People
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.nexora.NexoraAppContainer
import com.example.nexora.data.db.CustomerEntity
import com.example.nexora.data.db.FinancialAccountEntity
import com.example.nexora.data.db.SaleEntity
import com.example.nexora.data.db.SaleStatus
import com.example.nexora.data.prefs.AppPreferences
import com.example.nexora.data.repo.RefundLineRequest
import com.example.nexora.data.repo.SaleDetailBundle
import com.example.nexora.domain.MoneyEngine
import com.example.nexora.domain.NexoraResult
import com.example.nexora.ui.components.GlassCard
import com.example.nexora.ui.components.NexoraBadge
import com.example.nexora.ui.components.NexoraEmptyState
import com.example.ui.theme.LocalNexoraColors
import com.example.ui.theme.tabular
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SalesCustomersTab(
    container: NexoraAppContainer,
    customers: List<CustomerEntity>,
    accounts: List<FinancialAccountEntity>,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var showEditor by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CustomerEntity?>(null) }
    var collecting by remember { mutableStateOf<CustomerEntity?>(null) }

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { editing = null; showEditor = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.customer_add)) }
        }
    ) { innerPadding ->
        if (customers.isEmpty()) {
            NexoraEmptyState(
                icon = Icons.Outlined.People,
                message = stringResource(R.string.customer_empty),
                modifier = Modifier.padding(innerPadding)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 88.dp)
            ) {
                items(customers, key = { it.id }) { cust ->
                    GlassCard(padding = PaddingValues(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(cust.name, style = MaterialTheme.typography.titleMedium)
                                if (cust.phone.isNotBlank()) Text(cust.phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    "${stringResource(R.string.customer_receivable)}: ${MoneyEngine.formatMoney(cust.receivableMinor)}",
                                    style = MaterialTheme.typography.labelLarge.tabular(),
                                    color = if (cust.receivableMinor > 0L) LocalNexoraColors.current.warning else LocalNexoraColors.current.success
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (cust.receivableMinor > 0L) {
                                    OutlinedButton(onClick = { collecting = cust }) {
                                        Text(stringResource(R.string.action_pay))
                                    }
                                }
                                IconButton(onClick = { editing = cust; showEditor = true }) {
                                    Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.action_edit))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        var name by remember { mutableStateOf(editing?.name.orEmpty()) }
        var phone by remember { mutableStateOf(editing?.phone.orEmpty()) }
        var address by remember { mutableStateOf(editing?.address.orEmpty()) }
        var limitText by remember { mutableStateOf(editing?.creditLimitMinor?.takeIf { it > 0L }?.toString().orEmpty()) }
        AlertDialog(
            onDismissRequest = { showEditor = false },
            title = { Text(stringResource(if (editing == null) R.string.customer_add else R.string.customer_edit)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.customer_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text(stringResource(R.string.customer_phone)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = address, onValueChange = { address = it }, label = { Text(stringResource(R.string.customer_address)) }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = limitText, onValueChange = { limitText = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.customer_credit_limit)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        when (val res = container.salesRepo.saveCustomer(editing?.id, name, phone, address, "", MoneyEngine.parseMoneyMinor(limitText) ?: 0L)) {
                            is NexoraResult.Success -> showEditor = false
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { showEditor = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    collecting?.let { cust ->
        var amtText by remember { mutableStateOf(cust.receivableMinor.toString()) }
        var acctId by remember { mutableStateOf(accounts.firstOrNull()?.id.orEmpty()) }
        var exp by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { collecting = null },
            title = { Text("${stringResource(R.string.customer_collect_payment)}: ${cust.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = amtText, onValueChange = { amtText = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.account_amount)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                    ExposedDropdownMenuBox(expanded = exp, onExpandedChange = { exp = !exp }) {
                        OutlinedTextField(value = accounts.firstOrNull { it.id == acctId }?.name.orEmpty(), onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.stock_payment_account)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(exp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = exp, onDismissRequest = { exp = false }) {
                            accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { acctId = a.id; exp = false }) }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val amt = MoneyEngine.parseMoneyMinor(amtText) ?: 0L
                    scope.launch {
                        when (val res = container.salesRepo.collectCustomerPayment(cust.id, null, acctId, amt, "")) {
                            is NexoraResult.Success -> collecting = null
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_confirm)) }
            },
            dismissButton = { TextButton(onClick = { collecting = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

@Composable
fun SalesHistoryTab(
    container: NexoraAppContainer,
    sales: List<SaleEntity>,
    onSelectSale: (SaleDetailBundle) -> Unit
) {
    val scope = rememberCoroutineScope()
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }

    if (sales.isEmpty()) {
        NexoraEmptyState(icon = Icons.Filled.ReceiptLong, message = stringResource(R.string.pos_no_sales))
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)
        ) {
            items(sales, key = { it.id }) { sale ->
                val extra = LocalNexoraColors.current
                val statusColor = when (sale.status) {
                    SaleStatus.REFUNDED -> extra.danger
                    SaleStatus.PARTIALLY_REFUNDED -> extra.warning
                    else -> extra.success
                }
                val statusRes = when (sale.status) {
                    SaleStatus.REFUNDED -> R.string.pos_status_refunded
                    SaleStatus.PARTIALLY_REFUNDED -> R.string.pos_status_partial_refund
                    else -> R.string.pos_status_completed
                }
                GlassCard(
                    padding = PaddingValues(14.dp),
                    onClick = {
                        scope.launch { container.salesRepo.getSaleDetail(sale.id)?.let(onSelectSale) }
                    }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(sale.receiptNo, style = MaterialTheme.typography.titleMedium.tabular())
                            Text(
                                "${dateFmt.format(Date(sale.soldAtEpochMs))} • ${sale.customerNameSnapshot ?: stringResource(R.string.pos_walk_in)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(4.dp))
                            NexoraBadge(stringResource(statusRes), statusColor)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                MoneyEngine.formatMoney(sale.totalMinor),
                                style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            if (sale.dueMinor > 0L) {
                                Text(
                                    "${stringResource(R.string.pos_credit_due)}: ${MoneyEngine.formatMoney(sale.dueMinor)}",
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = extra.warning
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReceiptDetailDialog(
    container: NexoraAppContainer,
    prefs: AppPreferences,
    bundle: SaleDetailBundle,
    accounts: List<FinancialAccountEntity>,
    onDismiss: () -> Unit,
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val savedMsg = stringResource(R.string.pos_saved_to_gallery)
    val receiptBitmap = remember(bundle, prefs) {
        container.receiptService.renderReceiptBitmap(bundle, prefs, widthPx = 576)
    }
    var showRefund by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${stringResource(R.string.pos_receipt_title)} • ${bundle.sale.receiptNo}") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Image(
                    bitmap = receiptBitmap.asImageBitmap(),
                    contentDescription = bundle.sale.receiptNo,
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().background(Color.White).padding(4.dp)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                when (val res = container.receiptService.saveReceiptToGallery(receiptBitmap, bundle.sale.receiptNo)) {
                                    is NexoraResult.Success -> onMessage(savedMsg)
                                    is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Filled.SaveAlt, contentDescription = null)
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                when (val res = container.receiptService.shareReceiptImage(receiptBitmap, bundle.sale.receiptNo)) {
                                    is NexoraResult.Success -> context.startActivity(res.data)
                                    is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Filled.Share, contentDescription = null)
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                when (val res = container.receiptService.printBitmapBluetooth(prefs.printerAddress, receiptBitmap, prefs.printerPaperWidthMm)) {
                                    is NexoraResult.Success -> onMessage("Printed")
                                    is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                                }
                            }
                        },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
                    ) {
                        Icon(Icons.Filled.Print, contentDescription = null)
                    }
                }
                if (bundle.sale.status != SaleStatus.REFUNDED) {
                    OutlinedButton(onClick = { showRefund = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.action_refund), color = LocalNexoraColors.current.danger)
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        }
    )

    if (showRefund) {
        val qtyMap = remember {
            mutableStateMapOf<String, String>().apply {
                bundle.items.forEach { put(it.id, "0") }
            }
        }
        var restock by remember { mutableStateOf(true) }
        var reason by remember { mutableStateOf("") }
        var acctId by remember { mutableStateOf(accounts.firstOrNull()?.id) }
        var exp by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showRefund = false },
            title = { Text(stringResource(R.string.action_refund)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    bundle.items.forEach { item ->
                        val refundable = MoneyEngine.subtractExact(item.baseQtyMilli, item.refundedBaseQtyMilli)
                        if (refundable > 0L) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.productNameSnapshot, style = MaterialTheme.typography.bodyMedium)
                                    Text("Max: ${MoneyEngine.formatQty(refundable)}", style = MaterialTheme.typography.labelSmall)
                                }
                                OutlinedTextField(
                                    value = qtyMap[item.id].orEmpty(),
                                    onValueChange = { qtyMap[item.id] = it },
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(0.35f)
                                )
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = restock, onCheckedChange = { restock = it })
                        Text(stringResource(R.string.pos_refund_restock), style = MaterialTheme.typography.bodySmall)
                    }
                    ExposedDropdownMenuBox(expanded = exp, onExpandedChange = { exp = !exp }) {
                        OutlinedTextField(value = accounts.firstOrNull { it.id == acctId }?.name.orEmpty(), onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.pos_refund_account)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(exp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = exp, onDismissRequest = { exp = false }) {
                            accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { acctId = a.id; exp = false }) }
                        }
                    }
                    OutlinedTextField(value = reason, onValueChange = { reason = it }, label = { Text(stringResource(R.string.pos_refund_reason)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val reqs = bundle.items.mapNotNull { item ->
                        val q = MoneyEngine.parseQtyMilli(qtyMap[item.id].orEmpty()) ?: 0L
                        if (q > 0L) RefundLineRequest(item.id, q) else null
                    }
                    scope.launch {
                        when (val res = container.salesRepo.processRefund(bundle.sale.id, reqs, acctId, restock, reason)) {
                            is NexoraResult.Success -> {
                                showRefund = false
                                onDismiss()
                                onMessage("Refund ${res.data.refundNo}")
                            }
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_confirm)) }
            },
            dismissButton = { TextButton(onClick = { showRefund = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}
