package com.example.nexora.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.ShoppingCart
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.example.nexora.data.db.CustomerEntity
import com.example.nexora.data.db.FinancialAccountEntity
import com.example.nexora.data.db.PriceTier
import com.example.nexora.data.db.ProductEntity
import com.example.nexora.data.db.ProductUnitEntity
import com.example.nexora.data.prefs.AppPreferences
import com.example.nexora.data.repo.CheckoutLineRequest
import com.example.nexora.data.repo.PaymentLegRequest
import com.example.nexora.data.repo.SaleDetailBundle
import com.example.nexora.domain.MoneyEngine
import com.example.nexora.domain.NexoraError
import com.example.nexora.domain.NexoraResult
import com.example.nexora.platform.SoundFeedback
import com.example.nexora.ui.components.GlassCard
import com.example.nexora.ui.components.NexoraBadge
import com.example.nexora.ui.components.NexoraEmptyState
import com.example.nexora.ui.state.CartLine
import com.example.ui.theme.LocalNexoraColors
import com.example.ui.theme.tabular
import kotlinx.coroutines.launch
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SalesPosTab(
    container: NexoraAppContainer,
    prefs: AppPreferences,
    products: List<ProductEntity>,
    categories: List<CategoryEntity>,
    units: List<ProductUnitEntity>,
    customers: List<CustomerEntity>,
    accounts: List<FinancialAccountEntity>,
    onSaleCompleted: (SaleDetailBundle) -> Unit,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val activeProducts = remember(products) { products.filter { !it.isDeleted && !it.isArchived } }
    val activeCats = remember(categories) { categories.filter { !it.isArchived } }
    val unitsByProduct = remember(units) { units.groupBy { it.productId } }

    var search by remember { mutableStateOf("") }
    var selectedCategoryId by remember { mutableStateOf<String?>(null) }
    var priceTier by remember(prefs.defaultPriceTier) { mutableStateOf(prefs.defaultPriceTier) }
    var selectedCustomer by remember { mutableStateOf<CustomerEntity?>(null) }
    var orderDiscountText by remember { mutableStateOf("") }
    var saleNote by remember { mutableStateOf("") }
    val cart = remember { mutableStateListOf<CartLine>() }

    var showCartSheet by remember { mutableStateOf(false) }
    var showCheckoutDialog by remember { mutableStateOf(false) }
    var isSubmitting by remember { mutableStateOf(false) }
    var pendingRequestId by remember { mutableStateOf(UUID.randomUUID().toString()) }

    val errInsufficient = stringResource(R.string.error_insufficient_stock)
    val errCreditCust = stringResource(R.string.error_credit_customer)
    val errPayment = stringResource(R.string.error_payment_mismatch)
    val msgDone = stringResource(R.string.pos_sale_completed)

    val filteredProducts = remember(activeProducts, search, selectedCategoryId) {
        val q = search.trim().lowercase()
        activeProducts.filter { p ->
            val catOk = selectedCategoryId == null || p.categoryId == selectedCategoryId
            val qOk = q.isEmpty() || p.name.lowercase().contains(q) ||
                p.productCode.lowercase().contains(q) || (p.barcode?.lowercase()?.contains(q) == true)
            catOk && qOk
        }
    }

    val orderDiscountMinor = remember(orderDiscountText) {
        MoneyEngine.parseMoneyMinor(orderDiscountText)?.coerceAtLeast(0L) ?: 0L
    }
    val invoiceCalc = remember(cart.toList(), orderDiscountMinor, prefs.taxEnabled, prefs.taxRateBps, prefs.taxInclusive) {
        val nets = cart.map { it.lineNetMinor }
        val subtotal = nets.fold(0L) { acc, n -> MoneyEngine.addExact(acc, n) }
        val safeDisc = orderDiscountMinor.coerceIn(0L, subtotal)
        MoneyEngine.computeInvoiceSummary(
            lineNetsMinor = nets,
            orderDiscountMinor = safeDisc,
            taxRateBps = prefs.taxRateBps,
            taxEnabled = prefs.taxEnabled,
            taxInclusive = prefs.taxInclusive
        )
    }

    fun addToCart(product: ProductEntity, unit: ProductUnitEntity? = null) {
        val key = "${product.id}_${unit?.id ?: "base"}"
        val idx = cart.indexOfFirst { it.key == key }
        if (idx >= 0) {
            val old = cart[idx]
            cart[idx] = old.copy(qtyMilli = MoneyEngine.addExact(old.qtyMilli, MoneyEngine.QTY_SCALE))
        } else {
            cart.add(CartLine.fromProduct(product, priceTier, unit))
        }
    }

    fun switchTier(newTier: String) {
        priceTier = newTier
        for (i in cart.indices) {
            val item = cart[i]
            val unitObj = unitsByProduct[item.product.id]?.firstOrNull { it.unitName == item.unitName }
            val newPrice = if (unitObj != null) {
                if (newTier == PriceTier.WHOLESALE) unitObj.wholesalePriceMinor else unitObj.retailPriceMinor
            } else {
                if (newTier == PriceTier.WHOLESALE) item.product.wholesalePriceMinor else item.product.retailPriceMinor
            }
            cart[i] = item.copy(priceTier = newTier, unitPriceMinor = newPrice)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 760.dp

        Row(modifier = Modifier.fillMaxSize()) {
            // Left Catalog Pane
            Column(
                modifier = Modifier
                    .weight(if (isWide) 1.35f else 1f)
                    .fillMaxHeight()
                    .padding(horizontal = 16.dp)
            ) {
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    OutlinedTextField(
                        value = search,
                        onValueChange = { input ->
                            search = input
                            // Quick barcode exact match auto-add on Enter/wedge scan
                            val exact = activeProducts.firstOrNull {
                                it.barcode != null && it.barcode.equals(input.trim(), ignoreCase = true)
                            }
                            if (exact != null && input.endsWith("\n")) {
                                addToCart(exact)
                                search = ""
                            }
                        },
                        placeholder = { Text(stringResource(R.string.pos_search_hint), maxLines = 1) },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(1f).testTag("pos_search_input")
                    )
                    FilterChip(
                        selected = priceTier == PriceTier.RETAIL,
                        onClick = { switchTier(PriceTier.RETAIL) },
                        label = { Text(stringResource(R.string.pos_retail), maxLines = 1) },
                        modifier = Modifier.testTag("pos_tier_retail")
                    )
                    FilterChip(
                        selected = priceTier == PriceTier.WHOLESALE,
                        onClick = { switchTier(PriceTier.WHOLESALE) },
                        label = { Text(stringResource(R.string.pos_wholesale), maxLines = 1) },
                        modifier = Modifier.testTag("pos_tier_wholesale")
                    )
                }

                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        FilterChip(
                            selected = selectedCategoryId == null,
                            onClick = { selectedCategoryId = null },
                            label = { Text(stringResource(R.string.pos_all_categories)) }
                        )
                    }
                    items(activeCats, key = { it.id }) { cat ->
                        FilterChip(
                            selected = selectedCategoryId == cat.id,
                            onClick = { selectedCategoryId = if (selectedCategoryId == cat.id) null else cat.id },
                            label = { Text(cat.name) }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))

                if (filteredProducts.isEmpty()) {
                    NexoraEmptyState(
                        icon = Icons.Outlined.Inventory2,
                        message = stringResource(R.string.pos_no_products)
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 152.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = if (isWide) 24.dp else 96.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        items(filteredProducts, key = { it.id }) { prod ->
                            val price = if (priceTier == PriceTier.WHOLESALE) prod.wholesalePriceMinor else prod.retailPriceMinor
                            val extra = LocalNexoraColors.current
                            val isOut = prod.stockQtyMilli <= 0L
                            val isLow = !isOut && prod.stockQtyMilli <= prod.lowStockThresholdMilli
                            val imgFile = remember(prod.imagePath) { container.imageStorage.resolveFile(prod.imagePath) }
                            val prodUnits = unitsByProduct[prod.id].orEmpty()

                            GlassCard(
                                padding = PaddingValues(10.dp),
                                onClick = { addToCart(prod) },
                                modifier = Modifier.testTag("pos_product_${prod.productCode}")
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(88.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (imgFile != null) {
                                        AsyncImage(
                                            model = imgFile,
                                            contentDescription = prod.name,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Icon(
                                            Icons.Outlined.Inventory2,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(30.dp)
                                        )
                                    }
                                    if (isOut || isLow) {
                                        NexoraBadge(
                                            text = stringResource(if (isOut) R.string.pos_out_of_stock else R.string.pos_low_stock_badge),
                                            color = if (isOut) extra.danger else extra.warning,
                                            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = prod.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${MoneyEngine.formatQty(prod.stockQtyMilli)} ${prod.baseUnitName}",
                                    style = MaterialTheme.typography.labelSmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = MoneyEngine.formatMoney(price),
                                    style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (prodUnits.isNotEmpty()) {
                                    Spacer(Modifier.height(4.dp))
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        items(prodUnits, key = { it.id }) { u ->
                                            OutlinedButton(
                                                onClick = { addToCart(prod, u) },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                                modifier = Modifier.height(30.dp)
                                            ) {
                                                Text("+ ${u.unitName}", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Right Cart Pane (Tablets / Expanded screens)
            if (isWide) {
                CartPanel(
                    cart = cart,
                    customers = customers,
                    selectedCustomer = selectedCustomer,
                    onSelectCustomer = { selectedCustomer = it },
                    orderDiscountText = orderDiscountText,
                    onOrderDiscountChange = { orderDiscountText = it.filter { c -> c.isDigit() } },
                    subtotalMinor = invoiceCalc.subtotalMinor,
                    orderDiscountMinor = invoiceCalc.orderDiscountMinor,
                    taxMinor = invoiceCalc.taxMinor,
                    taxEnabled = prefs.taxEnabled,
                    totalMinor = invoiceCalc.totalMinor,
                    onClear = { cart.clear(); orderDiscountText = "" },
                    onCheckout = {
                        pendingRequestId = UUID.randomUUID().toString()
                        showCheckoutDialog = true
                    },
                    modifier = Modifier
                        .weight(0.95f)
                        .fillMaxHeight()
                        .padding(end = 16.dp, top = 8.dp, bottom = 12.dp)
                )
            }
        }

        // Sticky Bottom Cart Bar (Phones / Compact screens)
        if (!isWide && cart.isNotEmpty()) {
            GlassCard(
                padding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                onClick = { showCartSheet = true },
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp)
                    .testTag("pos_open_cart_bar")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.ShoppingCart, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text(
                            "${stringResource(R.string.pos_cart)} (${cart.size})",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                    Text(
                        MoneyEngine.formatMoney(invoiceCalc.totalMinor),
                        style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
    }

    if (showCartSheet) {
        ModalBottomSheet(
            onDismissRequest = { showCartSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            CartPanel(
                cart = cart,
                customers = customers,
                selectedCustomer = selectedCustomer,
                onSelectCustomer = { selectedCustomer = it },
                orderDiscountText = orderDiscountText,
                onOrderDiscountChange = { orderDiscountText = it.filter { c -> c.isDigit() } },
                subtotalMinor = invoiceCalc.subtotalMinor,
                orderDiscountMinor = invoiceCalc.orderDiscountMinor,
                taxMinor = invoiceCalc.taxMinor,
                taxEnabled = prefs.taxEnabled,
                totalMinor = invoiceCalc.totalMinor,
                onClear = { cart.clear(); orderDiscountText = ""; showCartSheet = false },
                onCheckout = {
                    showCartSheet = false
                    pendingRequestId = UUID.randomUUID().toString()
                    showCheckoutDialog = true
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
            )
            Spacer(Modifier.height(20.dp))
        }
    }

    if (showCheckoutDialog && cart.isNotEmpty()) {
        CheckoutPaymentDialog(
            totalMinor = invoiceCalc.totalMinor,
            accounts = accounts,
            selectedCustomer = selectedCustomer,
            isSubmitting = isSubmitting,
            saleNote = saleNote,
            onSaleNoteChange = { saleNote = it },
            onDismiss = { if (!isSubmitting) showCheckoutDialog = false },
            onConfirm = { legs ->
                if (isSubmitting) return@CheckoutPaymentDialog
                isSubmitting = true
                scope.launch {
                    val reqLines = cart.map {
                        CheckoutLineRequest(
                            productId = it.product.id,
                            unitName = it.unitName,
                            conversionFactorMilli = it.conversionFactorMilli,
                            qtyMilli = it.qtyMilli,
                            unitPriceMinor = it.unitPriceMinor,
                            lineDiscountMinor = it.lineDiscountMinor,
                            priceTier = it.priceTier
                        )
                    }
                    val res = container.salesRepo.completeCheckout(
                        clientRequestId = pendingRequestId,
                        customerId = selectedCustomer?.id,
                        priceTier = priceTier,
                        lines = reqLines,
                        orderDiscountMinor = invoiceCalc.orderDiscountMinor,
                        taxEnabled = prefs.taxEnabled,
                        taxRateBps = prefs.taxRateBps,
                        taxInclusive = prefs.taxInclusive,
                        paymentLegs = legs,
                        note = saleNote
                    )
                    isSubmitting = false
                    when (res) {
                        is NexoraResult.Success -> {
                            SoundFeedback.playSuccess(prefs.soundEnabled)
                            cart.clear()
                            orderDiscountText = ""
                            saleNote = ""
                            selectedCustomer = null
                            showCheckoutDialog = false
                            onMessage(msgDone)
                            onSaleCompleted(res.data)
                        }
                        is NexoraResult.Failure -> {
                            SoundFeedback.playError(prefs.soundEnabled)
                            onMessage(
                                when (res.error) {
                                    is NexoraError.InsufficientStock -> errInsufficient
                                    is NexoraError.CustomerRequiredForCredit -> errCreditCust
                                    is NexoraError.InvalidPaymentSplit -> errPayment
                                    else -> res.error.debugMessage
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
private fun CartPanel(
    cart: MutableList<CartLine>,
    customers: List<CustomerEntity>,
    selectedCustomer: CustomerEntity?,
    onSelectCustomer: (CustomerEntity?) -> Unit,
    orderDiscountText: String,
    onOrderDiscountChange: (String) -> Unit,
    subtotalMinor: Long,
    orderDiscountMinor: Long,
    taxMinor: Long,
    taxEnabled: Boolean,
    totalMinor: Long,
    onClear: () -> Unit,
    onCheckout: () -> Unit,
    modifier: Modifier = Modifier
) {
    var custExpanded by remember { mutableStateOf(false) }

    GlassCard(padding = PaddingValues(14.dp), modifier = modifier) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                "${stringResource(R.string.pos_cart)} (${cart.size})",
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
            )
            if (cart.isNotEmpty()) {
                TextButton(onClick = onClear) { Text(stringResource(R.string.action_clear)) }
            }
        }

        ExposedDropdownMenuBox(expanded = custExpanded, onExpandedChange = { custExpanded = !custExpanded }) {
            OutlinedTextField(
                value = selectedCustomer?.name ?: stringResource(R.string.pos_walk_in),
                onValueChange = {},
                readOnly = true,
                label = { Text(stringResource(R.string.pos_select_customer)) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(custExpanded) },
                singleLine = true,
                modifier = Modifier.menuAnchor(MenuAnchorType.PrimaryNotEditable).fillMaxWidth()
            )
            ExposedDropdownMenu(expanded = custExpanded, onDismissRequest = { custExpanded = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.pos_walk_in)) }, onClick = {
                    onSelectCustomer(null); custExpanded = false
                })
                customers.forEach { c ->
                    DropdownMenuItem(text = { Text("${c.name} (${MoneyEngine.formatMoney(c.receivableMinor)})") }, onClick = {
                        onSelectCustomer(c); custExpanded = false
                    })
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (cart.isEmpty()) {
            NexoraEmptyState(
                icon = Icons.Filled.ShoppingCart,
                message = stringResource(R.string.pos_empty_cart),
                modifier = Modifier.weight(1f, fill = false)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(cart, key = { it.key }) { line ->
                    val idx = cart.indexOfFirst { it.key == line.key }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(line.product.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${MoneyEngine.formatMoney(line.unitPriceMinor)} / ${line.unitName}",
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = {
                            if (idx >= 0) {
                                val next = line.qtyMilli - MoneyEngine.QTY_SCALE
                                if (next <= 0L) cart.removeAt(idx)
                                else cart[idx] = line.copy(qtyMilli = next)
                            }
                        }) {
                            Icon(Icons.Filled.Remove, contentDescription = "-")
                        }
                        Text(
                            MoneyEngine.formatQty(line.qtyMilli),
                            style = MaterialTheme.typography.titleSmall.tabular().copy(fontWeight = FontWeight.Bold)
                        )
                        IconButton(onClick = {
                            if (idx >= 0) {
                                cart[idx] = line.copy(qtyMilli = MoneyEngine.addExact(line.qtyMilli, MoneyEngine.QTY_SCALE))
                            }
                        }) {
                            Icon(Icons.Filled.Add, contentDescription = "+")
                        }
                        IconButton(onClick = { if (idx >= 0) cart.removeAt(idx) }) {
                            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.action_delete), tint = LocalNexoraColors.current.danger)
                        }
                    }
                    HorizontalDivider(color = LocalNexoraColors.current.glassBorder.copy(alpha = 0.5f))
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = orderDiscountText,
            onValueChange = onOrderDiscountChange,
            label = { Text(stringResource(R.string.pos_order_discount)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        SummaryRow(stringResource(R.string.pos_subtotal), MoneyEngine.formatMoney(subtotalMinor))
        if (orderDiscountMinor > 0L) {
            SummaryRow(stringResource(R.string.pos_discount), "-${MoneyEngine.formatMoney(orderDiscountMinor)}")
        }
        if (taxEnabled && taxMinor > 0L) {
            SummaryRow(stringResource(R.string.pos_tax), MoneyEngine.formatMoney(taxMinor))
        }
        HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))
        SummaryRow(
            label = stringResource(R.string.pos_total),
            value = MoneyEngine.formatMoney(totalMinor),
            bold = true
        )
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = onCheckout,
            enabled = cart.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(50.dp).testTag("pos_checkout_button"),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text(stringResource(R.string.pos_checkout), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
fun SummaryRow(label: String, value: String, bold: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = label,
            style = if (bold) MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.bodyMedium,
            color = if (bold) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = (if (bold) MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold) else MaterialTheme.typography.bodyMedium).tabular(),
            color = if (bold) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun CheckoutPaymentDialog(
    totalMinor: Long,
    accounts: List<FinancialAccountEntity>,
    selectedCustomer: CustomerEntity?,
    isSubmitting: Boolean,
    saleNote: String,
    onSaleNoteChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (List<PaymentLegRequest>) -> Unit
) {
    val amounts = remember {
        mutableStateMapOf<String, String>().apply {
            accounts.forEachIndexed { idx, a -> put(a.id, if (idx == 0) totalMinor.toString() else "") }
        }
    }
    val paidSum = accounts.fold(0L) { acc, a ->
        MoneyEngine.addExact(acc, MoneyEngine.parseMoneyMinor(amounts[a.id].orEmpty()) ?: 0L)
    }
    val dueMinor = MoneyEngine.subtractExact(totalMinor, paidSum)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.pos_split_payment)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SummaryRow(stringResource(R.string.pos_total), MoneyEngine.formatMoney(totalMinor), bold = true)
                accounts.forEach { acct ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = amounts[acct.id].orEmpty(),
                            onValueChange = { amounts[acct.id] = it.filter { c -> c.isDigit() } },
                            label = { Text(acct.name) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = {
                            accounts.forEach { amounts[it.id] = if (it.id == acct.id) totalMinor.toString() else "" }
                        }) {
                            Text("100%")
                        }
                    }
                }
                OutlinedTextField(
                    value = saleNote,
                    onValueChange = onSaleNoteChange,
                    label = { Text(stringResource(R.string.pos_note)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                SummaryRow(stringResource(R.string.pos_paid), MoneyEngine.formatMoney(paidSum))
                SummaryRow(
                    stringResource(R.string.pos_credit_due),
                    MoneyEngine.formatMoney(dueMinor.coerceAtLeast(0L)),
                    bold = dueMinor != 0L
                )
                if (dueMinor > 0L && selectedCustomer == null) {
                    Text(
                        stringResource(R.string.error_credit_customer),
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalNexoraColors.current.danger
                    )
                }
                if (dueMinor < 0L) {
                    Text(
                        stringResource(R.string.error_payment_mismatch),
                        style = MaterialTheme.typography.bodySmall,
                        color = LocalNexoraColors.current.danger
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isSubmitting && dueMinor >= 0L && (dueMinor == 0L || selectedCustomer != null),
                onClick = {
                    val legs = accounts.mapNotNull { a ->
                        val amt = MoneyEngine.parseMoneyMinor(amounts[a.id].orEmpty()) ?: 0L
                        if (amt > 0L) PaymentLegRequest(a.id, amt) else null
                    }
                    onConfirm(legs)
                },
                modifier = Modifier.testTag("confirm_sale_button")
            ) {
                Text(stringResource(R.string.pos_complete_sale))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !isSubmitting) { Text(stringResource(R.string.action_cancel)) }
        }
    )
}
