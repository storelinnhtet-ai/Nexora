package com.nexora.pos.core.datastore

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nexora.pos.core.common.NexoraError
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.PriceTier
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.nexoraCoreDataStore by preferencesDataStore(name = "nexora_core_settings")

enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class AccentTheme { GOLD, SAPPHIRE, EMERALD, COPPER, GRAPHITE }
enum class PrinterRenderMode { RASTER_BITMAP, TEXT_ESC_POS }
enum class CurrencyDisplayStyle { SYMBOL_KS, CODE_MMK }
enum class DateDisplayFormat(val pattern: String) {
    YMD_ISO("yyyy-MM-dd"),
    DMY_SLASH("dd/MM/yyyy"),
    DMY_DASH("dd-MM-yyyy")
}
enum class TimeDisplayFormat(val pattern: String) {
    HOUR_24("HH:mm"),
    HOUR_12("hh:mm a")
}

data class NexoraSettings(
    val languageTag: String = "my",
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accentTheme: AccentTheme = AccentTheme.GOLD,
    val customPrimaryColorArgb: Long? = null,
    val customSecondaryColorArgb: Long? = null,
    val customAccentColorArgb: Long? = null,
    val currencyDisplayStyle: CurrencyDisplayStyle = CurrencyDisplayStyle.SYMBOL_KS,
    val dateDisplayFormat: DateDisplayFormat = DateDisplayFormat.YMD_ISO,
    val timeDisplayFormat: TimeDisplayFormat = TimeDisplayFormat.HOUR_24,
    val soundEnabled: Boolean = true,
    val defaultPriceTier: PriceTier = PriceTier.RETAIL,
    val costingPolicy: CostingPolicy = CostingPolicy.WAC,
    val allowNegativeStock: Boolean = false,
    val receiptLanguage: String = "app", // "app", "my", "en"
    val taxEnabled: Boolean = false,
    val taxRateBps: Long = 0L,
    val taxInclusive: Boolean = false,
    val businessName: String = DEFAULT_BUSINESS_NAME,
    val businessDescription: String = DEFAULT_BUSINESS_DESC,
    val businessPhone: String = "",
    val businessAddress: String = "",
    val receiptFooter: String = DEFAULT_RECEIPT_FOOTER,
    val printerName: String = "",
    val printerMac: String = "",
    val printerPaperWidthMm: Int = 58,
    val printerRenderMode: PrinterRenderMode = PrinterRenderMode.RASTER_BITMAP,
    val printerDensity: Int = 3,
    val autoPrintAfterSale: Boolean = false,
    val onboardingCompleted: Boolean = false
) {
    companion object {
        const val DEFAULT_BUSINESS_NAME = "လင်းထက်စတိုး"
        const val DEFAULT_BUSINESS_DESC = "အိမ်သုံးပလတ်စတစ်နှင့် မီးဖိုချောင်သုံးပစ္စည်းအမျိုးမျိုး လက်လီလက်ကား ရောင်းဝယ်ရေး။"
        const val DEFAULT_RECEIPT_FOOTER = "ကျေးဇူးတင်ပါသည်။"
    }
}

object ShopProfileValidator {
    const val MAX_NAME_LENGTH = 80
    const val MAX_DESC_LENGTH = 240
    const val MAX_PHONE_LENGTH = 40
    const val MAX_ADDRESS_LENGTH = 200
    const val MAX_FOOTER_LENGTH = 160
    private val PHONE_PATTERN = Regex("^[0-9+()\\-\\s,;]*$")

