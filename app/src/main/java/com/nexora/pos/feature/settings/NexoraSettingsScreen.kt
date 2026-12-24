package com.nexora.pos.feature.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AttachMoney
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.nexora.pos.core.data.receipt.ReceiptTimeFormatter
import com.nexora.pos.core.datastore.AccentTheme
import com.nexora.pos.core.datastore.CurrencyDisplayStyle
import com.nexora.pos.core.datastore.DateDisplayFormat
import com.nexora.pos.core.datastore.PrinterRenderMode
import com.nexora.pos.core.datastore.ThemeMode
import com.nexora.pos.core.datastore.TimeDisplayFormat
import com.nexora.pos.core.localization.LocalNexoraStrings
import com.nexora.pos.core.localization.ProvideNexoraLocale
import com.nexora.pos.core.printer.PairedPrinterDevice
import com.nexora.pos.core.printer.PrinterConnectionState
import com.nexora.pos.core.theme.NexoraTheme

/**
 * Complete Phase 8 Settings screen built with Material 3 (White & Gold / Black & Gold).
 * Every control is functional and backed by SettingsStore DataStore persistence.
 */
@Composable
fun NexoraSettingsScreen(
    state: SettingsUiState,
    onSetLanguage: (String) -> Unit,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSetAccentTheme: (AccentTheme) -> Unit,
    onSetCustomColors: (Long?, Long?, Long?) -> Unit,
    onResetCustomColors: () -> Unit,
    onSetCurrencyStyle: (CurrencyDisplayStyle) -> Unit,
    onSetDateTimeFormats: (DateDisplayFormat, TimeDisplayFormat) -> Unit,
    onSaveProfile: (name: String, description: String, phone: String, address: String, footer: String) -> Unit,
    onSetReceiptLanguage: (String) -> Unit,
    onSavePrinter: (name: String, mac: String, widthMm: Int, renderMode: PrinterRenderMode, density: Int, autoPrint: Boolean) -> Unit,
    onOpenPrinterPicker: () -> Unit,
    onDismissPrinterPicker: () -> Unit,
    onSelectPrinterDevice: (PairedPrinterDevice) -> Unit,
    onDisconnectPrinter: () -> Unit,
    onTestPrint: () -> Unit,
    onSetSoundEnabled: (Boolean) -> Unit,
    onSaveTaxPolicy: (enabled: Boolean, ratePercent: String, inclusive: Boolean) -> Unit,
    onDismissFeedback: () -> Unit,
    previewEpochMs: Long = 1_735_000_000_000L,
    versionName: String = BuildConfig.VERSION_NAME,
    versionCode: Int = BuildConfig.VERSION_CODE,
    modifier: Modifier = Modifier
) {
    val settings = state.settings
    NexoraTheme(settings = settings) {
        ProvideNexoraLocale(languageTag = settings.languageTag) {
            val s = LocalNexoraStrings.current

            var shopName by remember(settings.businessName) { mutableStateOf(settings.businessName) }
            var shopDesc by remember(settings.businessDescription) { mutableStateOf(settings.businessDescription) }
            var shopPhone by remember(settings.businessPhone) { mutableStateOf(settings.businessPhone) }
            var shopAddress by remember(settings.businessAddress) { mutableStateOf(settings.businessAddress) }
            var receiptFooter by remember(settings.receiptFooter) { mutableStateOf(settings.receiptFooter) }

            var paperWidthMm by remember(settings.printerPaperWidthMm) { mutableIntStateOf(settings.printerPaperWidthMm) }
            var renderMode by remember(settings.printerRenderMode) { mutableStateOf(settings.printerRenderMode) }
            var density by remember(settings.printerDensity) { mutableIntStateOf(settings.printerDensity) }
            var autoPrint by remember(settings.autoPrintAfterSale) { mutableStateOf(settings.autoPrintAfterSale) }

            var taxEnabled by remember(settings.taxEnabled) { mutableStateOf(settings.taxEnabled) }
            var taxRateText by remember(settings.taxRateBps) {
                mutableStateOf(SettingsViewModel.formatBpsToPercent(settings.taxRateBps))
            }
            var taxInclusive by remember(settings.taxInclusive) { mutableStateOf(settings.taxInclusive) }

            Surface(
                modifier = modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 840.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                        .testTag("settings_list"),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Text(
                            text = s.settingsScreenTitle,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                    }

                    state.feedback?.let { fb ->
                        item {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (fb.isError) {
                                    MaterialTheme.colorScheme.errorContainer
                                } else {
                                    MaterialTheme.colorScheme.primaryContainer
                                },
                                modifier = Modifier.fillMaxWidth().testTag("settings_feedback_banner")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = fb.message,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = if (fb.isError) {
                                            MaterialTheme.colorScheme.onErrorContainer
                                        } else {
                                            MaterialTheme.colorScheme.onPrimaryContainer
                                        },
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = onDismissFeedback,
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(s.actionClose)
                                    }
                                }
                            }
                        }
                    }

                    // 1. Language
                    item {
                        SettingsSectionCard(title = s.settingsLanguageTitle, icon = Icons.Outlined.Language) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = settings.languageTag == "my",
                                    onClick = { onSetLanguage("my") },
                                    label = { Text(s.settingsLanguageBurmese) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_lang_my")
                                )
                                FilterChip(
                                    selected = settings.languageTag == "en",
                                    onClick = { onSetLanguage("en") },
                                    label = { Text(s.settingsLanguageEnglish) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_lang_en")
                                )
                            }
                            Text(
                                text = s.settingsLanguageNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // 2. Shop Profile
                    item {
                        SettingsSectionCard(title = s.settingsShopProfileTitle, icon = Icons.Outlined.Storefront) {
                            OutlinedTextField(
                                value = shopName,
                                onValueChange = { shopName = it },
                                label = { Text(s.settingsBusinessName) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("settings_business_name")
                            )
                            OutlinedTextField(
                                value = shopDesc,
                                onValueChange = { shopDesc = it },
                                label = { Text(s.settingsBusinessDesc) },
                                maxLines = 3,
                                modifier = Modifier.fillMaxWidth().testTag("settings_business_desc")
                            )
                            OutlinedTextField(
                                value = shopPhone,
                                onValueChange = { shopPhone = it },
                                label = { Text(s.settingsPhone) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("settings_business_phone")
                            )
                            OutlinedTextField(
                                value = shopAddress,
                                onValueChange = { shopAddress = it },
                                label = { Text(s.settingsAddress) },
                                maxLines = 2,
                                modifier = Modifier.fillMaxWidth().testTag("settings_business_address")
                            )
                            OutlinedTextField(
                                value = receiptFooter,
                                onValueChange = { receiptFooter = it },
                                label = { Text(s.settingsReceiptFooter) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("settings_receipt_footer")
                            )
                            Button(
                                onClick = { onSaveProfile(shopName, shopDesc, shopPhone, shopAddress, receiptFooter) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings_save_profile")
                            ) {
                                Text(s.settingsSaveProfile)
                            }
                        }
                    }

                    // 3. Currency & Date/Time Display
                    item {
                        SettingsSectionCard(title = s.settingsDisplayFormatTitle, icon = Icons.Outlined.AttachMoney) {
                            Text(s.settingsCurrencyLabel, style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = settings.currencyDisplayStyle == CurrencyDisplayStyle.SYMBOL_KS,
                                    onClick = { onSetCurrencyStyle(CurrencyDisplayStyle.SYMBOL_KS) },
                                    label = { Text(s.settingsCurrencyKs) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_currency_ks")
                                )
                                FilterChip(
                                    selected = settings.currencyDisplayStyle == CurrencyDisplayStyle.CODE_MMK,
                                    onClick = { onSetCurrencyStyle(CurrencyDisplayStyle.CODE_MMK) },
                                    label = { Text(s.settingsCurrencyMmk) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_currency_mmk")
                                )
                            }
                            Text(
                                text = s.settingsCurrencyImmutableNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )

                            Text(s.settingsDateFormatLabel, style = MaterialTheme.typography.labelLarge)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                DateDisplayFormat.entries.forEach { fmt ->
                                    FilterChip(
                                        selected = settings.dateDisplayFormat == fmt,
                                        onClick = { onSetDateTimeFormats(fmt, settings.timeDisplayFormat) },
                                        label = { Text(fmt.pattern) },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("settings_date_${fmt.name}")
                                    )
                                }
                            }

                            Text(s.settingsTimeFormatLabel, style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = settings.timeDisplayFormat == TimeDisplayFormat.HOUR_24,
                                    onClick = { onSetDateTimeFormats(settings.dateDisplayFormat, TimeDisplayFormat.HOUR_24) },
                                    label = { Text(s.settingsTime24h) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_time_24h")
                                )
                                FilterChip(
                                    selected = settings.timeDisplayFormat == TimeDisplayFormat.HOUR_12,
                                    onClick = { onSetDateTimeFormats(settings.dateDisplayFormat, TimeDisplayFormat.HOUR_12) },
                                    label = { Text(s.settingsTime12h) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_time_12h")
                                )
                            }

                            val sampleFormatted = ReceiptTimeFormatter.formatYangon(
                                epochMs = previewEpochMs,
                                dateFormat = settings.dateDisplayFormat,
                                timeFormat = settings.timeDisplayFormat
                            )
                            Text(
                                text = "${s.settingsTimezoneBadge}\n${s.settingsPreviewLabel}: $sampleFormatted • ${s.formatMoney(125_000L, settings.currencyDisplayStyle)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    // 4. Theme & Custom Colors
                    item {
                        SettingsSectionCard(title = s.settingsThemeTitle, icon = Icons.Outlined.Palette) {
                            Text(s.settingsThemeModeLabel, style = MaterialTheme.typography.labelLarge)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf(
                                    ThemeMode.SYSTEM to s.settingsThemeSystem,
                                    ThemeMode.LIGHT to s.settingsThemeLight,
                                    ThemeMode.DARK to s.settingsThemeDark
                                ).forEach { (mode, label) ->
                                    FilterChip(
                                        selected = settings.themeMode == mode,
                                        onClick = { onSetThemeMode(mode) },
                                        label = { Text(label) },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("settings_theme_${mode.name}")
                                    )
                                }
                            }

                            Text(s.settingsAccentPresetLabel, style = MaterialTheme.typography.labelLarge)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf(
                                    AccentTheme.GOLD to s.accentGold,
                                    AccentTheme.SAPPHIRE to s.accentSapphire,
                                    AccentTheme.EMERALD to s.accentEmerald,
                                    AccentTheme.COPPER to s.accentCopper,
                                    AccentTheme.GRAPHITE to s.accentGraphite
                                ).forEach { (preset, label) ->
                                    FilterChip(
                                        selected = settings.accentTheme == preset &&
                                            settings.customPrimaryColorArgb == null &&
                                            settings.customSecondaryColorArgb == null &&
                                            settings.customAccentColorArgb == null,
                                        onClick = { onSetAccentTheme(preset) },
                                        label = { Text(label) },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("settings_accent_${preset.name}")
                                    )
                                }
                            }

                            Text(s.settingsCustomColorsLabel, style = MaterialTheme.typography.labelLarge)
                            ColorSwatchRow(
                                label = s.settingsCustomPrimary,
                                selectedArgb = settings.customPrimaryColorArgb,
                                tagPrefix = "color_primary"
                            ) { argb ->
                                onSetCustomColors(argb, settings.customSecondaryColorArgb, settings.customAccentColorArgb)
                            }
                            ColorSwatchRow(
                                label = s.settingsCustomSecondary,
                                selectedArgb = settings.customSecondaryColorArgb,
                                tagPrefix = "color_secondary"
                            ) { argb ->
                                onSetCustomColors(settings.customPrimaryColorArgb, argb, settings.customAccentColorArgb)
                            }
                            ColorSwatchRow(
                                label = s.settingsCustomAccent,
                                selectedArgb = settings.customAccentColorArgb,
                                tagPrefix = "color_accent"
                            ) { argb ->
                                onSetCustomColors(settings.customPrimaryColorArgb, settings.customSecondaryColorArgb, argb)
                            }
                            OutlinedButton(
                                onClick = onResetCustomColors,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings_reset_colors")
                            ) {
                                Text(s.settingsCustomReset)
                            }
                        }
                    }

                    // 5. Receipt & Printer Settings (Phase 7 integration)
                    item {
                        SettingsSectionCard(title = s.settingsPrinterTitle, icon = Icons.Outlined.Print) {
                            Text(s.settingsReceiptLangLabel, style = MaterialTheme.typography.labelLarge)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf(
                                    "app" to s.settingsReceiptLangApp,
                                    "my" to s.settingsLanguageBurmese,
                                    "en" to s.settingsLanguageEnglish
                                ).forEach { (code, label) ->
                                    FilterChip(
                                        selected = settings.receiptLanguage == code,
                                        onClick = { onSetReceiptLanguage(code) },
                                        label = { Text(label) },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("settings_receipt_lang_$code")
                                    )
                                }
                            }

                            val statusLabel = when (state.printerState) {
                                PrinterConnectionState.CONNECTED -> s.settingsPrinterStatusConnected
                                PrinterConnectionState.CONNECTING -> s.settingsPrinterStatusConnecting
                                PrinterConnectionState.DISCONNECTED -> s.settingsPrinterStatusDisconnected
                                PrinterConnectionState.ERROR -> s.settingsPrinterStatusError
                            }
                            val printerLabel = if (settings.printerName.isBlank()) {
                                s.settingsPrinterNone
                            } else {
                                "${s.settingsPrinterSelected}: ${settings.printerName} (${settings.printerMac})"
                            }
                            Text("$printerLabel\n$statusLabel", style = MaterialTheme.typography.bodySmall)

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(
                                    onClick = onOpenPrinterPicker,
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("settings_printer_pick")
                                ) {
                                    Text(s.settingsPrinterSelectButton)
                                }
                                if (state.printerState == PrinterConnectionState.CONNECTED) {
                                    OutlinedButton(
                                        onClick = onDisconnectPrinter,
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("settings_printer_disconnect")
                                    ) {
                                        Text(s.actionDisconnect)
                                    }
                                }
                            }

                            Text(s.settingsPrinterPaperWidth, style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = paperWidthMm == 58,
                                    onClick = { paperWidthMm = 58 },
                                    label = { Text(s.settingsPrinterWidth58) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_paper_58")
                                )
                                FilterChip(
                                    selected = paperWidthMm == 80,
                                    onClick = { paperWidthMm = 80 },
                                    label = { Text(s.settingsPrinterWidth80) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_paper_80")
                                )
                            }

                            Text(s.settingsPrinterRenderMode, style = MaterialTheme.typography.labelLarge)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                FilterChip(
                                    selected = renderMode == PrinterRenderMode.RASTER_BITMAP,
                                    onClick = { renderMode = PrinterRenderMode.RASTER_BITMAP },
                                    label = { Text(s.settingsPrinterRenderRaster) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_render_raster")
                                )
                                FilterChip(
                                    selected = renderMode == PrinterRenderMode.TEXT_ESC_POS,
                                    onClick = { renderMode = PrinterRenderMode.TEXT_ESC_POS },
                                    label = { Text(s.settingsPrinterRenderText) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_render_text")
                                )
                            }

                            Text("${s.settingsPrinterDensity}: $density / 5", style = MaterialTheme.typography.labelLarge)
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                (1..5).forEach { lvl ->
                                    FilterChip(
                                        selected = density == lvl,
                                        onClick = { density = lvl },
                                        label = { Text(lvl.toString()) },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("settings_density_$lvl")
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(s.settingsPrinterAutoPrint, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Switch(
                                    checked = autoPrint,
                                    onCheckedChange = { autoPrint = it },
                                    modifier = Modifier.testTag("settings_auto_print")
                                )
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = {
                                        onSavePrinter(
                                            settings.printerName,
                                            settings.printerMac,
                                            paperWidthMm,
                                            renderMode,
                                            density,
                                            autoPrint
                                        )
                                    },
                                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("settings_save_printer")
                                ) {
                                    Text(s.settingsPrinterSaveButton)
                                }
                                OutlinedButton(
                                    onClick = onTestPrint,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("settings_test_print")
                                ) {
                                    Text(s.actionTestPrint)
                                }
                            }
                        }
                    }

                    // 6. Store Rules & Tax
                    item {
                        SettingsSectionCard(title = s.settingsStoreRulesTitle, icon = Icons.Outlined.Tune) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(s.settingsSoundEnabled, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Switch(
                                    checked = settings.soundEnabled,
                                    onCheckedChange = onSetSoundEnabled,
                                    modifier = Modifier.testTag("settings_sound_switch")
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(s.settingsTaxEnabled, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                Switch(
                                    checked = taxEnabled,
                                    onCheckedChange = { taxEnabled = it },
                                    modifier = Modifier.testTag("settings_tax_switch")
                                )
                            }
                            if (taxEnabled) {
                                OutlinedTextField(
                                    value = taxRateText,
                                    onValueChange = { taxRateText = it },
                                    label = { Text(s.settingsTaxRatePercent) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().testTag("settings_tax_rate_input")
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(s.settingsTaxInclusive, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                                    Switch(
                                        checked = taxInclusive,
                                        onCheckedChange = { taxInclusive = it },
                                        modifier = Modifier.testTag("settings_tax_inclusive_switch")
                                    )
                                }
                            }
                            Button(
                                onClick = { onSaveTaxPolicy(taxEnabled, taxRateText, taxInclusive) },
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("settings_save_tax")
                            ) {
                                Text(s.settingsTaxSaveButton)
                            }
                        }
                    }

                    // 7. App Info & Version
                    item {
                        SettingsSectionCard(title = s.settingsAboutTitle, icon = Icons.Outlined.Info) {
                            Text(
                                text = "${s.appTitle} — ${s.settingsAboutVersion} $versionName ($versionCode)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = s.settingsAboutOfflineBadge,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = s.settingsAboutSafetyNote,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    item { Spacer(modifier = Modifier.height(16.dp)) }
                }
            }

            if (state.showPrinterPicker) {
                PairedPrinterPickerDialog(
                    devices = state.pairedDevices,
                    selectedMac = settings.printerMac,
                    onSelectDevice = onSelectPrinterDevice,
                    onDismiss = onDismissPrinterPicker
                )
            }
        }
    }
}
