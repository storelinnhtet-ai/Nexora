package com.nexora.pos.feature.sales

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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexora.pos.app.di.CoreAppContainer
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.receipt.ReceiptDocument
import com.nexora.pos.core.data.receipt.ReceiptTextFormatter
import com.nexora.pos.core.data.receipt.ReceiptTimeFormatter
import com.nexora.pos.core.database.entity.CustomerEntity
import com.nexora.pos.core.database.entity.ProductUnitEntity
import com.nexora.pos.core.database.entity.SaleEntity
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.model.RateBps
import com.nexora.pos.core.domain.model.SaleStatus
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import com.nexora.pos.core.export.NexoraShareHelper
import com.nexora.pos.core.export.ReceiptImageExporter
import com.nexora.pos.core.localization.LocalNexoraStrings
import com.nexora.pos.core.localization.NexoraHubStrings
import com.nexora.pos.core.localization.NexoraPhase10Strings
import kotlinx.coroutines.launch

@Composable
fun SalesHubScreen(
    container: CoreAppContainer,
    settings: NexoraSettings,
    hub: NexoraHubStrings,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val strings = LocalNexoraStrings.current
    val money: (Long) -> String = { strings.formatMoney(it, settings.currencyDisplayStyle) }

    val products by container.inventoryRepository.activeProducts.collectAsStateWithLifecycle(emptyList())
    val customers by container.customerRepository.activeCustomers.collectAsStateWithLifecycle(emptyList())
    val accounts by container.financeAccountRepository.activeAccounts.collectAsStateWithLifecycle(emptyList())
    val sales by container.database.saleDao().observeAll().collectAsStateWithLifecycle(emptyList())
    val allRefunds by container.database.refundDao().observeInRange(0L, Long.MAX_VALUE).collectAsStateWithLifecycle(emptyList())
    val p10 = remember(settings.languageTag) { NexoraPhase10Strings.forLanguage(settings.languageTag) }
    val refundsBySale = remember(allRefunds) { allRefunds.groupBy { it.saleId } }

    // Preload configured alternate units for all active products
    var productUnitsMap by remember { mutableStateOf<Map<String, List<ProductUnitEntity>>>(emptyMap()) }
    LaunchedEffect(products) {
        val loaded = LinkedHashMap<String, List<ProductUnitEntity>>(products.size)
        for (p in products) {
            val units = container.database.productUnitDao().getForProduct(p.id)
            if (units.isNotEmpty()) loaded[p.id] = units
        }
        productUnitsMap = loaded
    }

    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var activeReceipt by remember { mutableStateOf<ReceiptDocument?>(null) }
    var refundTarget by remember { mutableStateOf<SaleEntity?>(null) }
    var refundHistoryTarget by remember { mutableStateOf<SaleEntity?>(null) }
    var showAddCustomer by remember { mutableStateOf(false) }
    var payCustomerTarget by remember { mutableStateOf<CustomerEntity?>(null) }

    // Multi-unit Cart state: cartKey = "$productId|$unitName|$factorMilli" -> whole qty
    val cartQty = remember { mutableStateMapOf<String, Long>() }
    val selectedUnitByProduct = remember { mutableStateMapOf<String, String>() } // productId -> unitName
    var tier by rememberSaveable { mutableStateOf(settings.defaultPriceTier) }
    var selectedCustomerId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedAccountId by rememberSaveable { mutableStateOf<String?>(null) }
    var creditMode by rememberSaveable { mutableStateOf(false) }
    var orderDiscText by rememberSaveable { mutableStateOf("0") }
    var search by rememberSaveable { mutableStateOf("") }

    val resolvedAccountId = selectedAccountId?.takeIf { id -> accounts.any { it.id == id } }
        ?: accounts.firstOrNull()?.id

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
                listOf(hub.tabPos, hub.tabHistory, hub.tabCustomers).forEachIndexed { idx, label ->
                    FilterChip(
                        selected = tabIndex == idx,
                        onClick = { tabIndex = idx },
                        label = { Text(label) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("sales_tab_$idx")
                    )
                }
            }

            when (tabIndex) {
                0 -> {
                    val filtered = products.filter {
                        search.isBlank() || it.name.contains(search, true) || it.productCode.contains(search, true)
                    }
                    data class CartEntry(
                        val productId: String,
                        val unitName: String,
                        val factorMilli: Long,
                        val qty: Long,
                        val unitPriceMinor: Long
                    )
                    val cartLines = cartQty.entries.mapNotNull { (key, q) ->
                        if (q <= 0L) return@mapNotNull null
                        val parts = key.split("|")
                        if (parts.size != 3) return@mapNotNull null
                        val pid = parts[0]
                        val uName = parts[1]
                        val uFactor = parts[2].toLongOrNull() ?: return@mapNotNull null
                        val p = products.find { it.id == pid } ?: return@mapNotNull null
                        val alt = productUnitsMap[pid]?.find { it.unitName == uName && it.conversionFactorMilli == uFactor }
                        val unitPrice = when {
                            alt != null -> if (tier == PriceTier.WHOLESALE) alt.wholesalePriceMinor else alt.retailPriceMinor
                            uFactor == QtyMilli.ONE.value -> if (tier == PriceTier.WHOLESALE) p.wholesalePriceMinor else p.retailPriceMinor
                            else -> {
                                val basePrice = if (tier == PriceTier.WHOLESALE) p.wholesalePriceMinor else p.retailPriceMinor
                                com.nexora.pos.core.domain.engine.FinancialEngine.mulDivHalfUp(basePrice, uFactor, QtyMilli.ONE.value)
                            }
                        }
                        CartEntry(pid, uName, uFactor, q, unitPrice)
                    }
                    val estimatedSubtotal = cartLines.fold(0L) { acc, entry ->
                        acc + entry.unitPriceMinor * entry.qty
                    }
                    val orderDisc = MoneyMinor.parse(orderDiscText)?.value?.coerceAtLeast(0L) ?: 0L
                    val estimatedNet = (estimatedSubtotal - orderDisc).coerceAtLeast(0L)

                    LazyColumn(
                        modifier = Modifier.weight(1f).testTag("sales_pos_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        item {
                            OutlinedTextField(
                                value = search,
                                onValueChange = { search = it },
                                label = { Text(hub.search) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = tier == PriceTier.RETAIL,
                                    onClick = { tier = PriceTier.RETAIL },
                                    label = { Text(hub.retailTier) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                FilterChip(
                                    selected = tier == PriceTier.WHOLESALE,
                                    onClick = { tier = PriceTier.WHOLESALE },
                                    label = { Text(hub.wholesaleTier) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                                FilterChip(
                                    selected = creditMode,
                                    onClick = { creditMode = !creditMode },
                                    label = { Text(hub.creditSale) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                        if (filtered.isEmpty()) {
                            item { Text(hub.noProductsYet, modifier = Modifier.padding(vertical = 20.dp)) }
                        } else {
                            items(filtered, key = { it.id }) { p ->
                                val altUnits = productUnitsMap[p.id].orEmpty()
                                val activeUnitName = selectedUnitByProduct[p.id] ?: p.baseUnitName
                                val activeAlt = altUnits.find { it.unitName == activeUnitName }
                                val activeFactor = activeAlt?.conversionFactorMilli ?: QtyMilli.ONE.value
                                val price = when {
                                    activeAlt != null -> if (tier == PriceTier.WHOLESALE) activeAlt.wholesalePriceMinor else activeAlt.retailPriceMinor
                                    else -> if (tier == PriceTier.WHOLESALE) p.wholesalePriceMinor else p.retailPriceMinor
                                }
                                val cartKey = "${p.id}|$activeUnitName|$activeFactor"
                                val q = cartQty[cartKey] ?: 0L
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(p.name, fontWeight = FontWeight.SemiBold)
                                                Text(
                                                    "${p.productCode} • ${money(price)}/$activeUnitName • ${QtyMilli(p.stockQtyMilli).format()} ${p.baseUnitName}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                                OutlinedButton(
                                                    onClick = { if (q > 0L) cartQty[cartKey] = q - 1L },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) { Text("−") }
                                                Text(q.toString(), fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp))
                                                Button(
                                                    onClick = { cartQty[cartKey] = q + 1L },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) { Text("+") }
                                            }
                                        }
                                        if (altUnits.isNotEmpty()) {
                                            Row(
                                                Modifier.horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                FilterChip(
                                                    selected = activeUnitName == p.baseUnitName,
                                                    onClick = { selectedUnitByProduct[p.id] = p.baseUnitName },
                                                    label = { Text("${p.baseUnitName} (1)") },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                )
                                                altUnits.forEach { u ->
                                                    FilterChip(
                                                        selected = activeUnitName == u.unitName,
                                                        onClick = { selectedUnitByProduct[p.id] = u.unitName },
                                                        label = { Text("${u.unitName} (${QtyMilli(u.conversionFactorMilli).format()})") },
                                                        modifier = Modifier.heightIn(min = 48.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (cartLines.isNotEmpty()) {
                            item {
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(16.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                                ) {
                                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("${hub.cartTitle}: ${cartLines.sumOf { it.qty }} • ${money(estimatedNet)}", fontWeight = FontWeight.Bold)
                                        cartLines.forEach { entry ->
                                            val prodName = products.find { it.id == entry.productId }?.name ?: entry.productId
                                            Text(
                                                "• $prodName: ${entry.qty} ${entry.unitName} (${p10.baseEquivalent}: ${QtyMilli(entry.qty * entry.factorMilli).format()}) — ${money(entry.unitPriceMinor * entry.qty)}",
                                                style = MaterialTheme.typography.labelSmall
                                            )
                                        }
                                        OutlinedTextField(
                                            value = orderDiscText,
                                            onValueChange = { orderDiscText = it },
                                            label = { Text(hub.orderDiscount) },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        if (customers.isNotEmpty()) {
                                            Row(
                                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                FilterChip(
                                                    selected = selectedCustomerId == null,
                                                    onClick = { selectedCustomerId = null },
                                                    label = { Text(hub.walkInCustomer) },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                )
                                                customers.forEach { c ->
                                                    FilterChip(
                                                        selected = selectedCustomerId == c.id,
                                                        onClick = { selectedCustomerId = c.id },
                                                        label = { Text(c.name) },
                                                        modifier = Modifier.heightIn(min = 48.dp)
                                                    )
                                                }
                                            }
                                        }
                                        if (!creditMode && accounts.isNotEmpty()) {
                                            Row(
                                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                accounts.forEach { a ->
                                                    FilterChip(
                                                        selected = resolvedAccountId == a.id,
                                                        onClick = { selectedAccountId = a.id },
                                                        label = { Text(a.name) },
                                                        modifier = Modifier.heightIn(min = 48.dp)
                                                    )
                                                }
                                            }
                                        }
                                        Button(
                                            onClick = {
                                                scope.launch {
                                                    val lines = cartLines.map { entry ->
                                                        SaleRequestLine(
                                                            productId = entry.productId,
                                                            unitName = entry.unitName,
                                                            factorMilli = entry.factorMilli,
                                                            qty = QtyMilli.ofWhole(entry.qty),
                                                            unitPrice = MoneyMinor(entry.unitPriceMinor),
                                                            lineDiscount = MoneyMinor.ZERO,
                                                            priceTier = tier
                                                        )
                                                    }
                                                    val taxAmount = if (settings.taxEnabled && !settings.taxInclusive && settings.taxRateBps > 0L) {
                                                        com.nexora.pos.core.domain.engine.FinancialEngine.mulDivHalfUp(estimatedNet, settings.taxRateBps, 10_000L)
                                                    } else 0L
                                                    val payLegs = if (creditMode || resolvedAccountId == null) {
                                                        emptyList()
                                                    } else {
                                                        listOf(SalePaymentLeg(resolvedAccountId, MoneyMinor(estimatedNet + taxAmount)))
                                                    }
                                                    val res = container.salesRepository.completeSale(
                                                        clientRequestId = container.idGenerator.nextId(),
                                                        customerId = selectedCustomerId,
                                                        priceTier = tier,
                                                        lines = lines,
                                                        orderDiscount = MoneyMinor(orderDisc),
                                                        taxEnabled = settings.taxEnabled,
                                                        taxRate = RateBps(settings.taxRateBps),
                                                        taxInclusive = settings.taxInclusive,
                                                        paymentLegs = payLegs,
                                                        costingPolicy = settings.costingPolicy,
                                                        allowNegativeStock = settings.allowNegativeStock
                                                    )
                                                    when (res) {
                                                        is NexoraResult.Success -> {
                                                            cartQty.clear()
                                                            orderDiscText = "0"
                                                            onFeedback(hub.saleCompleted)
                                                            val r = container.receiptRepository.buildSaleReceipt(res.value, settings)
                                                            if (r is NexoraResult.Success) activeReceipt = r.value
                                                        }
                                                        is NexoraResult.Failure -> onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                                                    }
                                                }
                                            },
                                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("pos_complete_sale")
                                        ) { Text(hub.completeSale) }
                                    }
                                }
                            }
                        }
                    }
                }
                1 -> {
                    LazyColumn(
                        modifier = Modifier.weight(1f).testTag("sales_history_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (sales.isEmpty()) {
                            item { Text(hub.noSalesYet, modifier = Modifier.padding(vertical = 20.dp)) }
                        } else {
                            items(sales, key = { it.id }) { sale ->
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(sale.receiptNo, fontWeight = FontWeight.Bold)
                                            Text(money(sale.totalMinor), fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                                        }
                                        Text("${ReceiptTimeFormatter.formatYangon(sale.soldAtEpochMs, settings.dateDisplayFormat, settings.timeDisplayFormat)} • ${sale.status}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        val saleRefunds = refundsBySale[sale.id].orEmpty()
                                        Row(
                                            Modifier.horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            OutlinedButton(
                                                onClick = {
                                                    scope.launch {
                                                        val r = container.receiptRepository.buildSaleReceipt(sale.id, settings, isReprint = true)
                                                        if (r is NexoraResult.Success) activeReceipt = r.value
                                                        else if (r is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${r.error.safeDetail}")
                                                    }
                                                },
                                                modifier = Modifier.heightIn(min = 48.dp)
                                            ) { Text(hub.reprintReceipt) }
                                            if (sale.status != SaleStatus.REFUNDED.name) {
                                                OutlinedButton(
                                                    onClick = { refundTarget = sale },
                                                    modifier = Modifier.heightIn(min = 48.dp).testTag("sale_partial_refund_${sale.receiptNo}")
                                                ) { Text(hub.refundSale) }
                                            }
                                            if (saleRefunds.isNotEmpty()) {
                                                TextButton(
                                                    onClick = { refundHistoryTarget = sale },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) { Text("${p10.refundHistoryLabel} (${saleRefunds.size})") }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                else -> {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = { showAddCustomer = true },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("customer_add_button")
                        ) { Text(hub.addCustomer) }
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (customers.isEmpty()) {
                                item { Text(hub.noCustomersYet, modifier = Modifier.padding(vertical = 20.dp)) }
                            } else {
                                items(customers, key = { it.id }) { c ->
                                    Card(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(c.name, fontWeight = FontWeight.SemiBold)
                                                Text("${c.phone} • ${hub.receivableBalance}: ${money(c.receivableMinor)}",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                            if (c.receivableMinor > 0L) {
                                                Button(
                                                    onClick = { payCustomerTarget = c },
                                                    modifier = Modifier.heightIn(min = 48.dp)
                                                ) { Text(hub.collectPayment) }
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
    }

    activeReceipt?.let { doc ->
        val useBurmese = when (settings.receiptLanguage) {
            "en" -> false
            "my" -> true
            else -> settings.languageTag != "en"
        }
        val text = remember(doc, settings.printerPaperWidthMm, useBurmese) {
            ReceiptTextFormatter.formatPlainText(doc, settings.printerPaperWidthMm, useBurmese)
        }
        AlertDialog(
            onDismissRequest = { activeReceipt = null },
            title = { Text("${hub.receiptTitle} — ${doc.receiptNo}") },
            text = { Text(text, style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(
                        onClick = {
                            val res = ReceiptImageExporter.savePngToCache(context, doc, settings.printerPaperWidthMm, useBurmese)
                            if (res is NexoraResult.Success) {
                                context.startActivity(NexoraShareHelper.buildSharePngIntent(context, res.value, hub.sharePng))
                            } else if (res is NexoraResult.Failure) {
                                onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text(hub.sharePng) }
                    TextButton(
                        onClick = {
                            scope.launch {
                                val res = container.thermalPrinterClient.printReceipt(doc, settings, useBurmese)
                                if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                            }
                        },
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) { Text(hub.printReceipt) }
                }
            },
            dismissButton = {
                TextButton(onClick = { activeReceipt = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.close) }
            }
        )
    }

    if (showAddCustomer) {
        var name by remember { mutableStateOf("") }
        var phone by remember { mutableStateOf("") }
        var allowCredit by remember { mutableStateOf(true) }
        var limitText by remember { mutableStateOf("0") }
        AlertDialog(
            onDismissRequest = { showAddCustomer = false },
            title = { Text(hub.addCustomer) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(name, { name = it }, label = { Text(hub.name) }, singleLine = true)
                    OutlinedTextField(phone, { phone = it }, label = { Text(hub.phone) }, singleLine = true)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(hub.allowCredit)
                        Switch(allowCredit, { allowCredit = it })
                    }
                    if (allowCredit) {
                        OutlinedTextField(limitText, { limitText = it }, label = { Text(hub.creditLimit) }, singleLine = true)
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        scope.launch {
                            val lim = MoneyMinor.parse(limitText)?.value?.takeIf { it > 0L }?.let(::MoneyMinor)
                            val res = container.customerRepository.saveCustomer(null, name, phone = phone, allowCredit = allowCredit, creditLimit = lim)
                            if (res is NexoraResult.Success) { showAddCustomer = false; onFeedback(hub.successSaved) }
                            else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(hub.save) }
            },
            dismissButton = { TextButton(onClick = { showAddCustomer = false }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    payCustomerTarget?.let { c ->
        var amtText by remember { mutableStateOf(c.receivableMinor.toString()) }
        var acctId by remember { mutableStateOf(resolvedAccountId) }
        AlertDialog(
            onDismissRequest = { payCustomerTarget = null },
            title = { Text("${hub.collectPayment} — ${c.name}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(amtText, { amtText = it }, label = { Text(hub.amountMmk) }, singleLine = true)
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
                        scope.launch {
                            val amt = MoneyMinor.parse(amtText)
                            if (amt == null || acctId == null) { onFeedback(hub.errorPrefix); return@launch }
                            val res = container.customerRepository.recordCustomerPayment(container.idGenerator.nextId(), c.id, acctId!!, amt)
                            if (res is NexoraResult.Success) { payCustomerTarget = null; onFeedback(hub.paymentRecorded) }
                            else if (res is NexoraResult.Failure) onFeedback("${hub.errorPrefix}: ${res.error.safeDetail}")
                        }
                    },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(hub.save) }
            },
            dismissButton = { TextButton(onClick = { payCustomerTarget = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.cancel) } }
        )
    }

    refundTarget?.let { sale ->
        PartialRefundDialog(
            container = container,
            sale = sale,
            accounts = accounts,
            defaultAccountId = resolvedAccountId,
            settings = settings,
            hub = hub,
            p10 = p10,
            onFeedback = onFeedback,
            onRefundSuccess = { refundId ->
                refundTarget = null
                scope.launch {
                    val r = container.receiptRepository.buildRefundReceipt(refundId, settings)
                    if (r is NexoraResult.Success) activeReceipt = r.value
                }
            },
            onDismiss = { refundTarget = null }
        )
    }

    refundHistoryTarget?.let { sale ->
        val saleRefunds = refundsBySale[sale.id].orEmpty()
        AlertDialog(
            onDismissRequest = { refundHistoryTarget = null },
            title = { Text("${p10.refundHistoryLabel} — ${sale.receiptNo}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    saleRefunds.forEach { ref ->
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(ref.refundNo, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                                Text("-${money(ref.refundTotalMinor)}", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                            }
                            Text(
                                "${p10.refundCreditReduction}: ${money(ref.creditReducedMinor)} • ${p10.refundCashPayout}: ${money(ref.cashRefundedMinor)} • ${p10.refundTaxReversal}: ${money(ref.taxReversedMinor)}",
                                style = MaterialTheme.typography.labelSmall
                            )
                            Text(
                                ReceiptTimeFormatter.formatYangon(ref.refundedAtEpochMs, settings.dateDisplayFormat, settings.timeDisplayFormat),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { refundHistoryTarget = null }, modifier = Modifier.heightIn(min = 48.dp)) { Text(hub.close) }
            }
        )
    }
}
