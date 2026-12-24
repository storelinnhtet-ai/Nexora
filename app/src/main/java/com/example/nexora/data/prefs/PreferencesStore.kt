package com.example.nexora.data.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.nexoraDataStore by preferencesDataStore(name = "nexora_preferences")

enum class ThemeMode { SYSTEM, LIGHT, DARK }

enum class AccentPreset(val key: String) {
    GOLD("GOLD"),
    SAPPHIRE("SAPPHIRE"),
    EMERALD("EMERALD"),
    COPPER("COPPER"),
    GRAPHITE("GRAPHITE");

    companion object {
        fun fromKey(key: String?): AccentPreset = entries.firstOrNull { it.key == key } ?: GOLD
    }
}

data class AppPreferences(
    val languageTag: String = "my", // Primary language: Burmese
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accentPreset: AccentPreset = AccentPreset.GOLD,
    val soundEnabled: Boolean = true,
    val businessName: String = "လင်းထက်စတိုး",
    val businessDescription: String = "အိမ်သုံးပလတ်စတစ်နှင့် မီးဖိုချောင်သုံးပစ္စည်းအမျိုးမျိုး လက်လီလက်ကား ရောင်းဝယ်ရေး။",
    val businessPhone: String = "",
    val businessAddress: String = "",
    val receiptFooter: String = "ကျေးဇူးတင်ပါသည်။ နောက်တစ်ကြိမ် ထပ်မံကြွရောက်ပါရန် ဖိတ်ခေါ်အပ်ပါသည်။",
    val taxEnabled: Boolean = false,
    val taxRateBps: Long = 0L, // 500 = 5.00%
    val taxInclusive: Boolean = false,
    val defaultPriceTier: String = "RETAIL",
    val printerName: String = "",
    val printerAddress: String = "",
    val printerPaperWidthMm: Int = 58,
    val autoPrintReceipt: Boolean = false,
    val onboardingCompleted: Boolean = false,
    val lastBackupEpochMs: Long = 0L,
    val lastIntegrityCheckEpochMs: Long = 0L
)

class PreferencesStore(private val context: Context) {

    private object Keys {
        val LANGUAGE = stringPreferencesKey("language_tag")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val ACCENT_PRESET = stringPreferencesKey("accent_preset")
        val SOUND_ENABLED = booleanPreferencesKey("sound_enabled")
        val BUSINESS_NAME = stringPreferencesKey("business_name")
        val BUSINESS_DESC = stringPreferencesKey("business_description")
        val BUSINESS_PHONE = stringPreferencesKey("business_phone")
        val BUSINESS_ADDRESS = stringPreferencesKey("business_address")
        val RECEIPT_FOOTER = stringPreferencesKey("receipt_footer")
        val TAX_ENABLED = booleanPreferencesKey("tax_enabled")
        val TAX_RATE_BPS = longPreferencesKey("tax_rate_bps")
        val TAX_INCLUSIVE = booleanPreferencesKey("tax_inclusive")
        val DEFAULT_PRICE_TIER = stringPreferencesKey("default_price_tier")
        val PRINTER_NAME = stringPreferencesKey("printer_name")
        val PRINTER_ADDRESS = stringPreferencesKey("printer_address")
        val PRINTER_WIDTH = intPreferencesKey("printer_paper_width_mm")
        val AUTO_PRINT = booleanPreferencesKey("auto_print_receipt")
        val ONBOARDING_DONE = booleanPreferencesKey("onboarding_completed")
        val LAST_BACKUP = longPreferencesKey("last_backup_epoch_ms")
        val LAST_INTEGRITY = longPreferencesKey("last_integrity_check_epoch_ms")
    }

