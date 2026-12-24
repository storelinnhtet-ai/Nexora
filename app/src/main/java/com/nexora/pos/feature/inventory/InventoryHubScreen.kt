package com.nexora.pos.feature.inventory

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexora.pos.app.di.CoreAppContainer
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.receipt.ReceiptTimeFormatter
import com.nexora.pos.core.database.entity.CategoryEntity
import com.nexora.pos.core.database.entity.ProductEntity
import com.nexora.pos.core.database.entity.ProductUnitEntity
import com.nexora.pos.core.database.entity.SupplierEntity
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.StockMovementType
import com.nexora.pos.core.domain.repository.PurchaseLineRequest
import com.nexora.pos.core.localization.LocalNexoraStrings
import com.nexora.pos.core.localization.NexoraHubStrings
import com.nexora.pos.core.localization.NexoraPhase10Strings
import kotlinx.coroutines.launch

@Composable
fun InventoryHubScreen(
    container: CoreAppContainer,
    settings: NexoraSettings,
    hub: NexoraHubStrings,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val strings = LocalNexoraStrings.current
    val money: (Long) -> String = { strings.formatMoney(it, settings.currencyDisplayStyle) }

    val categories by container.inventoryRepository.allCategories.collectAsStateWithLifecycle(emptyList())
    val suppliers by container.inventoryRepository.allSuppliers.collectAsStateWithLifecycle(emptyList())
    val products by container.inventoryRepository.allProductsIncludingDeleted.collectAsStateWithLifecycle(emptyList())
    val accounts by container.financeAccountRepository.activeAccounts.collectAsStateWithLifecycle(emptyList())
    val movements by container.database.stockMovementDao()
        .observeInRange(0L, Long.MAX_VALUE)
        .collectAsStateWithLifecycle(emptyList())
    val supplierPayments by container.database.paymentDao()
        .observeAllSupplierPayments()
        .collectAsStateWithLifecycle(emptyList())
    val p10 = remember(settings.languageTag) { NexoraPhase10Strings.forLanguage(settings.languageTag) }

    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    var showAddProduct by remember { mutableStateOf(false) }
    var editProductTarget by remember { mutableStateOf<ProductEntity?>(null) }
    var unitsProductTarget by remember { mutableStateOf<ProductEntity?>(null) }
    var showAddCategory by remember { mutableStateOf(false) }
    var editCategoryTarget by remember { mutableStateOf<CategoryEntity?>(null) }
    var showAddSupplier by remember { mutableStateOf(false) }
    var poSupplier by remember { mutableStateOf<SupplierEntity?>(null) }
    var returnSupplier by remember { mutableStateOf<SupplierEntity?>(null) }
    var paySupplierTarget by remember { mutableStateOf<SupplierEntity?>(null) }
    var historySupplierTarget by remember { mutableStateOf<SupplierEntity?>(null) }
    var moveProduct by remember { mutableStateOf<ProductEntity?>(null) }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 840.dp)
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(hub.tabProducts, hub.tabCategories, hub.tabSuppliers, hub.tabMovements, p10.tabAudit).forEachIndexed { idx, label ->
                    FilterChip(
                        selected = tabIndex == idx,
                        onClick = { tabIndex = idx },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("inventory_tab_$idx")
                    )
                }
            }

            when (tabIndex) {
                0 -> {
                    val visible = products.filter { showArchived || (!it.isDeleted && !it.isArchived) }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Button(
                                onClick = {
                                    if (categories.isEmpty()) onFeedback(hub.createCategoryFirst)
                                    else showAddProduct = true
                                },
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("inventory_add_product")
                            ) { Text(hub.addProduct) }
                            FilterChip(
                                selected = showArchived,
                                onClick = { showArchived = !showArchived },
                                label = { Text(hub.showArchived) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (visible.isEmpty()) {
                                item { Text(hub.noProductsYet, modifier = Modifier.padding(vertical = 20.dp)) }
                            } else {
                                items(visible, key = { it.id }) { p ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text("${p.name} (${p.productCode})", fontWeight = FontWeight.SemiBold)
                                                Text("${QtyMilli(p.stockQtyMilli).format()} ${p.baseUnitName}", fontWeight = FontWeight.Bold)
                                            }
                                            Text("${hub.retailPrice}: ${money(p.retailPriceMinor)} • ${hub.purchaseCost}: ${money(p.avgCostMinor)}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Row(
                                                Modifier.horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                if (!p.isDeleted) {
                                                    OutlinedButton(
                                                        onClick = { moveProduct = p },
                                                        modifier = Modifier.heightIn(min = 48.dp)
                                                    ) { Text(hub.recordMovement) }
                                                    OutlinedButton(
                                                        onClick = { editProductTarget = p },
                                                        modifier = Modifier.heightIn(min = 48.dp).testTag("product_edit_${p.productCode}")
                                                    ) { Text(p10.edit) }
                                                    OutlinedButton(
                                                        onClick = { unitsProductTarget = p },
                                                        modifier = Modifier.heightIn(min = 48.dp).testTag("product_units_${p.productCode}")
                                                    ) { Text(p10.manageUnits) }
                                                    OutlinedButton(
                                                        onClick = {
                                                            scope.launch {
                                                                container.inventoryRepository.setProductArchived(p.id, !p.isArchived)
                                                                onFeedback(hub.successSaved)
                                                            }
                                                        },
                                                        modifier = Modifier.heightIn(min = 48.dp)
                                                    ) { Text(if (p.isArchived) hub.unarchive else hub.archive) }
                                                    TextButton(
                                                        onClick = {
                                                            scope.launch {
                                                                val res = container.inventoryRepository.softDeleteProduct(p.id)
                                                                if (res is NexoraResult.Success) onFeedback(hub.successSaved)
                                                                else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                                                            }
                                                        },
                                                        modifier = Modifier.heightIn(min = 48.dp)
                                                    ) { Text(p10.deleteProduct, color = MaterialTheme.colorScheme.error) }
                                                } else {
                                                    Button(
                                                        onClick = {
                                                            scope.launch {
                                                                val res = container.inventoryRepository.restoreProduct(p.id)
                                                                if (res is NexoraResult.Success) onFeedback(hub.successSaved)
                                                                else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                                                            }
                                                        },
                                                        modifier = Modifier.heightIn(min = 48.dp)
                                                    ) { Text(p10.restoreProduct) }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { showAddCategory = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("inventory_add_category")
                        ) { Text(hub.addCategory) }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (categories.isEmpty()) {
                                item { Text(hub.noCategoriesYet, modifier = Modifier.padding(vertical = 20.dp)) }
                            } else {
                                items(categories, key = { it.id }) { cat ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                            Text(cat.name, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                TextButton(
                                                    onClick = { editCategoryTarget = cat },
                                                    modifier = Modifier.heightIn(min = 48.dp).testTag("category_edit_${cat.id}")
                                                ) { Text(p10.edit) }
                                                TextButton(
                                                    onClick = {
                                                        scope.launch {
                                                            container.inventoryRepository.setCategoryArchived(cat.id, !cat.isArchived)
                                                        }
                                                    },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) { Text(if (cat.isArchived) hub.unarchive else hub.archive) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                2 -> {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { showAddSupplier = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("inventory_add_supplier")
                        ) { Text(hub.addSupplier) }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (suppliers.isEmpty()) {
                                item { Text(hub.noSuppliersYet, modifier = Modifier.padding(vertical = 20.dp)) }
                            } else {
                                items(suppliers, key = { it.id }) { sup ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                                Text(sup.name, fontWeight = FontWeight.SemiBold)
                                                Text("${hub.payableBalance}: ${money(sup.payableMinor)}", color = MaterialTheme.colorScheme.primary)
                                            }
                                            Row(
                                                Modifier.horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Button(
                                                    onClick = { poSupplier = sup },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) { Text(hub.receivePo) }
                                                if (sup.payableMinor > 0L) {
                                                    OutlinedButton(
                                                        onClick = { paySupplierTarget = sup },
                                                        modifier = Modifier.heightIn(min = 48.dp).testTag("supplier_pay_${sup.id}")
                                                    ) { Text(p10.paySupplier) }
                                                }
                                                OutlinedButton(
                                                    onClick = { returnSupplier = sup },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) { Text(hub.returnGoods) }
                                                TextButton(
                                                    onClick = { historySupplierTarget = sup },
                                                    modifier = Modifier.heightIn(min = 48.dp).testTag("supplier_history_${sup.id}")
                                                ) { Text(p10.supplierPaymentHistory) }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                4 -> {
                    InventoryAuditSection(
                        container = container,
                        products = products,
                        settings = settings,
                        hub = hub,
                        p10 = p10,
                        onFeedback = onFeedback,
                        modifier = Modifier.weight(1f)
                    )
                }
                else -> {
                    LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (movements.isEmpty()) {
                            item { Text(hub.noMovementsYet, modifier = Modifier.padding(vertical = 20.dp)) }
                        } else {
                            items(movements, key = { it.id }) { m ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                        Column(Modifier.weight(1f)) {
                                            Text(m.movementType, fontWeight = FontWeight.SemiBold)
                                            Text("${ReceiptTimeFormatter.formatYangon(m.createdAtEpochMs, settings.dateDisplayFormat, settings.timeDisplayFormat)} • ${m.reason}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Text(QtyMilli(m.qtyDeltaMilli).format(), fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAddCategory) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddCategory = false },
            title = { Text(hub.addCategory) },
            text = { OutlinedTextField(name, { name = it }, label = { Text(hub.name) }, singleLine = true) },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = container.inventoryRepository.saveCategory(null, name)
                        if (res is NexoraResult.Success) { showAddCategory = false; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ showAddCategory = false }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    if (showAddSupplier) {
        var name by remember { mutableStateOf("") }
        var phone by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddSupplier = false },
            title = { Text(hub.addSupplier) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text(hub.name) }, singleLine = true)
                    OutlinedTextField(phone, { phone = it }, label = { Text(hub.phone) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = container.inventoryRepository.saveSupplier(null, name, phone = phone)
                        if (res is NexoraResult.Success) { showAddSupplier = false; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ showAddSupplier = false }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    if (showAddProduct) {
        var code by remember { mutableStateOf("") }
        var barcode by remember { mutableStateOf("") }
        var name by remember { mutableStateOf("") }
        var unit by remember { mutableStateOf("pcs") }
        var cost by remember { mutableStateOf("0") }
        var retail by remember { mutableStateOf("0") }
        var wholesale by remember { mutableStateOf("0") }
        var opening by remember { mutableStateOf("0") }
        var threshold by remember { mutableStateOf("5") }
        var catId by remember { mutableStateOf(categories.firstOrNull()?.id.orEmpty()) }
        AlertDialog(
            onDismissRequest = { showAddProduct = false },
            title = { Text(hub.addProduct) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(code, { code = it }, label = { Text(hub.productCode) }, singleLine = true)
                    OutlinedTextField(barcode, { barcode = it }, label = { Text(hub.barcodeOptional) }, singleLine = true)
                    OutlinedTextField(name, { name = it }, label = { Text(hub.name) }, singleLine = true)
                    OutlinedTextField(unit, { unit = it }, label = { Text(hub.baseUnit) }, singleLine = true)
                    OutlinedTextField(cost, { cost = it }, label = { Text(hub.purchaseCost) }, singleLine = true)
                    OutlinedTextField(retail, { retail = it }, label = { Text(hub.retailPrice) }, singleLine = true)
                    OutlinedTextField(wholesale, { wholesale = it }, label = { Text(hub.wholesalePrice) }, singleLine = true)
                    OutlinedTextField(opening, { opening = it }, label = { Text(hub.openingStock) }, singleLine = true)
                    OutlinedTextField(threshold, { threshold = it }, label = { Text(hub.lowStockThreshold) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = container.inventoryRepository.saveProduct(
                            existingId = null,
                            productCode = code,
                            barcode = barcode.ifBlank { null },
                            name = name,
                            categoryId = catId,
                            supplierId = null,
                            baseUnitName = unit,
                            lastPurchaseCost = MoneyMinor.parse(cost) ?: MoneyMinor.ZERO,
                            retailPrice = MoneyMinor.parse(retail) ?: MoneyMinor.ZERO,
                            wholesalePrice = MoneyMinor.parse(wholesale) ?: MoneyMinor.ZERO,
                            lowStockThreshold = QtyMilli.parse(threshold) ?: QtyMilli.ofWhole(5),
                            openingStock = QtyMilli.parse(opening) ?: QtyMilli.ZERO
                        )
                        if (res is NexoraResult.Success) { showAddProduct = false; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ showAddProduct = false }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    poSupplier?.let { sup ->
        var selectedProdId by remember { mutableStateOf(products.firstOrNull { !it.isDeleted }?.id) }
        val selectedProduct = products.find { it.id == selectedProdId }
        var prodUnits by remember { mutableStateOf<List<ProductUnitEntity>>(emptyList()) }
        LaunchedEffect(selectedProdId) {
            prodUnits = selectedProdId?.let { container.database.productUnitDao().getForProduct(it) } ?: emptyList()
        }
        var unitName by remember(selectedProdId) { mutableStateOf(selectedProduct?.baseUnitName ?: "pcs") }
        var factorMilli by remember(selectedProdId) { mutableStateOf(QtyMilli.ONE.value) }
        var qtyText by remember { mutableStateOf("1") }
        var costText by remember { mutableStateOf("0") }
        var paidText by remember { mutableStateOf("0") }
        var acctId by remember { mutableStateOf(accounts.firstOrNull()?.id) }
        val parsedQty = QtyMilli.parse(qtyText)
        val previewBaseQty = if (parsedQty != null && parsedQty.value > 0L && factorMilli > 0L) {
            (parsedQty.value * factorMilli) / QtyMilli.ONE.value
        } else 0L

        AlertDialog(
            onDismissRequest = { poSupplier = null },
            title = { Text("${hub.receivePo} — ${sup.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        products.filter { !it.isDeleted }.forEach { p ->
                            FilterChip(selectedProdId == p.id, { selectedProdId = p.id }, { Text(p.name) }, Modifier.heightIn(min = 48.dp))
                        }
                    }
                    selectedProduct?.let { prod ->
                        val options = buildList {
                            add(prod.baseUnitName to QtyMilli.ONE.value)
                            prodUnits.forEach { add(it.unitName to it.conversionFactorMilli) }
                            listOf("Dozen" to 12_000L, "Box" to 24_000L, "Pack" to 10_000L).forEach { (preset, f) ->
                                if (none { it.first.equals(preset, ignoreCase = true) }) add(preset to f)
                            }
                        }
                        Text(p10.unitLabel, style = MaterialTheme.typography.labelSmall)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            options.forEach { (uName, uFactor) ->
                                FilterChip(
                                    selected = unitName == uName && factorMilli == uFactor,
                                    onClick = { unitName = uName; factorMilli = uFactor },
                                    label = { Text("$uName (${QtyMilli(uFactor).format()})") },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(qtyText, { qtyText = it }, label = { Text("${hub.qty} ($unitName)") }, singleLine = true)
                    if (previewBaseQty > 0L && selectedProduct != null) {
                        Text(
                            "${p10.baseEquivalent}: ${QtyMilli(previewBaseQty).format()} ${selectedProduct.baseUnitName}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    OutlinedTextField(costText, { costText = it }, label = { Text(hub.purchaseCost) }, singleLine = true)
                    OutlinedTextField(paidText, { paidText = it }, label = { Text(hub.paidNow) }, singleLine = true)
                    if ((MoneyMinor.parse(paidText)?.value ?: 0L) > 0L && accounts.isNotEmpty()) {
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            accounts.forEach { a ->
                                FilterChip(acctId == a.id, { acctId = a.id }, { Text(a.name) }, Modifier.heightIn(min = 48.dp))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val p = products.find { it.id == selectedProdId } ?: return@launch
                        val q = QtyMilli.parse(qtyText) ?: return@launch
                        val c = MoneyMinor.parse(costText) ?: return@launch
                        val paid = MoneyMinor.parse(paidText) ?: MoneyMinor.ZERO
                        val res = container.inventoryRepository.receivePurchaseOrder(
                            clientRequestId = container.idGenerator.nextId(),
                            supplierId = sup.id,
                            lines = listOf(PurchaseLineRequest(p.id, unitName, factorMilli, q, c)),
                            paidNow = paid,
                            paymentAccountId = if (paid.value > 0L) acctId else null,
                            costingPolicy = settings.costingPolicy
                        )
                        if (res is NexoraResult.Success) { poSupplier = null; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, modifier = Modifier.heightIn(min = 48.dp).testTag("po_receive_save")) { Text(hub.save) }
            },
            dismissButton = { TextButton({ poSupplier = null }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    returnSupplier?.let { sup ->
        var selectedProdId by remember { mutableStateOf(products.firstOrNull { !it.isDeleted }?.id) }
        var qtyText by remember { mutableStateOf("1") }
        var costText by remember { mutableStateOf("0") }
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { returnSupplier = null },
            title = { Text("${hub.returnGoods} — ${sup.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        products.filter { !it.isDeleted }.forEach { p ->
                            FilterChip(selectedProdId == p.id, { selectedProdId = p.id }, { Text(p.name) }, Modifier.heightIn(min = 48.dp))
                        }
                    }
                    OutlinedTextField(qtyText, { qtyText = it }, label = { Text(hub.qty) }, singleLine = true)
                    OutlinedTextField(costText, { costText = it }, label = { Text(hub.purchaseCost) }, singleLine = true)
                    OutlinedTextField(reason, { reason = it }, label = { Text(hub.note) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val pid = selectedProdId ?: return@launch
                        val q = QtyMilli.parse(qtyText) ?: return@launch
                        val c = MoneyMinor.parse(costText) ?: return@launch
                        val res = container.inventoryRepository.returnGoodsToSupplier(
                            clientRequestId = container.idGenerator.nextId(),
                            supplierId = sup.id,
                            productId = pid,
                            baseQty = q,
                            unitCost = c,
                            refundAccountId = accounts.firstOrNull()?.id,
                            reason = reason
                        )
                        if (res is NexoraResult.Success) { returnSupplier = null; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ returnSupplier = null }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    moveProduct?.let { prod ->
        var type by remember { mutableStateOf(StockMovementType.MANUAL_IN) }
        var qtyText by remember { mutableStateOf("1") }
        var reason by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { moveProduct = null },
            title = { Text("${hub.recordMovement} — ${prod.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(type == StockMovementType.MANUAL_IN, { type = StockMovementType.MANUAL_IN }, { Text(hub.stockIn) }, Modifier.heightIn(min = 48.dp))
                        FilterChip(type == StockMovementType.MANUAL_OUT, { type = StockMovementType.MANUAL_OUT }, { Text(hub.stockOut) }, Modifier.heightIn(min = 48.dp))
                    }
                    OutlinedTextField(qtyText, { qtyText = it }, label = { Text(hub.qty) }, singleLine = true)
                    OutlinedTextField(reason, { reason = it }, label = { Text(hub.note) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val mag = QtyMilli.parse(qtyText) ?: return@launch
                        val delta = if (type == StockMovementType.MANUAL_OUT) QtyMilli(-kotlin.math.abs(mag.value)) else QtyMilli(kotlin.math.abs(mag.value))
                        val res = container.inventoryRepository.recordStockMovement(
                            clientRequestId = container.idGenerator.nextId(),
                            productId = prod.id,
                            movementType = type,
                            qtyDelta = delta,
                            reason = reason,
                            allowNegativeStock = settings.allowNegativeStock
                        )
                        if (res is NexoraResult.Success) { moveProduct = null; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ moveProduct = null }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    editCategoryTarget?.let { cat ->
        var name by remember(cat.id) { mutableStateOf(cat.name) }
        var desc by remember(cat.id) { mutableStateOf(cat.description) }
        AlertDialog(
            onDismissRequest = { editCategoryTarget = null },
            title = { Text(p10.editCategory) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text(hub.name) }, singleLine = true)
                    OutlinedTextField(desc, { desc = it }, label = { Text(hub.note) }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = container.inventoryRepository.saveCategory(cat.id, name, description = desc, imagePath = cat.imagePath, sortOrder = cat.sortOrder)
                        if (res is NexoraResult.Success) { editCategoryTarget = null; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.save) }
            },
            dismissButton = { TextButton({ editCategoryTarget = null }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    editProductTarget?.let { prod ->
        var code by remember(prod.id) { mutableStateOf(prod.productCode) }
        var barcode by remember(prod.id) { mutableStateOf(prod.barcode.orEmpty()) }
        var name by remember(prod.id) { mutableStateOf(prod.name) }
        var unit by remember(prod.id) { mutableStateOf(prod.baseUnitName) }
        var cost by remember(prod.id) { mutableStateOf(prod.lastPurchaseCostMinor.toString()) }
        var retail by remember(prod.id) { mutableStateOf(prod.retailPriceMinor.toString()) }
        var wholesale by remember(prod.id) { mutableStateOf(prod.wholesalePriceMinor.toString()) }
        var threshold by remember(prod.id) { mutableStateOf(QtyMilli(prod.lowStockThresholdMilli).format()) }
        var catId by remember(prod.id) { mutableStateOf(prod.categoryId) }
        AlertDialog(
            onDismissRequest = { editProductTarget = null },
            title = { Text(p10.editProduct) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(code, { code = it }, label = { Text(hub.productCode) }, singleLine = true)
                    OutlinedTextField(barcode, { barcode = it }, label = { Text(hub.barcodeOptional) }, singleLine = true)
                    OutlinedTextField(name, { name = it }, label = { Text(hub.name) }, singleLine = true)
                    OutlinedTextField(unit, { unit = it }, label = { Text(hub.baseUnit) }, singleLine = true)
                    OutlinedTextField(cost, { cost = it }, label = { Text(hub.purchaseCost) }, singleLine = true)
                    OutlinedTextField(retail, { retail = it }, label = { Text(hub.retailPrice) }, singleLine = true)
                    OutlinedTextField(wholesale, { wholesale = it }, label = { Text(hub.wholesalePrice) }, singleLine = true)
                    OutlinedTextField(threshold, { threshold = it }, label = { Text(hub.lowStockThreshold) }, singleLine = true)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        categories.forEach { c ->
                            FilterChip(catId == c.id, { catId = c.id }, { Text(c.name) }, Modifier.heightIn(min = 48.dp))
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        val res = container.inventoryRepository.saveProduct(
                            existingId = prod.id,
                            productCode = code,
                            barcode = barcode.ifBlank { null },
                            name = name,
                            categoryId = catId,
                            supplierId = prod.supplierId,
                            baseUnitName = unit,
                            lastPurchaseCost = MoneyMinor.parse(cost) ?: MoneyMinor(prod.lastPurchaseCostMinor),
                            retailPrice = MoneyMinor.parse(retail) ?: MoneyMinor(prod.retailPriceMinor),
                            wholesalePrice = MoneyMinor.parse(wholesale) ?: MoneyMinor(prod.wholesalePriceMinor),
                            lowStockThreshold = QtyMilli.parse(threshold) ?: QtyMilli(prod.lowStockThresholdMilli),
                            imagePath = prod.imagePath,
                            note = prod.note
                        )
                        if (res is NexoraResult.Success) { editProductTarget = null; onFeedback(hub.successSaved) }
                        else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                    }
                }, modifier = Modifier.heightIn(min = 48.dp).testTag("product_edit_save")) { Text(hub.save) }
            },
            dismissButton = { TextButton({ editProductTarget = null }, Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    unitsProductTarget?.let { prod ->
        ProductUnitsDialog(
            container = container,
            product = prod,
            settings = settings,
            hub = hub,
            p10 = p10,
            onFeedback = onFeedback,
            onDismiss = { unitsProductTarget = null }
        )
    }

    paySupplierTarget?.let { sup ->
        var amtText by remember(sup.id) { mutableStateOf(sup.payableMinor.toString()) }
        var acctId by remember(sup.id) { mutableStateOf(accounts.firstOrNull()?.id) }
        var note by remember(sup.id) { mutableStateOf("") }
        val reqId = remember(sup.id) { container.idGenerator.nextId() }
        var submitting by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!submitting) paySupplierTarget = null },
            title = { Text("${p10.paySupplier} — ${sup.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("${hub.payableBalance}: ${money(sup.payableMinor)}", fontWeight = FontWeight.SemiBold)
                    OutlinedTextField(amtText, { amtText = it }, label = { Text(hub.amountMmk) }, singleLine = true)
                    OutlinedTextField(note, { note = it }, label = { Text(hub.note) }, singleLine = true)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        accounts.forEach { a ->
                            FilterChip(acctId == a.id, { acctId = a.id }, { Text(a.name) }, Modifier.heightIn(min = 48.dp))
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (submitting) return@Button
                        val amt = MoneyMinor.parse(amtText)
                        val aid = acctId
                        if (amt == null || amt.value <= 0L || aid == null) {
                            onFeedback(p10.invalidInput)
                            return@Button
                        }
                        submitting = true
                        scope.launch {
                            val res = container.inventoryRepository.paySupplier(reqId, sup.id, aid, amt, note)
                            if (res is NexoraResult.Success) { paySupplierTarget = null; onFeedback(hub.paymentRecorded) }
                            else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                            submitting = false
                        }
                    },
                    enabled = !submitting,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("supplier_pay_confirm")
                ) { Text(hub.save) }
            },
            dismissButton = { TextButton({ paySupplierTarget = null }, enabled = !submitting, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    historySupplierTarget?.let { sup ->
        val filtered = remember(supplierPayments, sup.id) { supplierPayments.filter { it.supplierId == sup.id } }
        AlertDialog(
            onDismissRequest = { historySupplierTarget = null },
            title = { Text("${p10.paymentHistoryTitle} — ${sup.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (filtered.isEmpty()) {
                        Text(p10.noPaymentsYet, style = MaterialTheme.typography.bodySmall)
                    } else {
                        filtered.take(20).forEach { pay ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Column(Modifier.weight(1f)) {
                                    Text(pay.note.ifBlank { p10.paySupplier }, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        ReceiptTimeFormatter.formatYangon(pay.paidAtEpochMs, settings.dateDisplayFormat, settings.timeDisplayFormat),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(money(pay.amountMinor), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { historySupplierTarget = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.close) }
            }
        )
    }
}
