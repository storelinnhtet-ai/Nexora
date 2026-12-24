package com.example.nexora.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.nexora.NexoraAppContainer
import com.example.nexora.data.db.CategoryEntity
import com.example.nexora.data.db.FinancialAccountEntity
import com.example.nexora.data.db.ProductEntity
import com.example.nexora.data.db.StockMovementEntity
import com.example.nexora.data.db.StockMovementType
import com.example.nexora.data.db.SupplierEntity
import com.example.nexora.data.repo.AuditDraftEntry
import com.example.nexora.domain.MoneyEngine
import com.example.nexora.domain.NexoraResult
import com.example.nexora.ui.components.GlassCard
import com.example.nexora.ui.components.NexoraBadge
import com.example.nexora.ui.components.NexoraEmptyState
import com.example.nexora.ui.components.SectionHeader
import com.example.ui.theme.LocalNexoraColors
import com.example.ui.theme.tabular
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun InventoryCategoriesTab(
    container: NexoraAppContainer,
    categories: List<CategoryEntity>,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var showDialog by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<CategoryEntity?>(null) }
    val errGeneric = stringResource(R.string.error_generic)

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { editing = null; showDialog = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.category_add)) }
        }
    ) { innerPadding ->
        if (categories.isEmpty()) {
            NexoraEmptyState(
                icon = Icons.Outlined.Category,
                message = stringResource(R.string.category_empty),
                modifier = Modifier.padding(innerPadding)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 88.dp)
            ) {
                items(categories, key = { it.id }) { cat ->
                    val imgFile = remember(cat.imagePath) { container.imageStorage.resolveFile(cat.imagePath) }
                    GlassCard(padding = PaddingValues(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Box(
                                modifier = Modifier.size(48.dp).clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                if (imgFile != null) {
                                    AsyncImage(model = imgFile, contentDescription = cat.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                } else {
                                    Icon(Icons.Outlined.Category, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                }
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(cat.name, style = MaterialTheme.typography.titleMedium)
                                if (cat.description.isNotBlank()) {
                                    Text(cat.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (cat.isArchived) {
                                NexoraBadge(stringResource(R.string.product_archived_badge), MaterialTheme.colorScheme.onSurfaceVariant)
                                IconButton(onClick = { scope.launch { container.inventoryRepo.setCategoryArchived(cat.id, false) } }) {
                                    Icon(Icons.Filled.Restore, contentDescription = stringResource(R.string.action_restore))
                                }
                            } else {
                                IconButton(onClick = { editing = cat; showDialog = true }) {
                                    Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.action_edit))
                                }
                                IconButton(onClick = { scope.launch { container.inventoryRepo.setCategoryArchived(cat.id, true) } }) {
                                    Icon(Icons.Filled.Archive, contentDescription = stringResource(R.string.action_archive))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDialog) {
        var name by remember { mutableStateOf(editing?.name.orEmpty()) }
        var desc by remember { mutableStateOf(editing?.description.orEmpty()) }
        var imgPath by remember { mutableStateOf(editing?.imagePath) }
        val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) {
                scope.launch { container.imageStorage.importImage(uri, isCategory = true)?.let { imgPath = it } }
            }
        }
        AlertDialog(
            onDismissRequest = { showDialog = false },
            title = { Text(stringResource(if (editing == null) R.string.category_add else R.string.action_edit)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        val file = remember(imgPath) { container.imageStorage.resolveFile(imgPath) }
                        Box(
                            modifier = Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            if (file != null) AsyncImage(model = file, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            else Icon(Icons.Outlined.PhotoCamera, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                        OutlinedButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                            Text(stringResource(R.string.action_pick_photo))
                        }
                    }
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.category_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = desc, onValueChange = { desc = it }, label = { Text(stringResource(R.string.category_desc)) }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        when (val res = container.inventoryRepo.saveCategory(editing?.id, name, desc, imgPath)) {
                            is NexoraResult.Success -> showDialog = false
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage.ifBlank { errGeneric })
                        }
                    }
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { showDialog = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InventorySuppliersTab(
    container: NexoraAppContainer,
    suppliers: List<SupplierEntity>,
    accounts: List<FinancialAccountEntity>,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var showAdd by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<SupplierEntity?>(null) }
    var payingSupplier by remember { mutableStateOf<SupplierEntity?>(null) }

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { editing = null; showAdd = true },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) { Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.supplier_add)) }
        }
    ) { innerPadding ->
        if (suppliers.isEmpty()) {
            NexoraEmptyState(
                icon = Icons.Outlined.LocalShipping,
                message = stringResource(R.string.supplier_empty),
                modifier = Modifier.padding(innerPadding)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 88.dp)
            ) {
                items(suppliers, key = { it.id }) { sup ->
                    GlassCard(padding = PaddingValues(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(sup.name, style = MaterialTheme.typography.titleMedium)
                                if (sup.phone.isNotBlank()) Text(sup.phone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    "${stringResource(R.string.supplier_payable)}: ${MoneyEngine.formatMoney(sup.payableMinor)}",
                                    style = MaterialTheme.typography.labelLarge.tabular(),
                                    color = if (sup.payableMinor > 0L) LocalNexoraColors.current.warning else LocalNexoraColors.current.success
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (sup.payableMinor > 0L) {
                                    OutlinedButton(onClick = { payingSupplier = sup }) {
                                        Text(stringResource(R.string.action_pay))
                                    }
                                }
                                IconButton(onClick = { editing = sup; showAdd = true }) {
                                    Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.action_edit))
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAdd) {
        var name by remember { mutableStateOf(editing?.name.orEmpty()) }
        var phone by remember { mutableStateOf(editing?.phone.orEmpty()) }
        var address by remember { mutableStateOf(editing?.address.orEmpty()) }
        var openingPay by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAdd = false },
            title = { Text(stringResource(if (editing == null) R.string.supplier_add else R.string.action_edit)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.supplier_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = phone, onValueChange = { phone = it }, label = { Text(stringResource(R.string.customer_phone)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = address, onValueChange = { address = it }, label = { Text(stringResource(R.string.customer_address)) }, modifier = Modifier.fillMaxWidth())
                    if (editing == null) {
                        OutlinedTextField(value = openingPay, onValueChange = { openingPay = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.supplier_payable)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        when (val res = container.inventoryRepo.saveSupplier(editing?.id, name, phone, address, "", MoneyEngine.parseMoneyMinor(openingPay) ?: 0L)) {
                            is NexoraResult.Success -> showAdd = false
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { showAdd = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    payingSupplier?.let { sup ->
        var amtText by remember { mutableStateOf(sup.payableMinor.toString()) }
        var acctId by remember { mutableStateOf(accounts.firstOrNull()?.id.orEmpty()) }
        var expanded by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { payingSupplier = null },
            title = { Text("${stringResource(R.string.supplier_pay)}: ${sup.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.expense_note_isolation), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(value = amtText, onValueChange = { amtText = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.account_amount)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = !expanded }) {
                        OutlinedTextField(
                            value = accounts.firstOrNull { it.id == acctId }?.name.orEmpty(),
                            onValueChange = {}, readOnly = true,
                            label = { Text(stringResource(R.string.stock_payment_account)) },
                            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                            modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                        )
                        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                            accounts.forEach { a ->
                                DropdownMenuItem(text = { Text("${a.name} (${MoneyEngine.formatMoney(a.currentBalanceMinor)})") }, onClick = { acctId = a.id; expanded = false })
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val amt = MoneyEngine.parseMoneyMinor(amtText) ?: 0L
                    scope.launch {
                        when (val res = container.inventoryRepo.paySupplier(sup.id, acctId, amt, "")) {
                            is NexoraResult.Success -> payingSupplier = null
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_pay)) }
            },
            dismissButton = { TextButton(onClick = { payingSupplier = null }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InventoryStockTab(
    container: NexoraAppContainer,
    products: List<ProductEntity>,
    suppliers: List<SupplierEntity>,
    accounts: List<FinancialAccountEntity>,
    movements: List<StockMovementEntity>,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val activeProducts = remember(products) { products.filter { !it.isDeleted && !it.isArchived } }
    val productMap = remember(products) { products.associateBy { it.id } }
    val lowStock = remember(activeProducts) { activeProducts.filter { it.stockQtyMilli <= it.lowStockThresholdMilli } }
    var showStockIn by remember { mutableStateOf(false) }
    var showStockOut by remember { mutableStateOf(false) }
    var showAudit by remember { mutableStateOf(false) }
    val dateFmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)
    ) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(onClick = { showStockIn = true }, enabled = activeProducts.isNotEmpty(), modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.action_stock_in), maxLines = 1)
                }
                OutlinedButton(onClick = { showStockOut = true }, enabled = activeProducts.isNotEmpty(), modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.action_stock_out), maxLines = 1)
                }
                OutlinedButton(onClick = { showAudit = true }, enabled = activeProducts.isNotEmpty(), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Outlined.FactCheck, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.action_audit), maxLines = 1)
                }
            }
        }

        if (lowStock.isNotEmpty()) {
            item {
                SectionHeader(stringResource(R.string.stock_low_alerts))
                Spacer(Modifier.height(6.dp))
                GlassCard(padding = PaddingValues(12.dp)) {
                    lowStock.forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = LocalNexoraColors.current.warning, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(p.name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                            Text("${MoneyEngine.formatQty(p.stockQtyMilli)} ${p.baseUnitName}", style = MaterialTheme.typography.labelLarge.tabular(), color = LocalNexoraColors.current.warning)
                        }
                    }
                }
            }
        }

        item { SectionHeader(stringResource(R.string.stock_movement_history)) }

        if (movements.isEmpty()) {
            item { NexoraEmptyState(message = stringResource(R.string.stock_no_movements)) }
        } else {
            items(movements, key = { it.id }) { mv ->
                val p = productMap[mv.productId]
                val isPos = mv.qtyDeltaMilli >= 0L
                GlassCard(padding = PaddingValues(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(p?.name ?: mv.productId, style = MaterialTheme.typography.titleSmall)
                            Text("${mv.movementType} • ${dateFmt.format(Date(mv.createdAtEpochMs))}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (mv.reason.isNotBlank()) Text(mv.reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            "${if (isPos) "+" else ""}${MoneyEngine.formatQty(mv.qtyDeltaMilli)} ${p?.baseUnitName.orEmpty()}",
                            style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold),
                            color = if (isPos) LocalNexoraColors.current.success else LocalNexoraColors.current.danger
                        )
                    }
                }
            }
        }
    }

    if (showStockIn) {
        var prodId by remember { mutableStateOf(activeProducts.first().id) }
        var supId by remember { mutableStateOf(activeProducts.first().supplierId) }
        var acctId by remember { mutableStateOf(accounts.firstOrNull()?.id) }
        var qtyText by remember { mutableStateOf("1") }
        var costText by remember { mutableStateOf(activeProducts.first().purchasePriceMinor.toString()) }
        var paidText by remember { mutableStateOf("0") }
        var reason by remember { mutableStateOf("") }
        var prodExp by remember { mutableStateOf(false) }
        var supExp by remember { mutableStateOf(false) }
        var acctExp by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { showStockIn = false },
            title = { Text(stringResource(R.string.action_stock_in)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExposedDropdownMenuBox(expanded = prodExp, onExpandedChange = { prodExp = !prodExp }) {
                        OutlinedTextField(value = activeProducts.firstOrNull { it.id == prodId }?.name.orEmpty(), onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.tab_catalog)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(prodExp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = prodExp, onDismissRequest = { prodExp = false }) {
                            activeProducts.forEach { p ->
                                DropdownMenuItem(text = { Text(p.name) }, onClick = {
                                    prodId = p.id; supId = p.supplierId; costText = p.purchasePriceMinor.toString(); prodExp = false
                                })
                            }
                        }
                    }
                    ExposedDropdownMenuBox(expanded = supExp, onExpandedChange = { supExp = !supExp }) {
                        OutlinedTextField(value = suppliers.firstOrNull { it.id == supId }?.name ?: "—", onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.product_supplier)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(supExp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = supExp, onDismissRequest = { supExp = false }) {
                            DropdownMenuItem(text = { Text("—") }, onClick = { supId = null; supExp = false })
                            suppliers.forEach { s -> DropdownMenuItem(text = { Text(s.name) }, onClick = { supId = s.id; supExp = false }) }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = qtyText, onValueChange = { qtyText = it }, label = { Text(stringResource(R.string.pos_qty)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.weight(1f))
                        OutlinedTextField(value = costText, onValueChange = { costText = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.stock_unit_cost)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                    }
                    OutlinedTextField(value = paidText, onValueChange = { paidText = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.stock_paid_now)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.fillMaxWidth())
                    ExposedDropdownMenuBox(expanded = acctExp, onExpandedChange = { acctExp = !acctExp }) {
                        OutlinedTextField(value = accounts.firstOrNull { it.id == acctId }?.name ?: "—", onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.stock_payment_account)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(acctExp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = acctExp, onDismissRequest = { acctExp = false }) {
                            accounts.forEach { a -> DropdownMenuItem(text = { Text(a.name) }, onClick = { acctId = a.id; acctExp = false }) }
                        }
                    }
                    OutlinedTextField(value = reason, onValueChange = { reason = it }, label = { Text(stringResource(R.string.stock_reason)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val qty = MoneyEngine.parseQtyMilli(qtyText) ?: 0L
                    val cost = MoneyEngine.parseMoneyMinor(costText) ?: 0L
                    val paid = MoneyEngine.parseMoneyMinor(paidText) ?: 0L
                    scope.launch {
                        when (val res = container.inventoryRepo.recordPurchaseStockIn(prodId, supId, qty, cost, paid, acctId, reason)) {
                            is NexoraResult.Success -> showStockIn = false
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_save)) }
            },
            dismissButton = { TextButton(onClick = { showStockIn = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    if (showStockOut) {
        var prodId by remember { mutableStateOf(activeProducts.first().id) }
        var qtyText by remember { mutableStateOf("1") }
        var reason by remember { mutableStateOf("") }
        var prodExp by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showStockOut = false },
            title = { Text(stringResource(R.string.action_stock_out)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExposedDropdownMenuBox(expanded = prodExp, onExpandedChange = { prodExp = !prodExp }) {
                        OutlinedTextField(value = activeProducts.firstOrNull { it.id == prodId }?.name.orEmpty(), onValueChange = {}, readOnly = true, label = { Text(stringResource(R.string.tab_catalog)) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(prodExp) }, modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth())
                        ExposedDropdownMenu(expanded = prodExp, onDismissRequest = { prodExp = false }) {
                            activeProducts.forEach { p -> DropdownMenuItem(text = { Text("${p.name} (${MoneyEngine.formatQty(p.stockQtyMilli)})") }, onClick = { prodId = p.id; prodExp = false }) }
                        }
                    }
                    OutlinedTextField(value = qtyText, onValueChange = { qtyText = it }, label = { Text(stringResource(R.string.pos_qty)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = reason, onValueChange = { reason = it }, label = { Text(stringResource(R.string.stock_reason)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {
                Button(onClick = {
                    val qty = MoneyEngine.parseQtyMilli(qtyText) ?: 0L
                    scope.launch {
                        when (val res = container.inventoryRepo.recordStockAdjustment(prodId, -qty, StockMovementType.MANUAL_OUT, reason)) {
                            is NexoraResult.Success -> showStockOut = false
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.action_confirm)) }
            },
            dismissButton = { TextButton(onClick = { showStockOut = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }

    if (showAudit) {
        val counts = remember {
            mutableStateMapOf<String, String>().apply {
                activeProducts.forEach { put(it.id, MoneyEngine.formatQty(it.stockQtyMilli)) }
            }
        }
        var title by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAudit = false },
            title = { Text(stringResource(R.string.stock_audit_title)) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text(stringResource(R.string.stock_reason)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    activeProducts.forEach { p ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(p.name, style = MaterialTheme.typography.bodyMedium)
                                Text("Sys: ${MoneyEngine.formatQty(p.stockQtyMilli)} ${p.baseUnitName}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            OutlinedTextField(
                                value = counts[p.id].orEmpty(),
                                onValueChange = { counts[p.id] = it },
                                label = { Text(stringResource(R.string.stock_audit_counted)) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                                singleLine = true,
                                modifier = Modifier.width(108.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val entries = activeProducts.mapNotNull { p ->
                        val parsed = MoneyEngine.parseQtyMilli(counts[p.id].orEmpty()) ?: return@mapNotNull null
                        AuditDraftEntry(p.id, parsed, title)
                    }
                    scope.launch {
                        when (val res = container.inventoryRepo.commitInventoryAudit(title, "", entries)) {
                            is NexoraResult.Success -> showAudit = false
                            is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                        }
                    }
                }) { Text(stringResource(R.string.stock_audit_commit)) }
            },
            dismissButton = { TextButton(onClick = { showAudit = false }) { Text(stringResource(R.string.action_cancel)) } }
        )
    }
}
