package com.example.nexora.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.nexora.NexoraAppContainer
import com.example.nexora.data.db.SaleEntity
import com.example.nexora.data.db.SaleItemEntity
import com.example.nexora.data.prefs.AppPreferences
import com.example.nexora.data.repo.IntegrityReport
import com.example.nexora.data.repo.SaleDetailBundle
import com.example.nexora.domain.NexoraResult
import com.example.nexora.platform.PairedPrinterDevice
import com.example.nexora.ui.components.GlassCard
import com.example.nexora.ui.components.NexoraBadge
import com.example.ui.theme.LocalNexoraColors
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ToolsScreen(
    container: NexoraAppContainer,
    prefs: AppPreferences,
    onMessage: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
    var integrityReport by remember { mutableStateOf<IntegrityReport?>(null) }
    var showPrinterPicker by remember { mutableStateOf(false) }
    var pairedPrinters by remember { mutableStateOf<List<PairedPrinterDevice>>(emptyList()) }
    val permNeededMsg = stringResource(R.string.tools_printer_permission_needed)

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                when (val res = container.backupRepo.exportBackupV2(uri)) {
                    is NexoraResult.Success -> {
                        container.preferences.setLastBackupTimestamp(res.data.createdAtEpochMs)
                        onMessage("Backup V2 saved (${res.data.productCount} products, ${res.data.imageCount} images)")
                    }
                    is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                }
            }
        }
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                when (val res = container.backupRepo.restoreBackup(uri)) {
                    is NexoraResult.Success -> {
                        val s = res.data
                        val warn = if (s.warnings.isNotEmpty()) " • ${s.warnings.first()}" else ""
                        onMessage("Restored V${s.sourceFormatVersion}: ${s.productsRestored} products, ${s.salesRestored} sales$warn")
                    }
                    is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                }
            }
        }
    }

    val exportCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            scope.launch {
                when (val res = container.backupRepo.exportProductsCsv(uri)) {
                    is NexoraResult.Success -> onMessage("Exported ${res.data} products")
                    is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                }
            }
        }
    }

    val importCsvLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                when (val res = container.backupRepo.importProductsCsv(uri)) {
                    is NexoraResult.Success -> {
                        val s = res.data
                        onMessage("Imported ${s.importedCount}, skipped ${s.skippedDuplicates} duplicates")
                    }
                    is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                }
            }
        }
    }

    val btPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            pairedPrinters = container.receiptService.listPairedPrinters()
            showPrinterPicker = true
        } else {
            onMessage(permNeededMsg)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 32.dp)
    ) {
        // Backup & Restore V1/V2
        item {
            GlassCard(padding = PaddingValues(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.Backup, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.tools_backup_title), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                }
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.tools_backup_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                Text(
                    "${stringResource(R.string.tools_last_backup)}: ${if (prefs.lastBackupEpochMs > 0L) dateFmt.format(Date(prefs.lastBackupEpochMs)) else stringResource(R.string.tools_never)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                            exportBackupLauncher.launch("NEXORA_Backup_V2_$stamp.zip")
                        },
                        modifier = Modifier.weight(1f).testTag("export_backup_button")
                    ) { Text(stringResource(R.string.tools_export_backup), maxLines = 1) }
                    OutlinedButton(
                        onClick = { restoreBackupLauncher.launch(arrayOf("application/zip", "application/json", "*/*")) },
                        modifier = Modifier.weight(1f).testTag("restore_backup_button")
                    ) { Text(stringResource(R.string.tools_restore_backup), maxLines = 1) }
                }
            }
        }

        // CSV Import/Export
        item {
            GlassCard(padding = PaddingValues(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.TableChart, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.tools_csv_title), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                }
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.tools_csv_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    Button(
                        onClick = {
                            val stamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                            exportCsvLauncher.launch("NEXORA_Products_$stamp.csv")
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.tools_export_csv), maxLines = 1) }
                    OutlinedButton(
                        onClick = { importCsvLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "*/*")) },
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.tools_import_csv), maxLines = 1) }
                }
            }
        }

        // Bluetooth Thermal Printer
        item {
            GlassCard(padding = PaddingValues(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.Print, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.tools_printer_title), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                }
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.tools_printer_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                Text(
                    if (prefs.printerName.isNotBlank()) "${prefs.printerName} (${prefs.printerAddress})" else stringResource(R.string.tools_printer_none),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.tools_printer_width), style = MaterialTheme.typography.bodyMedium)
                    FilterChip(
                        selected = prefs.printerPaperWidthMm == 58,
                        onClick = { scope.launch { container.preferences.updatePrinterSettings(prefs.printerName, prefs.printerAddress, 58, prefs.autoPrintReceipt) } },
                        label = { Text("58mm") }
                    )
                    FilterChip(
                        selected = prefs.printerPaperWidthMm == 80,
                        onClick = { scope.launch { container.preferences.updatePrinterSettings(prefs.printerName, prefs.printerAddress, 80, prefs.autoPrintReceipt) } },
                        label = { Text("80mm") }
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.tools_printer_auto), style = MaterialTheme.typography.bodyMedium)
                    Switch(
                        checked = prefs.autoPrintReceipt,
                        onCheckedChange = { checked ->
                            scope.launch { container.preferences.updatePrinterSettings(prefs.printerName, prefs.printerAddress, prefs.printerPaperWidthMm, checked) }
                        }
                    )
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !container.receiptService.hasBluetoothPermission()) {
                                btPermLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                            } else {
                                pairedPrinters = container.receiptService.listPairedPrinters()
                                showPrinterPicker = true
                            }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.tools_printer_select), maxLines = 1) }
                    Button(
                        onClick = {
                            scope.launch {
                                val sample = SaleDetailBundle(
                                    sale = SaleEntity(
                                        id = "test", receiptNo = "TEST-0001", clientRequestId = "test",
                                        subtotalMinor = 1000L, orderDiscountMinor = 0L, taxRateBps = 0L,
                                        taxInclusive = false, taxMinor = 0L, totalMinor = 1000L, paidMinor = 1000L,
                                        dueMinor = 0L, totalCostSnapshotMinor = 700L, soldAtEpochMs = System.currentTimeMillis()
                                    ),
                                    items = listOf(
                                        SaleItemEntity(
                                            id = "ti", saleId = "test", productId = "tp",
                                            productNameSnapshot = "စမ်းသပ်ပစ္စည်း (Test Print)", productCodeSnapshot = "TST",
                                            unitNameSnapshot = "pcs", qtyMilli = 1_000L, baseQtyMilli = 1_000L,
                                            unitPriceSnapshotMinor = 1000L, unitCostSnapshotMinor = 700L,
                                            lineTotalMinor = 1000L, lineCogsSnapshotMinor = 700L
                                        )
                                    ),
                                    payments = emptyList()
                                )
                                val bmp = container.receiptService.renderReceiptBitmap(sample, prefs)
                                when (val res = container.receiptService.printBitmapBluetooth(prefs.printerAddress, bmp, prefs.printerPaperWidthMm)) {
                                    is NexoraResult.Success -> onMessage("Test receipt printed")
                                    is NexoraResult.Failure -> onMessage(res.error.debugMessage)
                                }
                            }
                        },
                        enabled = prefs.printerAddress.isNotBlank(),
                        modifier = Modifier.weight(1f)
                    ) { Text(stringResource(R.string.action_test_print), maxLines = 1) }
                }
            }
        }

        // Data Integrity Verification
        item {
            GlassCard(padding = PaddingValues(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(Icons.Outlined.VerifiedUser, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.tools_integrity_title), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
                }
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.tools_integrity_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(10.dp))
                Button(
                    onClick = {
                        scope.launch {
                            val r = container.backupRepo.verifyDataIntegrity()
                            integrityReport = r
                            container.preferences.setLastIntegrityCheckTimestamp(r.checkedAtEpochMs)
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("run_integrity_button")
                ) {
                    Text(stringResource(R.string.action_run_check))
                }
                integrityReport?.let { rep ->
                    Spacer(Modifier.height(10.dp))
                    val color = if (rep.passed) LocalNexoraColors.current.success else LocalNexoraColors.current.danger
                    NexoraBadge(
                        text = "${stringResource(if (rep.passed) R.string.tools_integrity_passed else R.string.tools_integrity_failed)} (${rep.checksRun})",
                        color = color
                    )
                    rep.issues.forEach { issue ->
                        Spacer(Modifier.height(4.dp))
                        Text("• [${issue.code}] ${issue.detail}", style = MaterialTheme.typography.bodySmall, color = color)
                    }
                }
            }
        }
    }

    if (showPrinterPicker) {
        AlertDialog(
            onDismissRequest = { showPrinterPicker = false },
            title = { Text(stringResource(R.string.tools_printer_select)) },
            text = {
                if (pairedPrinters.isEmpty()) {
                    Text(stringResource(R.string.tools_printer_none))
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        pairedPrinters.forEach { p ->
                            OutlinedButton(
                                onClick = {
                                    scope.launch {
                                        container.preferences.updatePrinterSettings(p.name, p.address, prefs.printerPaperWidthMm, prefs.autoPrintReceipt)
                                        showPrinterPicker = false
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("${p.name}\n${p.address}")
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPrinterPicker = false }) { Text(stringResource(R.string.action_close)) }
            }
        )
    }
}
