package com.nexora.pos.feature.tools

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Backup
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nexora.pos.app.di.CoreAppContainer
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.backup.BackupRestorePreview
import com.nexora.pos.core.data.migration.LegacyMigrationPreview
import com.nexora.pos.core.data.migration.LegacyMigrationReport
import com.nexora.pos.core.data.migration.MigrationIssueSeverity
import com.nexora.pos.core.data.receipt.ReceiptTimeFormatter
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.localization.NexoraHubStrings
import com.nexora.pos.core.localization.NexoraPhase10Strings
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Phase 10 Data Protection cards embedded in Tools & Settings:
 * 1) Offline Backup V2 (.zip) export + SAF restore with V1 JSON compatibility, SHA-256 verification,
 *    path-traversal protection, and explicit preview confirmation before replacing DB data.
 * 2) User-initiated, read-only Legacy Database Migration (nexora_pos.db -> nexora_clean_v1.db)
 *    with inspection preview, explicit confirmation, and source SHA-256 verification.
 */
@Composable
fun DataProtectionSection(
    container: CoreAppContainer,
    settings: NexoraSettings,
    hub: NexoraHubStrings,
    p10: NexoraPhase10Strings,
    onFeedback: (String) -> Unit
) {
    val scope = rememberCoroutineScope()

    var isBusy by remember { mutableStateOf(false) }
    var backupStatusMsg by remember { mutableStateOf<String?>(null) }
    var backupStatusIsError by remember { mutableStateOf(false) }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var pendingRestorePreview by remember { mutableStateOf<BackupRestorePreview?>(null) }

    var migrationPreview by remember { mutableStateOf<LegacyMigrationPreview?>(null) }
    var migrationReport by remember { mutableStateOf<LegacyMigrationReport?>(null) }
    var migrationError by remember { mutableStateOf<String?>(null) }
    var showMigrationConfirm by remember { mutableStateOf(false) }
    var includeLegacyPrefs by remember { mutableStateOf(true) }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null || isBusy) return@rememberLauncherForActivityResult
        isBusy = true
        backupStatusMsg = null
        backupStatusIsError = false
        scope.launch {
            val res = container.backupV2Repository.exportBackupV2(uri)
            when (res) {
                is NexoraResult.Success -> {
                    val m = res.value
                    val totalRows = m.tableCounts.values.sum()
                    val msg = "${p10.backupExportSuccess} (${p10.backupRowsLabel}: $totalRows, ${p10.backupImagesLabel}: ${m.imageChecksums.size})"
                    backupStatusMsg = msg
                    backupStatusIsError = false
                    onFeedback(p10.backupExportSuccess)
                }
                is NexoraResult.Failure -> {
                    val msg = "${hub.errorPrefix}: ${res.error.safeDetail}"
                    backupStatusMsg = msg
                    backupStatusIsError = true
                    onFeedback(msg)
                }
            }
            isBusy = false
        }
    }

    val restorePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || isBusy) return@rememberLauncherForActivityResult
        isBusy = true
        backupStatusMsg = null
        backupStatusIsError = false
        scope.launch {
            when (val res = container.backupV2Repository.inspectBackup(uri)) {
                is NexoraResult.Success -> {
                    pendingRestoreUri = uri
                    pendingRestorePreview = res.value
                }
                is NexoraResult.Failure -> {
                    val msg = "${hub.errorPrefix}: ${res.error.safeDetail}"
                    backupStatusMsg = msg
                    backupStatusIsError = true
                    onFeedback(msg)
                }
            }
            isBusy = false
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        // ─── Backup V2 Card ────────────────────────────────────────────────
        Card(
            modifier = Modifier.fillMaxWidth().testTag("backup_v2_card"),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Backup,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(p10.backupTitle, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    p10.backupDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Button(
                    onClick = {
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).apply {
                            timeZone = TimeZone.getTimeZone("Asia/Yangon")
                        }.format(Date(container.clock.nowEpochMs()))
                        exportLauncher.launch("nexora_backup_v2_$stamp.zip")
                    },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("backup_v2_export_button")
                ) {
                    if (isBusy) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp).padding(end = 4.dp),
                            strokeWidth = 2.dp
                        )
                    }
                    Text(p10.backupExport)
                }

                OutlinedButton(
                    onClick = {
                        restorePickerLauncher.launch(arrayOf("application/zip", "application/json", "*/*"))
                    },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("backup_v2_restore_button")
                ) {
                    Icon(Icons.Outlined.Restore, contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(" ${p10.backupRestore}")
                }

                backupStatusMsg?.let { msg ->
                    Surface(
                        color = if (backupStatusIsError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().testTag("backup_v2_status")
                    ) {
                        Text(
                            text = msg,
                            color = if (backupStatusIsError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
            }
        }

        // ─── Legacy Migration Card ─────────────────────────────────────────
        Card(
            modifier = Modifier.fillMaxWidth().testTag("legacy_migration_card"),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Storage,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(p10.migrationTitle, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    p10.migrationDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedButton(
                    onClick = {
                        if (isBusy) return@OutlinedButton
                        isBusy = true
                        migrationError = null
                        migrationReport = null
                        scope.launch {
                            when (val res = container.legacyMigrationRepository.inspectLegacyDatabase()) {
                                is NexoraResult.Success -> {
                                    migrationPreview = res.value
                                    includeLegacyPrefs = res.value.prefsToImport
                                }
                                is NexoraResult.Failure -> {
                                    migrationError = "${hub.errorPrefix}: ${res.error.safeDetail}"
                                    onFeedback(migrationError!!)
                                }
                            }
                            isBusy = false
                        }
                    },
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("legacy_migration_inspect_button")
                ) {
                    Text(p10.migrationInspect)
                }

                migrationError?.let { err ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(err, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                    }
                }

                migrationPreview?.let { preview ->
                    HorizontalDivider()
                    if (!preview.legacyDbExists) {
                        Text(p10.migrationNotFound, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        preview.sourceSha256?.let { sha ->
                            Text(
                                "SHA-256: ${sha.take(24)}…",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (preview.alreadyMigrated) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(p10.migrationAlreadyDone, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                            }
                        }

                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${p10.migrationToImport}: ${preview.totalToImport}", fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
                            Text("${p10.migrationToSkip}: ${preview.totalToSkip}", style = MaterialTheme.typography.bodySmall)
                            Text("${p10.migrationFlagged}: ${preview.totalFlagged}", style = MaterialTheme.typography.bodySmall, color = if (preview.totalFlagged > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                        }

                        preview.entitySummaries
                            .filter { it.totalFound > 0 }
                            .forEach { row ->
                                Text(
                                    "• ${row.table}: +${row.toImport} / skip ${row.toSkipDuplicate} / flag ${row.flagged}",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }

                        if (preview.issues.isNotEmpty()) {
                            Text(p10.backupWarningsTitle, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
                            preview.issues.take(8).forEach { issue ->
                                val prefix = when (issue.severity) {
                                    MigrationIssueSeverity.INCOMPATIBLE -> "[INCOMPATIBLE]"
                                    MigrationIssueSeverity.FLAGGED -> "[FLAGGED]"
                                    MigrationIssueSeverity.SKIPPED -> "[SKIP]"
                                }
                                Text(
                                    "$prefix ${issue.table} (${issue.recordId}): ${issue.reason}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (issue.severity == MigrationIssueSeverity.SKIPPED) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                                )
                            }
                            if (preview.issues.size > 8) {
                                Text("… +${preview.issues.size - 8}", style = MaterialTheme.typography.labelSmall)
                            }
                        }

                        preview.blockerMessage?.let { blocker ->
                            Text(blocker, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        }

                        if (preview.legacyPrefsExist) {
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(
                                    checked = includeLegacyPrefs,
                                    onCheckedChange = { includeLegacyPrefs = it },
                                    modifier = Modifier.testTag("legacy_include_prefs_checkbox")
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(p10.migrationIncludePrefs, style = MaterialTheme.typography.bodySmall)
                                    Text(preview.prefsSummary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }

                        Button(
                            onClick = { showMigrationConfirm = true },
                            enabled = !isBusy && preview.canImportSafely && !preview.alreadyMigrated,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("legacy_migration_import_button")
                        ) {
                            Text(p10.migrationImport)
                        }
                    }
                }

                migrationReport?.let { rep ->
                    HorizontalDivider()
                    val isClean = rep.fullySucceeded || rep.alreadyCompletedPreviously
                    Surface(
                        color = if (isClean) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().testTag("legacy_migration_result")
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            val title = when {
                                rep.alreadyCompletedPreviously -> p10.migrationAlreadyDone
                                rep.fullySucceeded -> p10.migrationFullSuccess
                                else -> p10.migrationPartialWarning
                            }
                            Text(title, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                            val totalImp = rep.importedByTable.values.sum()
                            Text(
                                "Imported: $totalImp • Skipped: ${rep.skippedCount} • Flagged: ${rep.flaggedCount} • Failed: ${rep.failedCount}",
                                style = MaterialTheme.typography.labelSmall
                            )
                            if (rep.sourceUnchanged) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Outlined.Security, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Text(p10.migrationSourceVerified, style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ─── Restore Preview Confirmation Dialog ────────────────────────────────
    val restorePreview = pendingRestorePreview
    val restoreUri = pendingRestoreUri
    if (restorePreview != null && restoreUri != null) {
        val totalRows = restorePreview.tableCounts.values.sum()
        AlertDialog(
            onDismissRequest = {
                if (!isBusy) {
                    pendingRestorePreview = null
                    pendingRestoreUri = null
                }
            },
            title = { Text(p10.backupConfirmTitle) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        shape = RoundedCornerShape(8.dp)
                    ) {
                        Text(
                            text = if (restorePreview.sourceFormatVersion == 1) p10.backupFormatV1Badge else p10.backupFormatV2Badge,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    Text(p10.backupConfirmBody, style = MaterialTheme.typography.bodySmall)
                    if (restorePreview.createdAtEpochMs > 0L) {
                        Text(
                            ReceiptTimeFormatter.formatYangon(
                                restorePreview.createdAtEpochMs,
                                settings.dateDisplayFormat,
                                settings.timeDisplayFormat
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text("${p10.backupRowsLabel}: $totalRows", fontWeight = FontWeight.SemiBold)
                    Text("${p10.backupImagesLabel}: ${restorePreview.imageCount}", style = MaterialTheme.typography.bodySmall)
                    if (restorePreview.hasSettings) {
                        Text("✓ ${p10.backupSettingsIncluded}", style = MaterialTheme.typography.bodySmall)
                    }
                    restorePreview.tableCounts
                        .filter { it.value > 0 }
                        .entries
                        .take(12)
                        .forEach { (table, count) ->
                            Text("• $table: $count", style = MaterialTheme.typography.labelSmall)
                        }
                    if (restorePreview.warnings.isNotEmpty()) {
                        HorizontalDivider()
                        Text(p10.backupWarningsTitle, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.error)
                        restorePreview.warnings.forEach { w ->
                            Text("• $w", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isBusy) return@Button
                        isBusy = true
                        scope.launch {
                            when (val res = container.backupV2Repository.restoreBackup(restoreUri)) {
                                is NexoraResult.Success -> {
                                    val s = res.value
                                    val msg = "${p10.backupRestoreSuccess} (${p10.backupRowsLabel}: ${s.totalRowsRestored}, ${p10.backupImagesLabel}: ${s.imagesRestored})"
                                    backupStatusMsg = msg
                                    backupStatusIsError = false
                                    onFeedback(p10.backupRestoreSuccess)
                                    pendingRestorePreview = null
                                    pendingRestoreUri = null
                                }
                                is NexoraResult.Failure -> {
                                    val msg = "${hub.errorPrefix}: ${res.error.safeDetail}"
                                    backupStatusMsg = msg
                                    backupStatusIsError = true
                                    onFeedback(msg)
                                    pendingRestorePreview = null
                                    pendingRestoreUri = null
                                }
                            }
                            isBusy = false
                        }
                    },
                    enabled = !isBusy,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("backup_v2_confirm_restore")
                ) { Text(p10.confirm) }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingRestorePreview = null
                        pendingRestoreUri = null
                    },
                    enabled = !isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(hub.cancel) }
            }
        )
    }

    // ─── Legacy Migration Confirmation Dialog ──────────────────────────────
    if (showMigrationConfirm) {
        AlertDialog(
            onDismissRequest = { if (!isBusy) showMigrationConfirm = false },
            title = { Text(p10.migrationConfirmTitle) },
            text = { Text(p10.migrationConfirmBody, style = MaterialTheme.typography.bodySmall) },
            confirmButton = {
                Button(
                    onClick = {
                        if (isBusy) return@Button
                        isBusy = true
                        scope.launch {
                            when (val res = container.legacyMigrationRepository.executeMigration(includeLegacyPrefs)) {
                                is NexoraResult.Success -> {
                                    migrationReport = res.value
                                    migrationPreview = null
                                    showMigrationConfirm = false
                                    onFeedback(
                                        when {
                                            res.value.alreadyCompletedPreviously -> p10.migrationAlreadyDone
                                            res.value.fullySucceeded -> p10.migrationFullSuccess
                                            else -> p10.migrationPartialWarning
                                        }
                                    )
                                }
                                is NexoraResult.Failure -> {
                                    migrationError = "${hub.errorPrefix}: ${res.error.safeDetail}"
                                    showMigrationConfirm = false
                                    onFeedback(migrationError!!)
                                }
                            }
                            isBusy = false
                        }
                    },
                    enabled = !isBusy,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("legacy_migration_confirm_import")
                ) { Text(p10.confirm) }
            },
            dismissButton = {
                TextButton(
                    onClick = { showMigrationConfirm = false },
                    enabled = !isBusy,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) { Text(hub.cancel) }
            }
        )
    }
}
