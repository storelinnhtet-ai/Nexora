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
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.nexora.NexoraAppContainer
import com.example.nexora.data.db.CategoryEntity
import com.example.nexora.data.db.ProductEntity
import com.example.nexora.data.db.ProductUnitEntity
import com.example.nexora.data.db.SupplierEntity
import com.example.nexora.domain.MoneyEngine
import com.example.nexora.domain.NexoraResult
import com.example.nexora.ui.components.GlassCard
import com.example.nexora.ui.components.NexoraBadge
import com.example.nexora.ui.components.NexoraEmptyState
import com.example.ui.theme.LocalNexoraColors
import com.example.ui.theme.tabular
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
fun InventoryProductsTab(
    container: NexoraAppContainer,
    products: List<ProductEntity>,
    categories: List<CategoryEntity>,
    suppliers: List<SupplierEntity>,
    units: List<ProductUnitEntity>,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    var search by remember { mutableStateOf("") }
    var showArchived by remember { mutableStateOf(false) }
    var editingProduct by remember { mutableStateOf<ProductEntity?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    val categoryMap = remember(categories) { categories.associateBy { it.id } }
    val supplierMap = remember(suppliers) { suppliers.associateBy { it.id } }
    val noCategoryHint = stringResource(R.string.product_no_category_hint)
    val errDup = stringResource(R.string.error_duplicate)
    val errReq = stringResource(R.string.error_required_fields)

    val filtered = remember(products, search, showArchived) {
        val q = search.trim().lowercase()
        products.filter { p ->
            val vis = if (showArchived) true else (!p.isArchived && !p.isDeleted)
            val match = q.isEmpty() || p.name.lowercase().contains(q) ||
                p.productCode.lowercase().contains(q) || (p.barcode?.lowercase()?.contains(q) == true)
            vis && match
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    if (categories.none { !it.isArchived }) {
                        onMessage(noCategoryHint)
                    } else {
                        editingProduct = null
                        showEditor = true
                    }
                },
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.testTag("add_product_fab")
            ) {
                Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.product_add))
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text(stringResource(R.string.pos_search_hint), maxLines = 1) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = showArchived,
                    onClick = { showArchived = !showArchived },
                    label = { Text(stringResource(R.string.product_show_archived), maxLines = 1) }
                )
            }
            Spacer(modifier = Modifier.height(10.dp))

            if (filtered.isEmpty()) {
                NexoraEmptyState(
                    icon = Icons.Outlined.Inventory2,
                    message = stringResource(R.string.product_empty)
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 88.dp)
                ) {
                    items(filtered, key = { it.id }) { product ->
                        val cat = categoryMap[product.categoryId]
                        val sup = product.supplierId?.let { supplierMap[it] }
                        val extra = LocalNexoraColors.current
                        val isLow = product.stockQtyMilli <= product.lowStockThresholdMilli && !product.isDeleted
                        val imgFile = remember(product.imagePath) {
                            container.imageStorage.resolveFile(product.imagePath)
                        }

                        GlassCard(padding = PaddingValues(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (imgFile != null) {
                                        AsyncImage(
                                            model = imgFile,
                                            contentDescription = product.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(
                                            Icons.Outlined.Inventory2,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = product.name,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = listOfNotNull(
                                            product.productCode,
                                            cat?.name,
                                            sup?.name
                                        ).joinToString(" • "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "${stringResource(R.string.pos_retail)}: ${MoneyEngine.formatMoney(product.retailPriceMinor)}",
                                            style = MaterialTheme.typography.labelSmall.tabular(),
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            text = "${stringResource(R.string.product_current_stock)}: ${MoneyEngine.formatQty(product.stockQtyMilli)} ${product.baseUnitName}",
                                            style = MaterialTheme.typography.labelSmall.tabular(),
                                            color = if (isLow) extra.warning else MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (product.isDeleted || product.isArchived || isLow) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            if (product.isDeleted) {
                                                NexoraBadge(stringResource(R.string.product_deleted_badge), extra.danger)
                                            } else if (product.isArchived) {
                                                NexoraBadge(stringResource(R.string.product_archived_badge), MaterialTheme.colorScheme.onSurfaceVariant)
                                            } else if (isLow) {
                                                NexoraBadge(stringResource(R.string.pos_low_stock_badge), extra.warning)
                                            }
                                        }
                                    }
                                }
                                Row {
                                    if (product.isDeleted || product.isArchived) {
                                        IconButton(onClick = {
                                            scope.launch { container.inventoryRepo.restoreProduct(product.id) }
                                        }) {
                                            Icon(Icons.Filled.Restore, contentDescription = stringResource(R.string.action_restore))
                                        }
                                    } else {
                                        IconButton(onClick = {
                                            editingProduct = product
                                            showEditor = true
                                        }) {
                                            Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.action_edit))
                                        }
                                        IconButton(onClick = {
                                            scope.launch { container.inventoryRepo.archiveProduct(product.id, true) }
                                        }) {
                                            Icon(Icons.Filled.Archive, contentDescription = stringResource(R.string.action_archive))
                                        }
                                        IconButton(onClick = {
                                            scope.launch { container.inventoryRepo.deleteProduct(product.id) }
                                        }) {
                                            Icon(
                                                Icons.Filled.Delete,
                                                contentDescription = stringResource(R.string.action_delete),
                                                tint = extra.danger
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showEditor) {
        val existingUnits = remember(editingProduct, units) {
            editingProduct?.let { p -> units.filter { it.productId == p.id } }.orEmpty()
        }
        ProductEditorDialog(
            container = container,
            existing = editingProduct,
            categories = categories.filter { !it.isArchived || it.id == editingProduct?.categoryId },
            suppliers = suppliers.filter { !it.isArchived || it.id == editingProduct?.supplierId },
            existingUnits = existingUnits,
            onDismiss = { showEditor = false },
            onSave = { code, barcode, name, catId, supId, unit, buy, retail, wholesale, openStock, lowThr, imgPath, note, extraUnits ->
                scope.launch {
                    val res = container.inventoryRepo.saveProduct(
                        id = editingProduct?.id,
                        productCode = code,
                        barcode = barcode,
                        name = name,
                        categoryId = catId,
                        supplierId = supId,
                        baseUnitName = unit,
                        purchasePriceMinor = buy,
                        retailPriceMinor = retail,
                        wholesalePriceMinor = wholesale,
                        openingStockMilli = openStock,
                        lowStockThresholdMilli = lowThr,
                        imagePath = imgPath,
                        note = note,
                        extraUnits = extraUnits
                    )
                    when (res) {
                        is NexoraResult.Success -> showEditor = false
                        is NexoraResult.Failure -> {
                            onMessage(
                                when (res.error) {
                                    is com.example.nexora.domain.NexoraError.DuplicateBarcode,
                                    is com.example.nexora.domain.NexoraError.DuplicateCode -> errDup
                                    else -> errReq
                                }
                            )
                        }
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProductEditorDialog(
    container: NexoraAppContainer,
    existing: ProductEntity?,
    categories: List<CategoryEntity>,
    suppliers: List<SupplierEntity>,
    existingUnits: List<ProductUnitEntity>,
    onDismiss: () -> Unit,
    onSave: (
        code: String,
        barcode: String?,
        name: String,
        catId: String,
        supId: String?,
        unit: String,
        buy: Long,
        retail: Long,
        wholesale: Long,
        openStock: Long,
        lowThr: Long,
        imgPath: String?,
        note: String,
        extraUnits: List<ProductUnitEntity>
    ) -> Unit
) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf(existing?.name.orEmpty()) }
    var code by remember { mutableStateOf(existing?.productCode.orEmpty()) }
    var barcode by remember { mutableStateOf(existing?.barcode.orEmpty()) }
    var selectedCatId by remember { mutableStateOf(existing?.categoryId ?: categories.firstOrNull()?.id.orEmpty()) }
    var selectedSupId by remember { mutableStateOf(existing?.supplierId) }
    var catExpanded by remember { mutableStateOf(false) }
    var supExpanded by remember { mutableStateOf(false) }
    var baseUnit by remember { mutableStateOf(existing?.baseUnitName ?: "pcs") }
    var buyText by remember { mutableStateOf(existing?.purchasePriceMinor?.toString().orEmpty()) }
    var retailText by remember { mutableStateOf(existing?.retailPriceMinor?.toString().orEmpty()) }
    var wholesaleText by remember { mutableStateOf(existing?.wholesalePriceMinor?.toString().orEmpty()) }
    var openStockText by remember { mutableStateOf(existing?.let { MoneyEngine.formatQty(it.stockQtyMilli) } ?: "0") }
    var lowText by remember { mutableStateOf(existing?.let { MoneyEngine.formatQty(it.lowStockThresholdMilli) } ?: "5") }
    var note by remember { mutableStateOf(existing?.note.orEmpty()) }
    var imagePath by remember { mutableStateOf(existing?.imagePath) }

    // Extra unit conversion inputs
    val unitList = remember { mutableStateListOf<ProductUnitEntity>().apply { addAll(existingUnits) } }
    var newUnitName by remember { mutableStateOf("") }
    var newUnitFactor by remember { mutableStateOf("") }
    var newUnitRetail by remember { mutableStateOf("") }
    var newUnitWholesale by remember { mutableStateOf("") }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val saved = container.imageStorage.importImage(uri, isCategory = false)
                if (saved != null) imagePath = saved
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (existing == null) R.string.product_add else R.string.product_edit))
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val file = remember(imagePath) { container.imageStorage.resolveFile(imagePath) }
                    Box(
                        modifier = Modifier
                            .size(58.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        if (file != null) {
                            AsyncImage(model = file, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(Icons.Outlined.PhotoCamera, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    OutlinedButton(onClick = {
                        photoPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }) {
                        Text(stringResource(R.string.action_pick_photo))
                    }
                }

                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.product_name)) }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("product_name_input"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = code, onValueChange = { code = it }, label = { Text(stringResource(R.string.product_code)) }, singleLine = true, modifier = Modifier.weight(1f).testTag("product_code_input"))
                    OutlinedTextField(value = barcode, onValueChange = { barcode = it }, label = { Text(stringResource(R.string.product_barcode)) }, singleLine = true, modifier = Modifier.weight(1f))
                }

                // Category dropdown
                ExposedDropdownMenuBox(expanded = catExpanded, onExpandedChange = { catExpanded = !catExpanded }) {
                    val selectedCatName = categories.firstOrNull { it.id == selectedCatId }?.name.orEmpty()
                    OutlinedTextField(
                        value = selectedCatName,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.product_category)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = catExpanded) },
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                    )
                    ExposedDropdownMenu(expanded = catExpanded, onDismissRequest = { catExpanded = false }) {
                        categories.forEach { cat ->
                            DropdownMenuItem(text = { Text(cat.name) }, onClick = {
                                selectedCatId = cat.id
                                catExpanded = false
                            })
                        }
                    }
                }

                // Supplier dropdown
                ExposedDropdownMenuBox(expanded = supExpanded, onExpandedChange = { supExpanded = !supExpanded }) {
                    val supName = suppliers.firstOrNull { it.id == selectedSupId }?.name ?: "—"
                    OutlinedTextField(
                        value = supName,
                        onValueChange = {},
                        readOnly = true,
                        label = { Text(stringResource(R.string.product_supplier)) },
                        trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = supExpanded) },
                        modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
                    )
                    ExposedDropdownMenu(expanded = supExpanded, onDismissRequest = { supExpanded = false }) {
                        DropdownMenuItem(text = { Text("—") }, onClick = {
                            selectedSupId = null
                            supExpanded = false
                        })
                        suppliers.forEach { sup ->
                            DropdownMenuItem(text = { Text(sup.name) }, onClick = {
                                selectedSupId = sup.id
                                supExpanded = false
                            })
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = baseUnit, onValueChange = { baseUnit = it }, label = { Text(stringResource(R.string.product_base_unit)) }, singleLine = true, modifier = Modifier.weight(1f))
                    if (existing == null) {
                        OutlinedTextField(
                            value = openStockText,
                            onValueChange = { openStockText = it },
                            label = { Text(stringResource(R.string.product_opening_stock)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    OutlinedTextField(
                        value = lowText,
                        onValueChange = { lowText = it },
                        label = { Text(stringResource(R.string.product_low_threshold)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                OutlinedTextField(
                    value = buyText,
                    onValueChange = { buyText = it.filter { c -> c.isDigit() } },
                    label = { Text(stringResource(R.string.product_buy_price)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = retailText,
                        onValueChange = { retailText = it.filter { c -> c.isDigit() } },
                        label = { Text(stringResource(R.string.product_retail_price)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("product_retail_input")
                    )
                    OutlinedTextField(
                        value = wholesaleText,
                        onValueChange = { wholesaleText = it.filter { c -> c.isDigit() } },
                        label = { Text(stringResource(R.string.product_wholesale_price)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                // Extra packaging units (e.g., dozen = 12 pcs)
                Text(stringResource(R.string.stock_extra_units), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                unitList.forEach { u ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "${u.unitName} (×${MoneyEngine.formatQty(u.conversionFactorMilli)}) • ${MoneyEngine.formatMoney(u.retailPriceMinor)}",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(onClick = {
                            unitList.remove(u)
                            if (existing != null) scope.launch { container.inventoryRepo.deleteUnit(u.id) }
                        }) {
                            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.action_delete), modifier = Modifier.size(18.dp))
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = newUnitName, onValueChange = { newUnitName = it }, label = { Text(stringResource(R.string.pos_unit)) }, singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = newUnitFactor, onValueChange = { newUnitFactor = it }, label = { Text("×") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), singleLine = true, modifier = Modifier.weight(0.7f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = newUnitRetail, onValueChange = { newUnitRetail = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.pos_retail)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedTextField(value = newUnitWholesale, onValueChange = { newUnitWholesale = it.filter { c -> c.isDigit() } }, label = { Text(stringResource(R.string.pos_wholesale)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = {
                        val f = MoneyEngine.parseQtyMilli(newUnitFactor) ?: 0L
                        val rp = MoneyEngine.parseMoneyMinor(newUnitRetail) ?: 0L
                        val wp = MoneyEngine.parseMoneyMinor(newUnitWholesale) ?: rp
                        if (newUnitName.isNotBlank() && f > 0L) {
                            unitList.add(
                                ProductUnitEntity(
                                    id = UUID.randomUUID().toString(),
                                    productId = existing?.id.orEmpty(),
                                    unitName = newUnitName.trim(),
                                    conversionFactorMilli = f,
                                    retailPriceMinor = rp,
                                    wholesalePriceMinor = wp
                                )
                            )
                            newUnitName = ""; newUnitFactor = ""; newUnitRetail = ""; newUnitWholesale = ""
                        }
                    }) { Text("+") }
                }

                OutlinedTextField(value = note, onValueChange = { note = it }, label = { Text(stringResource(R.string.pos_note)) }, modifier = Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val buy = MoneyEngine.parseMoneyMinor(buyText) ?: 0L
                    val retail = MoneyEngine.parseMoneyMinor(retailText) ?: 0L
                    val wholesale = MoneyEngine.parseMoneyMinor(wholesaleText) ?: retail
                    val open = MoneyEngine.parseQtyMilli(openStockText) ?: 0L
                    val low = MoneyEngine.parseQtyMilli(lowText) ?: 5_000L
                    onSave(code, barcode.takeIf { it.isNotBlank() }, name, selectedCatId, selectedSupId, baseUnit, buy, retail, wholesale, open, low, imagePath, note, unitList.toList())
                },
                modifier = Modifier.testTag("save_product_button")
            ) {
                Text(stringResource(R.string.action_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}
