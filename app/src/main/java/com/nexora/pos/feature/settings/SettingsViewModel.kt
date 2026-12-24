package com.nexora.pos.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.datastore.AccentTheme
import com.nexora.pos.core.datastore.CurrencyDisplayStyle
import com.nexora.pos.core.datastore.DateDisplayFormat
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.datastore.PrinterRenderMode
import com.nexora.pos.core.datastore.SettingsStore
import com.nexora.pos.core.datastore.ThemeMode
import com.nexora.pos.core.datastore.TimeDisplayFormat
import com.nexora.pos.core.localization.NexoraStrings
import com.nexora.pos.core.printer.PairedPrinterDevice
import com.nexora.pos.core.printer.PrinterConnectionState
import com.nexora.pos.core.printer.ThermalPrinterClient
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class SettingsFeedback(
    val message: String,
    val isError: Boolean = false
)

data class SettingsUiState(
    val settings: NexoraSettings = NexoraSettings(),
    val printerState: PrinterConnectionState = PrinterConnectionState.DISCONNECTED,
    val connectedDevice: PairedPrinterDevice? = null,
    val pairedDevices: List<PairedPrinterDevice> = emptyList(),
    val showPrinterPicker: Boolean = false,
    val feedback: SettingsFeedback? = null,
    val profileError: NexoraError? = null
)