    fun validate(
        name: String,
        description: String,
        phone: String,
        address: String,
        footer: String
    ): NexoraResult<Unit> {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) {
            return NexoraResult.Failure(NexoraError.ValidationError("business_name", "required"))
        }
        if (cleanName.length > MAX_NAME_LENGTH) {
            return NexoraResult.Failure(NexoraError.ValidationError("business_name", "too_long"))
        }
        if (description.trim().length > MAX_DESC_LENGTH) {
            return NexoraResult.Failure(NexoraError.ValidationError("business_description", "too_long"))
        }
        val cleanPhone = phone.trim()
        if (cleanPhone.length > MAX_PHONE_LENGTH) {
            return NexoraResult.Failure(NexoraError.ValidationError("business_phone", "too_long"))
        }
        if (cleanPhone.isNotEmpty() && !PHONE_PATTERN.matches(cleanPhone)) {
            return NexoraResult.Failure(NexoraError.ValidationError("business_phone", "invalid_chars"))
        }
        if (address.trim().length > MAX_ADDRESS_LENGTH) {
            return NexoraResult.Failure(NexoraError.ValidationError("business_address", "too_long"))
        }
        if (footer.trim().length > MAX_FOOTER_LENGTH) {
            return NexoraResult.Failure(NexoraError.ValidationError("receipt_footer", "too_long"))
        }
        return NexoraResult.Success(Unit)
    }
}

class SettingsStore(private val context: Context) {

    internal object Keys {
        val LANG = stringPreferencesKey("language_tag")
        val THEME = stringPreferencesKey("theme_mode")
        val ACCENT = stringPreferencesKey("accent_theme")
        val CUSTOM_PRIMARY = longPreferencesKey("custom_primary_argb")
        val CUSTOM_SECONDARY = longPreferencesKey("custom_secondary_argb")
        val CUSTOM_ACCENT = longPreferencesKey("custom_accent_argb")
        val CURRENCY_STYLE = stringPreferencesKey("currency_display_style")
        val DATE_FORMAT = stringPreferencesKey("date_display_format")
        val TIME_FORMAT = stringPreferencesKey("time_display_format")
        val SOUND = booleanPreferencesKey("sound_enabled")
        val TIER = stringPreferencesKey("default_price_tier")
        val COSTING = stringPreferencesKey("costing_policy")
        val ALLOW_NEG_STOCK = booleanPreferencesKey("allow_negative_stock")
        val RECEIPT_LANG = stringPreferencesKey("receipt_language")
        val TAX_ON = booleanPreferencesKey("tax_enabled")
        val TAX_BPS = longPreferencesKey("tax_rate_bps")
        val TAX_INCL = booleanPreferencesKey("tax_inclusive")
        val BIZ_NAME = stringPreferencesKey("business_name")
        val BIZ_DESC = stringPreferencesKey("business_desc")
        val BIZ_PHONE = stringPreferencesKey("business_phone")
        val BIZ_ADDR = stringPreferencesKey("business_address")
        val FOOTER = stringPreferencesKey("receipt_footer")
        val PRN_NAME = stringPreferencesKey("printer_name")
        val PRN_MAC = stringPreferencesKey("printer_mac")
        val PRN_WIDTH = intPreferencesKey("printer_width_mm")
        val PRN_RENDER_MODE = stringPreferencesKey("printer_render_mode")
        val PRN_DENSITY = intPreferencesKey("printer_density")
        val AUTO_PRINT = booleanPreferencesKey("auto_print")
        val ONBOARDED = booleanPreferencesKey("onboarding_completed")
    }

    val settingsFlow: Flow<NexoraSettings> = context.nexoraCoreDataStore.data
        .catch { ex ->
            // Recover gracefully from corrupted or unreadable preference files
            if (ex is IOException) emit(emptyPreferences()) else throw ex
        }
        .map { p -> decodeSettings(p) }

