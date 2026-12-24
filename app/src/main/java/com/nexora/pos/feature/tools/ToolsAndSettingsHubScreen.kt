package com.nexora.pos.feature.tools

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nexora.pos.app.di.CoreAppContainer
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.export.NexoraCsvExporter
import com.nexora.pos.core.export.NexoraShareHelper
import com.nexora.pos.core.localization.NexoraHubStrings
import com.nexora.pos.core.localization.NexoraPhase10Strings
import com.nexora.pos.feature.settings.NexoraSettingsScreen
import com.nexora.pos.feature.settings.SettingsViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File

@Composable
fun ToolsAndSettingsHubScreen(
    container: CoreAppContainer,
    settingsViewModel: SettingsViewModel,
    settings: NexoraSettings,
    hub: NexoraHubStrings,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsState by settingsViewModel.uiState.collectAsStateWithLifecycle()
    var tabIndex by rememberSaveable { mutableIntStateOf(0) }
    var integrityMessage by remember { mutableStateOf<String?>(null) }
    val p10 = remember(settings.languageTag) { NexoraPhase10Strings.forLanguage(settings.languageTag) }

    fun shareCsv(fileName: String, content: String, title: String) {
        val out = File(context.cacheDir, "exports/$fileName").apply {
            parentFile?.mkdirs()
            writeText(content)
        }
        context.startActivity(NexoraShareHelper.buildShareCsvIntent(context, out, title))
        onFeedback(hub.exportReady)
    }

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = tabIndex == 0,
                    onClick = { tabIndex = 0 },
                    label = { Text(hub.tabSettings) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tools_tab_settings")
                )
                FilterChip(
                    selected = tabIndex == 1,
                    onClick = { tabIndex = 1 },
                    label = { Text(hub.tabTools) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("tools_tab_exports")
                )
            }

            if (tabIndex == 0) {
                NexoraSettingsScreen(
                    state = settingsState,
                    onSetLanguage = settingsViewModel::setLanguage,
                    onSetThemeMode = settingsViewModel::setThemeMode,
                    onSetAccentTheme = settingsViewModel::setAccentTheme,
                    onSetCustomColors = settingsViewModel::setCustomColors,
                    onResetCustomColors = settingsViewModel::resetCustomColors,
                    onSetCurrencyStyle = settingsViewModel::setCurrencyStyle,
                    onSetDateTimeFormats = settingsViewModel::setDateTimeFormats,
                    onSaveProfile = settingsViewModel::saveShopProfile,
                    onSetReceiptLanguage = settingsViewModel::setReceiptLanguage,
                    onSavePrinter = settingsViewModel::savePrinterSettings,
                    onOpenPrinterPicker = settingsViewModel::openPrinterPicker,
                    onDismissPrinterPicker = settingsViewModel::dismissPrinterPicker,
                    onSelectPrinterDevice = settingsViewModel::selectAndConnectPrinter,
                    onDisconnectPrinter = settingsViewModel::disconnectPrinter,
                    onTestPrint = settingsViewModel::testPrint,
                    onSetSoundEnabled = settingsViewModel::setSoundEnabled,
                    onSaveTaxPolicy = settingsViewModel::saveTaxPolicy,
                    onDismissFeedback = settingsViewModel::clearFeedback,
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .widthIn(max = 840.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag("tools_exports_list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(hub.toolsLegacyNoticeTitle, fontWeight = FontWeight.Bold)
                                Text(hub.toolsLegacyNoticeBody, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }

                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(hub.toolsIntegrityTitle, fontWeight = FontWeight.SemiBold)
                                Button(
                                    onClick = {
                                        scope.launch {
                                            val checks = container.financeAccountRepository.verifyAllAccountBalances()
                                            val allOk = checks.all { it.balanced }
                                            integrityMessage = if (allOk) {
                                                "${hub.toolsIntegrityPass} (${checks.size})"
                                            } else {
                                                val bad = checks.count { !it.balanced }
                                                "${hub.toolsIntegrityFail} ($bad)"
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("tools_run_integrity")
                                ) { Text(hub.toolsIntegrityRun) }
                                integrityMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                            }
                        }
                    }

                    item {
                        DataProtectionSection(
                            container = container,
                            settings = settings,
                            hub = hub,
                            p10 = p10,
                            onFeedback = onFeedback
                        )
                    }

                    item {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(hub.toolsExportsTitle, fontWeight = FontWeight.SemiBold)
                                val actions: List<Pair<String, suspend () -> Unit>> = listOf(
                                    hub.toolsExportProductsCsv to {
                                        shareCsv("nexora_products.csv", NexoraCsvExporter.exportProducts(container.database.productDao().observeAllIncludingDeleted().first()), hub.toolsExportProductsCsv)
                                    },
                                    hub.toolsExportInventoryCsv to {
                                        shareCsv("nexora_stock_movements.csv", NexoraCsvExporter.exportInventoryMovements(container.database.stockMovementDao().observeInRange(0L, Long.MAX_VALUE).first()), hub.toolsExportInventoryCsv)
                                    },
                                    hub.toolsExportSalesCsv to {
                                        shareCsv("nexora_sales.csv", NexoraCsvExporter.exportSales(container.database.saleDao().observeAll().first()), hub.toolsExportSalesCsv)
                                    },
                                    hub.toolsExportSaleLinesCsv to {
                                        val allSales = container.database.saleDao().observeAll().first()
                                        val lines = allSales.flatMap { container.database.saleDao().getLineItems(it.id) }
                                        shareCsv("nexora_sale_lines.csv", NexoraCsvExporter.exportSaleLines(lines), hub.toolsExportSaleLinesCsv)
                                    },
                                    hub.toolsExportRefundsCsv to {
                                        shareCsv("nexora_refunds.csv", NexoraCsvExporter.exportRefunds(container.database.refundDao().observeInRange(0L, Long.MAX_VALUE).first()), hub.toolsExportRefundsCsv)
                                    },
                                    hub.toolsExportCustomersCsv to {
                                        shareCsv("nexora_customers.csv", NexoraCsvExporter.exportCustomers(container.database.customerDao().observeAll().first()), hub.toolsExportCustomersCsv)
                                    },
                                    hub.toolsExportAllocationsCsv to {
                                        shareCsv("nexora_customer_allocations.csv", NexoraCsvExporter.exportCustomerAllocations(container.database.paymentDao().observeAllCustomerAllocations().first()), hub.toolsExportAllocationsCsv)
                                    },
                                    hub.toolsExportSuppliersCsv to {
                                        shareCsv("nexora_suppliers.csv", NexoraCsvExporter.exportSuppliers(container.database.supplierDao().observeAll().first()), hub.toolsExportSuppliersCsv)
                                    },
                                    hub.toolsExportPosCsv to {
                                        shareCsv("nexora_purchase_orders.csv", NexoraCsvExporter.exportPurchaseOrders(container.database.purchaseOrderDao().observeInRange(0L, Long.MAX_VALUE).first()), hub.toolsExportPosCsv)
                                    },
                                    hub.toolsExportExpensesCsv to {
                                        shareCsv("nexora_expenses.csv", NexoraCsvExporter.exportExpenses(container.database.expenseDao().observeAll().first()), hub.toolsExportExpensesCsv)
                                    },
                                    hub.toolsExportAccountsCsv to {
                                        shareCsv("nexora_accounts.csv", NexoraCsvExporter.exportFinanceAccounts(container.database.financialAccountDao().getAll()), hub.toolsExportAccountsCsv)
                                    },
                                    hub.toolsExportTxnsCsv to {
                                        shareCsv("nexora_account_txns.csv", NexoraCsvExporter.exportAccountTransactions(container.database.accountTxnDao().observeAll().first()), hub.toolsExportTxnsCsv)
                                    },
                                    hub.toolsExportReportsCsv to {
                                        val now = container.clock.nowEpochMs()
                                        val daily = container.dailySalesReportRepository.buildDailyReport(now)
                                        val monthly = container.dailySalesReportRepository.buildMonthlyReport(now)
                                        shareCsv("nexora_reports.csv", NexoraCsvExporter.exportPeriodReports(listOf(daily, monthly)), hub.toolsExportReportsCsv)
                                    }
                                )
                                actions.forEach { (label, block) ->
                                    OutlinedButton(
                                        onClick = { scope.launch { block() } },
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    ) { Text(label) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