class SettingsViewModel(
    private val settingsStore: SettingsStore,
    private val printerClient: ThermalPrinterClient
) : ViewModel() {

    private val localOverlay = MutableStateFlow(LocalOverlay())

    private data class LocalOverlay(
        val pairedDevices: List<PairedPrinterDevice> = emptyList(),
        val showPrinterPicker: Boolean = false,
        val feedback: SettingsFeedback? = null,
        val profileError: NexoraError? = null
    )

    val uiState: StateFlow<SettingsUiState> = combine(
        settingsStore.settingsFlow,
        printerClient.connectionState,
        printerClient.connectedDevice,
        localOverlay
    ) { settings, prnState, connected, overlay ->
        SettingsUiState(
            settings = settings,
            printerState = prnState,
            connectedDevice = connected,
            pairedDevices = overlay.pairedDevices,
            showPrinterPicker = overlay.showPrinterPicker,
            feedback = overlay.feedback,
            profileError = overlay.profileError
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = SettingsUiState()
    )

    private suspend fun currentStrings(): NexoraStrings =
        NexoraStrings.forLanguage(settingsStore.settingsFlow.first().languageTag)

    fun clearFeedback() {
        localOverlay.value = localOverlay.value.copy(feedback = null, profileError = null)
    }

    fun setLanguage(tag: String) {
        viewModelScope.launch {
            settingsStore.setLanguage(tag)
            val s = NexoraStrings.forLanguage(tag)
            localOverlay.value = localOverlay.value.copy(feedback = SettingsFeedback(s.settingsSaved))
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            val current = settingsStore.settingsFlow.first()
            settingsStore.setTheme(mode = mode, accent = current.accentTheme)
        }
    }

    fun setAccentTheme(accent: AccentTheme) {
        viewModelScope.launch {
            val current = settingsStore.settingsFlow.first()
            settingsStore.setTheme(mode = current.themeMode, accent = accent)
            settingsStore.clearCustomColors()
        }
    }

    fun setCustomColors(primaryArgb: Long?, secondaryArgb: Long?, accentArgb: Long?) {
        viewModelScope.launch {
            settingsStore.setCustomColors(primaryArgb, secondaryArgb, accentArgb)
            val s = currentStrings()
            localOverlay.value = localOverlay.value.copy(feedback = SettingsFeedback(s.settingsSaved))
        }
    }

    fun resetCustomColors() {
        viewModelScope.launch {
            settingsStore.clearCustomColors()
            val s = currentStrings()
            localOverlay.value = localOverlay.value.copy(feedback = SettingsFeedback(s.settingsSaved))
        }
    }

    fun setCurrencyStyle(style: CurrencyDisplayStyle) {
        viewModelScope.launch {
            settingsStore.setCurrencyDisplayStyle(style)
        }
    }

    fun setDateTimeFormats(dateFormat: DateDisplayFormat, timeFormat: TimeDisplayFormat) {
        viewModelScope.launch {
            settingsStore.setDateTimeFormats(dateFormat, timeFormat)
        }
    }

    fun setReceiptLanguage(lang: String) {
        viewModelScope.launch {
            settingsStore.setReceiptLanguage(lang)
        }
    }

    fun setSoundEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsStore.setSoundEnabled(enabled)
        }
    }

    fun saveShopProfile(
        name: String,
        description: String,
        phone: String,
        address: String,
        footer: String
    ) {
        viewModelScope.launch {
            val strings = currentStrings()
            when (val res = settingsStore.updateBusinessProfile(name, description, phone, address, footer)) {
                is NexoraResult.Success -> {
                    localOverlay.value = localOverlay.value.copy(
                        feedback = SettingsFeedback(strings.settingsSaved),
                        profileError = null
                    )
                }
                is NexoraResult.Failure -> {
                    localOverlay.value = localOverlay.value.copy(
                        feedback = SettingsFeedback(strings.validationMessage(res.error), isError = true),
                        profileError = res.error
                    )
                }
            }
        }
    }

    fun saveTaxPolicy(enabled: Boolean, ratePercentInput: String, inclusive: Boolean) {
        viewModelScope.launch {
            val strings = currentStrings()
            val parsedBps = parsePercentToBps(ratePercentInput)
            if (enabled && parsedBps == null) {
                localOverlay.value = localOverlay.value.copy(
                    feedback = SettingsFeedback(strings.settingsTaxInvalid, isError = true)
                )
                return@launch
            }
            settingsStore.setTaxPolicy(
                enabled = enabled,
                rateBps = if (enabled) (parsedBps ?: 0L) else (parsedBps ?: 0L),
                inclusive = inclusive
            )
            localOverlay.value = localOverlay.value.copy(feedback = SettingsFeedback(strings.settingsTaxSaved))
        }
    }

    fun savePrinterSettings(
        name: String,
        mac: String,
        paperWidthMm: Int,
        renderMode: PrinterRenderMode,
        density: Int,
        autoPrint: Boolean
    ) {
        viewModelScope.launch {
            settingsStore.setPrinter(
                name = name,
                mac = mac,
                paperWidthMm = paperWidthMm,
                autoPrint = autoPrint,
                renderMode = renderMode,
                density = density
            )
            val s = currentStrings()
            localOverlay.value = localOverlay.value.copy(feedback = SettingsFeedback(s.settingsSaved))
        }
    }

    fun openPrinterPicker() {
        viewModelScope.launch {
            val s = currentStrings()
            when (val res = printerClient.listPairedDevices()) {
                is NexoraResult.Success -> {
                    localOverlay.value = localOverlay.value.copy(
                        pairedDevices = res.value,
                        showPrinterPicker = true
                    )
                }
                is NexoraResult.Failure -> {
                    localOverlay.value = localOverlay.value.copy(
                        feedback = SettingsFeedback(s.validationMessage(res.error), isError = true),
                        showPrinterPicker = false
                    )
                }
            }
        }
    }

    fun dismissPrinterPicker() {
        localOverlay.value = localOverlay.value.copy(showPrinterPicker = false)
    }

    fun selectAndConnectPrinter(device: PairedPrinterDevice) {
        viewModelScope.launch {
            val current = settingsStore.settingsFlow.first()
            settingsStore.setPrinter(
                name = device.name,
                mac = device.macAddress,
                paperWidthMm = current.printerPaperWidthMm,
                autoPrint = current.autoPrintAfterSale,
                renderMode = current.printerRenderMode,
                density = current.printerDensity
            )
            localOverlay.value = localOverlay.value.copy(showPrinterPicker = false)
            val s = NexoraStrings.forLanguage(current.languageTag)
            when (val res = printerClient.connect(device)) {
                is NexoraResult.Success -> {
                    localOverlay.value = localOverlay.value.copy(
                        feedback = SettingsFeedback(s.settingsPrinterStatusConnected)
                    )
                }
                is NexoraResult.Failure -> {
                    localOverlay.value = localOverlay.value.copy(
                        feedback = SettingsFeedback(s.validationMessage(res.error), isError = true)
                    )
                }
            }
        }
    }

    fun disconnectPrinter() {
        viewModelScope.launch {
            printerClient.disconnect()
            val s = currentStrings()
            localOverlay.value = localOverlay.value.copy(
                feedback = SettingsFeedback(s.settingsPrinterStatusDisconnected)
            )
        }
    }

    fun testPrint() {
        viewModelScope.launch {
            val current = settingsStore.settingsFlow.first()
            val s = NexoraStrings.forLanguage(current.languageTag)
            val useBurmese = when (current.receiptLanguage) {
                "en" -> false
                "my" -> true
                else -> s.isBurmese
            }
            when (val res = printerClient.printTestPage(current, isBurmese = useBurmese)) {
                is NexoraResult.Success -> {
                    localOverlay.value = localOverlay.value.copy(
                        feedback = SettingsFeedback(s.settingsPrinterTestOk)
                    )
                }
                is NexoraResult.Failure -> {
                    localOverlay.value = localOverlay.value.copy(
                        feedback = SettingsFeedback(s.validationMessage(res.error), isError = true)
                    )
                }
            }
        }
    }

    companion object {
        /**
         * Exact integer parser converting percentage strings like "5", "5.5", or "7.25"
         * into basis points (500, 550, 725) with zero Float/Double math.
         */
        fun parsePercentToBps(raw: String): Long? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return 0L
            if (trimmed.startsWith("-")) return null
            val parts = trimmed.split('.')
            if (parts.size > 2) return null
            val whole = parts[0].toLongOrNull() ?: return null
            if (whole !in 0L..100L) return null
            val fracBps = if (parts.size == 2) {
                val frac = parts[1]
                if (frac.isEmpty() || !frac.all(Char::isDigit) || frac.length > 2) return null
                frac.padEnd(2, '0').toLong()
            } else 0L
            val total = whole * 100L + fracBps
            return if (total in 0L..10_000L) total else null
        }

        fun formatBpsToPercent(bps: Long): String {
            val clamped = bps.coerceIn(0L, 10_000L)
            val whole = clamped / 100L
            val frac = clamped % 100L
            return if (frac == 0L) whole.toString()
            else "$whole.${frac.toString().padStart(2, '0').trimEnd('0')}"
        }
    }
}