    /**
     * Replaces all backup-managed settings in one DataStore transaction.
     *
     * Unlike calling individual setters, a process interruption cannot leave a mixture
     * of old and restored preference values.
     */
    suspend fun restoreSettings(settings: NexoraSettings) {
        context.nexoraCoreDataStore.edit { p ->
            p[Keys.LANG] = sanitizeLanguage(settings.languageTag)
            p[Keys.THEME] = settings.themeMode.name
            p[Keys.ACCENT] = settings.accentTheme.name
            sanitizeOpaqueArgb(settings.customPrimaryColorArgb)?.let { p[Keys.CUSTOM_PRIMARY] = it }
                ?: p.remove(Keys.CUSTOM_PRIMARY)
            sanitizeOpaqueArgb(settings.customSecondaryColorArgb)?.let { p[Keys.CUSTOM_SECONDARY] = it }
                ?: p.remove(Keys.CUSTOM_SECONDARY)
            sanitizeOpaqueArgb(settings.customAccentColorArgb)?.let { p[Keys.CUSTOM_ACCENT] = it }
                ?: p.remove(Keys.CUSTOM_ACCENT)
            p[Keys.CURRENCY_STYLE] = settings.currencyDisplayStyle.name
            p[Keys.DATE_FORMAT] = settings.dateDisplayFormat.name
            p[Keys.TIME_FORMAT] = settings.timeDisplayFormat.name
            p[Keys.SOUND] = settings.soundEnabled
            p[Keys.TIER] = settings.defaultPriceTier.name
            p[Keys.COSTING] = settings.costingPolicy.name
            p[Keys.ALLOW_NEG_STOCK] = settings.allowNegativeStock
            p[Keys.RECEIPT_LANG] = sanitizeReceiptLanguage(settings.receiptLanguage)
            p[Keys.TAX_ON] = settings.taxEnabled
            p[Keys.TAX_BPS] = sanitizeTaxRateBps(settings.taxRateBps)
            p[Keys.TAX_INCL] = settings.taxInclusive
            p[Keys.BIZ_NAME] = settings.businessName.trim().take(ShopProfileValidator.MAX_NAME_LENGTH)
                .ifEmpty { NexoraSettings.DEFAULT_BUSINESS_NAME }
            p[Keys.BIZ_DESC] = settings.businessDescription.trim().take(ShopProfileValidator.MAX_DESC_LENGTH)
            p[Keys.BIZ_PHONE] = settings.businessPhone.trim().take(ShopProfileValidator.MAX_PHONE_LENGTH)
            p[Keys.BIZ_ADDR] = settings.businessAddress.trim().take(ShopProfileValidator.MAX_ADDRESS_LENGTH)
            p[Keys.FOOTER] = settings.receiptFooter.trim().take(ShopProfileValidator.MAX_FOOTER_LENGTH)
            p[Keys.PRN_NAME] = settings.printerName.trim()
            p[Keys.PRN_MAC] = settings.printerMac.trim()
            p[Keys.PRN_WIDTH] = sanitizePaperWidth(settings.printerPaperWidthMm)
            p[Keys.PRN_RENDER_MODE] = settings.printerRenderMode.name
            p[Keys.PRN_DENSITY] = sanitizeDensity(settings.printerDensity)
            p[Keys.AUTO_PRINT] = settings.autoPrintAfterSale
        }
    }

    suspend fun setLanguage(tag: String) {
        val safe = sanitizeLanguage(tag)
        context.nexoraCoreDataStore.edit { it[Keys.LANG] = safe }
    }

    suspend fun setCostingPolicy(policy: CostingPolicy) {
        context.nexoraCoreDataStore.edit { it[Keys.COSTING] = policy.name }
    }

    suspend fun setDefaultPriceTier(tier: PriceTier) {
        context.nexoraCoreDataStore.edit { it[Keys.TIER] = tier.name }
    }

    suspend fun setTheme(mode: ThemeMode, accent: AccentTheme) {
        context.nexoraCoreDataStore.edit {
            it[Keys.THEME] = mode.name
            it[Keys.ACCENT] = accent.name
        }
    }

    suspend fun setCustomColors(
        primaryArgb: Long?,
        secondaryArgb: Long?,
        accentArgb: Long?
    ) {
        context.nexoraCoreDataStore.edit { p ->
            val safeP = sanitizeOpaqueArgb(primaryArgb)
            val safeS = sanitizeOpaqueArgb(secondaryArgb)
            val safeA = sanitizeOpaqueArgb(accentArgb)
            if (safeP != null) p[Keys.CUSTOM_PRIMARY] = safeP else p.remove(Keys.CUSTOM_PRIMARY)
            if (safeS != null) p[Keys.CUSTOM_SECONDARY] = safeS else p.remove(Keys.CUSTOM_SECONDARY)
            if (safeA != null) p[Keys.CUSTOM_ACCENT] = safeA else p.remove(Keys.CUSTOM_ACCENT)
        }
    }