    val preferencesFlow: Flow<AppPreferences> = context.nexoraDataStore.data.map { prefs ->
        AppPreferences(
            languageTag = prefs[Keys.LANGUAGE] ?: "my",
            themeMode = runCatching { ThemeMode.valueOf(prefs[Keys.THEME_MODE] ?: "SYSTEM") }
                .getOrDefault(ThemeMode.SYSTEM),
            accentPreset = AccentPreset.fromKey(prefs[Keys.ACCENT_PRESET]),
            soundEnabled = prefs[Keys.SOUND_ENABLED] ?: true,
            businessName = prefs[Keys.BUSINESS_NAME] ?: "လင်းထက်စတိုး",
            businessDescription = prefs[Keys.BUSINESS_DESC]
                ?: "အိမ်သုံးပလတ်စတစ်နှင့် မီးဖိုချောင်သုံးပစ္စည်းအမျိုးမျိုး လက်လီလက်ကား ရောင်းဝယ်ရေး။",
            businessPhone = prefs[Keys.BUSINESS_PHONE] ?: "",
            businessAddress = prefs[Keys.BUSINESS_ADDRESS] ?: "",
            receiptFooter = prefs[Keys.RECEIPT_FOOTER]
                ?: "ကျေးဇူးတင်ပါသည်။ နောက်တစ်ကြိမ် ထပ်မံကြွရောက်ပါရန် ဖိတ်ခေါ်အပ်ပါသည်။",
            taxEnabled = prefs[Keys.TAX_ENABLED] ?: false,
            taxRateBps = prefs[Keys.TAX_RATE_BPS] ?: 0L,
            taxInclusive = prefs[Keys.TAX_INCLUSIVE] ?: false,
            defaultPriceTier = prefs[Keys.DEFAULT_PRICE_TIER] ?: "RETAIL",
            printerName = prefs[Keys.PRINTER_NAME] ?: "",
            printerAddress = prefs[Keys.PRINTER_ADDRESS] ?: "",
            printerPaperWidthMm = prefs[Keys.PRINTER_WIDTH] ?: 58,
            autoPrintReceipt = prefs[Keys.AUTO_PRINT] ?: false,
            onboardingCompleted = prefs[Keys.ONBOARDING_DONE] ?: false,
            lastBackupEpochMs = prefs[Keys.LAST_BACKUP] ?: 0L,
            lastIntegrityCheckEpochMs = prefs[Keys.LAST_INTEGRITY] ?: 0L
        )
    }

    suspend fun setLanguage(tag: String) {
        context.nexoraDataStore.edit { it[Keys.LANGUAGE] = if (tag == "en") "en" else "my" }
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.nexoraDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setAccentPreset(preset: AccentPreset) {
        context.nexoraDataStore.edit { it[Keys.ACCENT_PRESET] = preset.key }
    }

    suspend fun setSoundEnabled(enabled: Boolean) {
        context.nexoraDataStore.edit { it[Keys.SOUND_ENABLED] = enabled }
    }

    suspend fun setDefaultPriceTier(tier: String) {
        context.nexoraDataStore.edit { it[Keys.DEFAULT_PRICE_TIER] = tier }
    }

    suspend fun updateBusinessProfile(
        name: String,
        description: String,
        phone: String,
        address: String,
        footer: String
    ) {
        context.nexoraDataStore.edit {
            it[Keys.BUSINESS_NAME] = name.trim()
            it[Keys.BUSINESS_DESC] = description.trim()
            it[Keys.BUSINESS_PHONE] = phone.trim()
            it[Keys.BUSINESS_ADDRESS] = address.trim()
            it[Keys.RECEIPT_FOOTER] = footer.trim()
        }
    }

    suspend fun updateTaxSettings(enabled: Boolean, rateBps: Long, inclusive: Boolean) {
        context.nexoraDataStore.edit {
            it[Keys.TAX_ENABLED] = enabled
            it[Keys.TAX_RATE_BPS] = rateBps.coerceIn(0L, 10_000L)
            it[Keys.TAX_INCLUSIVE] = inclusive
        }
    }

    suspend fun updatePrinterSettings(
        name: String,
        address: String,
        paperWidthMm: Int,
        autoPrint: Boolean
    ) {
        context.nexoraDataStore.edit {
            it[Keys.PRINTER_NAME] = name
            it[Keys.PRINTER_ADDRESS] = address
            it[Keys.PRINTER_WIDTH] = if (paperWidthMm == 80) 80 else 58
            it[Keys.AUTO_PRINT] = autoPrint
        }
    }

    suspend fun markOnboardingCompleted() {
        context.nexoraDataStore.edit { it[Keys.ONBOARDING_DONE] = true }
    }

    suspend fun setLastBackupTimestamp(epochMs: Long) {
        context.nexoraDataStore.edit { it[Keys.LAST_BACKUP] = epochMs }
    }

    suspend fun setLastIntegrityCheckTimestamp(epochMs: Long) {
        context.nexoraDataStore.edit { it[Keys.LAST_INTEGRITY] = epochMs }
    }
}