    suspend fun clearCustomColors() {
        setCustomColors(primaryArgb = null, secondaryArgb = null, accentArgb = null)
    }

    suspend fun setCurrencyDisplayStyle(style: CurrencyDisplayStyle) {
        context.nexoraCoreDataStore.edit { it[Keys.CURRENCY_STYLE] = style.name }
    }

    suspend fun setDateTimeFormats(dateFormat: DateDisplayFormat, timeFormat: TimeDisplayFormat) {
        context.nexoraCoreDataStore.edit {
            it[Keys.DATE_FORMAT] = dateFormat.name
            it[Keys.TIME_FORMAT] = timeFormat.name
        }
    }

    suspend fun setAllowNegativeStock(allow: Boolean) {
        context.nexoraCoreDataStore.edit { it[Keys.ALLOW_NEG_STOCK] = allow }
    }

    suspend fun setReceiptLanguage(lang: String) {
        val safe = sanitizeReceiptLanguage(lang)
        context.nexoraCoreDataStore.edit { it[Keys.RECEIPT_LANG] = safe }
    }

    suspend fun setSoundEnabled(enabled: Boolean) {
        context.nexoraCoreDataStore.edit { it[Keys.SOUND] = enabled }
    }

    suspend fun setTaxPolicy(enabled: Boolean, rateBps: Long, inclusive: Boolean) {
        context.nexoraCoreDataStore.edit {
            it[Keys.TAX_ON] = enabled
            it[Keys.TAX_BPS] = sanitizeTaxRateBps(rateBps)
            it[Keys.TAX_INCL] = inclusive
        }
    }

    suspend fun setPrinter(
        name: String,
        mac: String,
        paperWidthMm: Int,
        autoPrint: Boolean,
        renderMode: PrinterRenderMode = PrinterRenderMode.RASTER_BITMAP,
        density: Int = 3
    ) {
        context.nexoraCoreDataStore.edit {
            it[Keys.PRN_NAME] = name.trim()
            it[Keys.PRN_MAC] = mac.trim()
            it[Keys.PRN_WIDTH] = sanitizePaperWidth(paperWidthMm)
            it[Keys.PRN_RENDER_MODE] = renderMode.name
            it[Keys.PRN_DENSITY] = sanitizeDensity(density)
            it[Keys.AUTO_PRINT] = autoPrint
        }
    }

    suspend fun updateBusinessProfile(
        name: String,
        description: String,
        phone: String,
        address: String,
        footer: String
    ): NexoraResult<Unit> {
        val validation = ShopProfileValidator.validate(name, description, phone, address, footer)
        if (validation is NexoraResult.Failure) return validation
        context.nexoraCoreDataStore.edit {
            it[Keys.BIZ_NAME] = name.trim()
            it[Keys.BIZ_DESC] = description.trim()
            it[Keys.BIZ_PHONE] = phone.trim()
            it[Keys.BIZ_ADDR] = address.trim()
            it[Keys.FOOTER] = footer.trim()
        }
        return NexoraResult.Success(Unit)
    }

    suspend fun markOnboarded() {
        context.nexoraCoreDataStore.edit { it[Keys.ONBOARDED] = true }
    }

    companion object {
        const val MIN_OPAQUE_ARGB = 0xFF000000L
        const val MAX_OPAQUE_ARGB = 0xFFFFFFFFL

        internal fun sanitizeLanguage(raw: String?): String =
            if (raw == "en") "en" else "my"

        internal fun sanitizeReceiptLanguage(raw: String?): String =
            if (raw == "my" || raw == "en") raw else "app"

        internal fun sanitizePaperWidth(widthMm: Int?): Int =
            if (widthMm == 80) 80 else 58

        internal fun sanitizeDensity(density: Int?): Int =
            (density ?: 3).coerceIn(1, 5)

        internal fun sanitizeTaxRateBps(bps: Long?): Long =
            (bps ?: 0L).coerceIn(0L, 10_000L)

        internal fun sanitizeOpaqueArgb(raw: Long?): Long? =
            if (raw != null && raw in MIN_OPAQUE_ARGB..MAX_OPAQUE_ARGB) raw else null

        private inline fun <reified E : Enum<E>> safeEnum(raw: String?, default: E): E =
            if (raw.isNullOrBlank()) default
            else runCatching { enumValueOf<E>(raw) }.getOrDefault(default)

        /**
         * Safely decodes [Preferences] into [NexoraSettings], recovering any missing, unknown,
         * or corrupted preference entries to safe offline defaults without throwing.
         */
        internal fun decodeSettings(p: Preferences): NexoraSettings {
            val safeName = p[Keys.BIZ_NAME]?.trim().orEmpty().ifEmpty { NexoraSettings.DEFAULT_BUSINESS_NAME }
            val safeDesc = p[Keys.BIZ_DESC]?.trim() ?: NexoraSettings.DEFAULT_BUSINESS_DESC
            val safeFooter = p[Keys.FOOTER]?.trim() ?: NexoraSettings.DEFAULT_RECEIPT_FOOTER
            return NexoraSettings(
                languageTag = sanitizeLanguage(p[Keys.LANG]),
                themeMode = safeEnum(p[Keys.THEME], ThemeMode.SYSTEM),
                accentTheme = safeEnum(p[Keys.ACCENT], AccentTheme.GOLD),
                customPrimaryColorArgb = sanitizeOpaqueArgb(p[Keys.CUSTOM_PRIMARY]),
                customSecondaryColorArgb = sanitizeOpaqueArgb(p[Keys.CUSTOM_SECONDARY]),
                customAccentColorArgb = sanitizeOpaqueArgb(p[Keys.CUSTOM_ACCENT]),
                currencyDisplayStyle = safeEnum(p[Keys.CURRENCY_STYLE], CurrencyDisplayStyle.SYMBOL_KS),
                dateDisplayFormat = safeEnum(p[Keys.DATE_FORMAT], DateDisplayFormat.YMD_ISO),
                timeDisplayFormat = safeEnum(p[Keys.TIME_FORMAT], TimeDisplayFormat.HOUR_24),
                soundEnabled = p[Keys.SOUND] ?: true,
                defaultPriceTier = safeEnum(p[Keys.TIER], PriceTier.RETAIL),
                costingPolicy = safeEnum(p[Keys.COSTING], CostingPolicy.WAC),
                allowNegativeStock = p[Keys.ALLOW_NEG_STOCK] ?: false,
                receiptLanguage = sanitizeReceiptLanguage(p[Keys.RECEIPT_LANG]),
                taxEnabled = p[Keys.TAX_ON] ?: false,
                taxRateBps = sanitizeTaxRateBps(p[Keys.TAX_BPS]),
                taxInclusive = p[Keys.TAX_INCL] ?: false,
                businessName = safeName.take(ShopProfileValidator.MAX_NAME_LENGTH),
                businessDescription = safeDesc.take(ShopProfileValidator.MAX_DESC_LENGTH),
                businessPhone = p[Keys.BIZ_PHONE]?.trim().orEmpty().take(ShopProfileValidator.MAX_PHONE_LENGTH),
                businessAddress = p[Keys.BIZ_ADDR]?.trim().orEmpty().take(ShopProfileValidator.MAX_ADDRESS_LENGTH),
                receiptFooter = safeFooter.take(ShopProfileValidator.MAX_FOOTER_LENGTH),
                printerName = p[Keys.PRN_NAME]?.trim().orEmpty(),
                printerMac = p[Keys.PRN_MAC]?.trim().orEmpty(),
                printerPaperWidthMm = sanitizePaperWidth(p[Keys.PRN_WIDTH]),
                printerRenderMode = safeEnum(p[Keys.PRN_RENDER_MODE], PrinterRenderMode.RASTER_BITMAP),
                printerDensity = sanitizeDensity(p[Keys.PRN_DENSITY]),
                autoPrintAfterSale = p[Keys.AUTO_PRINT] ?: false,
                onboardingCompleted = p[Keys.ONBOARDED] ?: false
            )
        }
    }
}
