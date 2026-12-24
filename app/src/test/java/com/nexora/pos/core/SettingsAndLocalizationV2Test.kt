package com.nexora.pos.core

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.common.Clock
import com.nexora.pos.core.common.IdGenerator
import com.nexora.pos.core.common.LocalRingBufferLogger
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.data.inventory.CatalogAndInventoryRepository
import com.nexora.pos.core.data.receipt.ReceiptRepository
import com.nexora.pos.core.data.receipt.ReceiptTimeFormatter
import com.nexora.pos.core.data.sales.SalesRepository
import com.nexora.pos.core.database.NexoraDatabase
import com.nexora.pos.core.datastore.AccentTheme
import com.nexora.pos.core.datastore.CurrencyDisplayStyle
import com.nexora.pos.core.datastore.DateDisplayFormat
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.datastore.PrinterRenderMode
import com.nexora.pos.core.datastore.SettingsStore
import com.nexora.pos.core.datastore.ShopProfileValidator
import com.nexora.pos.core.datastore.ThemeMode
import com.nexora.pos.core.datastore.TimeDisplayFormat
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.MoneyMinor
import com.nexora.pos.core.domain.model.PriceTier
import com.nexora.pos.core.domain.model.QtyMilli
import com.nexora.pos.core.domain.repository.SalePaymentLeg
import com.nexora.pos.core.domain.repository.SaleRequestLine
import com.nexora.pos.core.localization.NexoraStrings
import com.nexora.pos.core.printer.EscPosEncoder
import com.nexora.pos.core.theme.NexoraThemePalettes
import com.nexora.pos.feature.settings.NexoraSettingsScreen
import com.nexora.pos.feature.settings.SettingsUiState
import com.nexora.pos.feature.settings.SettingsViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class SettingsAndLocalizationV2Test {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `Burmese is default language and English switch updates all catalog strings cleanly`() {
        val defaultStrings = NexoraStrings.forLanguage(null)
        assertEquals("my", defaultStrings.languageTag)
        assertTrue(defaultStrings.isBurmese)
        assertTrue(EscPosEncoder.containsBurmese(defaultStrings.settingsScreenTitle))
        assertTrue(EscPosEncoder.containsBurmese(defaultStrings.settingsShopProfileTitle))
        assertTrue(EscPosEncoder.containsBurmese(defaultStrings.errBusinessNameRequired))

        // Unknown tags safely recover to Burmese default
        assertEquals("my", NexoraStrings.forLanguage("fr").languageTag)
        assertEquals("my", NexoraStrings.forLanguage("").languageTag)

        val en = NexoraStrings.forLanguage("en")
        assertEquals("en", en.languageTag)
        assertFalse(en.isBurmese)
        assertEquals("Settings", en.settingsScreenTitle)
        assertEquals("Shop Profile", en.settingsShopProfileTitle)
        assertEquals("Shop name is required.", en.errBusinessNameRequired)
        assertEquals("1,500 Ks", en.formatMoney(1_500L, CurrencyDisplayStyle.SYMBOL_KS))
        assertEquals("1,500 MMK", en.formatMoney(1_500L, CurrencyDisplayStyle.CODE_MMK))

        // Verify Yangon date/time display formatters
        val sampleMs = 1_735_000_000_000L
        assertTrue(ReceiptTimeFormatter.formatYangon(sampleMs, DateDisplayFormat.YMD_ISO, TimeDisplayFormat.HOUR_24).contains("-"))
        assertTrue(ReceiptTimeFormatter.formatYangon(sampleMs, DateDisplayFormat.DMY_SLASH, TimeDisplayFormat.HOUR_12).contains("/"))
        assertTrue(ReceiptTimeFormatter.formatYangon(sampleMs, DateDisplayFormat.DMY_DASH, TimeDisplayFormat.HOUR_12).endsWith("MMT"))
    }

    @Test
    fun `Theme palettes implement White and Gold light, Black and Gold dark, and custom color overrides`() {
        val lightGold = NexoraThemePalettes.buildColorScheme(darkTheme = false, accentTheme = AccentTheme.GOLD)
        val darkGold = NexoraThemePalettes.buildColorScheme(darkTheme = true, accentTheme = AccentTheme.GOLD)
        assertEquals(Color(0xFFB8941FL), lightGold.primary)
        assertEquals(Color(0xFFFFFFFFL), lightGold.surface)
        assertEquals(Color(0xFFD4AF37L), darkGold.primary)
        assertEquals(Color(0xFF0E0E10L), darkGold.background)

        // All 5 presets produce distinct primary colors
        val presetPrimaries = AccentTheme.entries.map {
            NexoraThemePalettes.buildColorScheme(darkTheme = false, accentTheme = it).primary
        }.toSet()
        assertEquals(AccentTheme.entries.size, presetPrimaries.size)

        // User custom primary, secondary, and accent override preset colors
        val custom = NexoraThemePalettes.buildColorScheme(
            darkTheme = true,
            accentTheme = AccentTheme.GOLD,
            customPrimaryArgb = 0xFFBE123CL,
            customSecondaryArgb = 0xFF0F766EL,
            customAccentArgb = 0xFF6D28D9L
        )
        assertEquals(Color(0xFFBE123CL), custom.primary)
        assertEquals(Color(0xFF0F766EL), custom.secondary)
        assertEquals(Color(0xFF6D28D9L), custom.tertiary)
        assertNotEquals(darkGold.primary, custom.primary)

        // Automatic contrast calculation picks dark ink on light gold, white ink on deep blue
        assertEquals(Color(0xFF14120C), NexoraThemePalettes.contrastingOnColor(0xFFF6E9B2L))
        assertEquals(Color(0xFFFFFFFF), NexoraThemePalettes.contrastingOnColor(0xFF1D4ED8L))
    }

    @Test
    fun `decodeSettings safely recovers missing and corrupted preference values`() {
        val defaults = SettingsStore.decodeSettings(emptyPreferences())
        assertEquals("my", defaults.languageTag)
        assertEquals(ThemeMode.SYSTEM, defaults.themeMode)
        assertEquals(AccentTheme.GOLD, defaults.accentTheme)
        assertEquals(CurrencyDisplayStyle.SYMBOL_KS, defaults.currencyDisplayStyle)
        assertEquals(DateDisplayFormat.YMD_ISO, defaults.dateDisplayFormat)
        assertEquals(TimeDisplayFormat.HOUR_24, defaults.timeDisplayFormat)
        assertEquals(58, defaults.printerPaperWidthMm)
        assertEquals(PrinterRenderMode.RASTER_BITMAP, defaults.printerRenderMode)
        assertEquals(3, defaults.printerDensity)
        assertEquals(CostingPolicy.WAC, defaults.costingPolicy)
        assertEquals(PriceTier.RETAIL, defaults.defaultPriceTier)
        assertEquals(NexoraSettings.DEFAULT_BUSINESS_NAME, defaults.businessName)

        val corrupted = mutablePreferencesOf(
            SettingsStore.Keys.LANG to "xx_BROKEN",
            SettingsStore.Keys.THEME to "PURPLE_NEON",
            SettingsStore.Keys.ACCENT to "INVALID",
            SettingsStore.Keys.CURRENCY_STYLE to "BTC",
            SettingsStore.Keys.DATE_FORMAT to "INVALID_DATE",
            SettingsStore.Keys.TIME_FORMAT to "INVALID_TIME",
            SettingsStore.Keys.CUSTOM_PRIMARY to 0x00112233L, // transparent = invalid
            SettingsStore.Keys.CUSTOM_SECONDARY to -5L,
            SettingsStore.Keys.CUSTOM_ACCENT to 0x100000000L, // overflow
            SettingsStore.Keys.PRN_WIDTH to 42,
            SettingsStore.Keys.PRN_RENDER_MODE to "LASER_JET",
            SettingsStore.Keys.PRN_DENSITY to 99,
            SettingsStore.Keys.TAX_BPS to 50_000L,
            SettingsStore.Keys.RECEIPT_LANG to "jp",
            SettingsStore.Keys.BIZ_NAME to "   "
        )
        val recovered = SettingsStore.decodeSettings(corrupted)
        assertEquals("my", recovered.languageTag)
        assertEquals(ThemeMode.SYSTEM, recovered.themeMode)
        assertEquals(AccentTheme.GOLD, recovered.accentTheme)
        assertEquals(CurrencyDisplayStyle.SYMBOL_KS, recovered.currencyDisplayStyle)
        assertEquals(DateDisplayFormat.YMD_ISO, recovered.dateDisplayFormat)
        assertEquals(TimeDisplayFormat.HOUR_24, recovered.timeDisplayFormat)
        assertNull(recovered.customPrimaryColorArgb)
        assertNull(recovered.customSecondaryColorArgb)
        assertNull(recovered.customAccentColorArgb)
        assertEquals(58, recovered.printerPaperWidthMm)
        assertEquals(PrinterRenderMode.RASTER_BITMAP, recovered.printerRenderMode)
        assertEquals(5, recovered.printerDensity)
        assertEquals(10_000L, recovered.taxRateBps)
        assertEquals("app", recovered.receiptLanguage)
        assertEquals(NexoraSettings.DEFAULT_BUSINESS_NAME, recovered.businessName)
    }

    @Test
    fun `ShopProfileValidator and integer tax parser enforce strict rules`() {
        assertTrue(ShopProfileValidator.validate("လင်းထက်စတိုး", "Retail", "09-440011223", "Yangon", "Thanks") is NexoraResult.Success)
        assertTrue(ShopProfileValidator.validate("   ", "Retail", "", "", "") is NexoraResult.Failure)
        assertTrue(ShopProfileValidator.validate("A".repeat(81), "", "", "", "") is NexoraResult.Failure)
        assertTrue(ShopProfileValidator.validate("Shop", "D".repeat(241), "", "", "") is NexoraResult.Failure)
        assertTrue(ShopProfileValidator.validate("Shop", "", "09-ABC-123", "", "") is NexoraResult.Failure)
        assertTrue(ShopProfileValidator.validate("Shop", "", "09 123 (456)", "A".repeat(201), "") is NexoraResult.Failure)

        assertEquals(0L, SettingsViewModel.parsePercentToBps(""))
        assertEquals(500L, SettingsViewModel.parsePercentToBps("5"))
        assertEquals(550L, SettingsViewModel.parsePercentToBps("5.5"))
        assertEquals(725L, SettingsViewModel.parsePercentToBps("7.25"))
        assertNull(SettingsViewModel.parsePercentToBps("-1"))
        assertNull(SettingsViewModel.parsePercentToBps("101"))
        assertNull(SettingsViewModel.parsePercentToBps("5.125"))
        assertNull(SettingsViewModel.parsePercentToBps("abc"))
        assertEquals("5", SettingsViewModel.formatBpsToPercent(500L))
        assertEquals("5.5", SettingsViewModel.formatBpsToPercent(550L))
        assertEquals("7.25", SettingsViewModel.formatBpsToPercent(725L))
    }

    @Test
    fun `changing settings never modifies historical sales, receipts, or account balances`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, NexoraDatabase::class.java)
            .addCallback(NexoraDatabase.Companion.DatabaseInitCallback)
            .allowMainThreadQueries()
            .build()
        try {
            db.openHelper.writableDatabase
            var seq = 1
            var now = 1_735_000_000_000L
            val clock = object : Clock { override fun nowEpochMs(): Long = now++ }
            val ids = object : IdGenerator { override fun nextId(): String = "s8_${seq++}" }
            val logger = LocalRingBufferLogger(isDebug = true, clock = clock)
            val inv = CatalogAndInventoryRepository(db, clock, ids, logger)
            val sales = SalesRepository(db, clock, ids, logger)
            val receipts = ReceiptRepository(db)

            val catId = (inv.saveCategory(null, "Plastic") as NexoraResult.Success).value
            val prodId = (inv.saveProduct(
                null, "P8-01", null, "Basket", catId, null, "pcs",
                MoneyMinor(500L), MoneyMinor(1_000L), MoneyMinor(900L), QtyMilli.ofWhole(2),
                openingStock = QtyMilli.ofWhole(10)
            ) as NexoraResult.Success).value
            val saleId = (sales.completeSale(
                "s8-sale", null, PriceTier.RETAIL,
                listOf(SaleRequestLine(prodId, "pcs", 1_000L, QtyMilli.ofWhole(2), MoneyMinor(1_000L), MoneyMinor.ZERO, PriceTier.RETAIL)),
                paymentLegs = listOf(SalePaymentLeg(NexoraDatabase.ACCOUNT_CASH_ID, MoneyMinor(2_000L)))
            ) as NexoraResult.Success).value

            val saleBefore = db.saleDao().getById(saleId)!!
            val cashBefore = db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor
            val receiptBefore = (receipts.buildSaleReceipt(saleId, NexoraSettings()) as NexoraResult.Success).value

            // Simulate changed settings (new language, tax, currency display, theme, shop profile)
            val modifiedSettings = NexoraSettings(
                languageTag = "en",
                themeMode = ThemeMode.DARK,
                currencyDisplayStyle = CurrencyDisplayStyle.CODE_MMK,
                taxEnabled = true,
                taxRateBps = 1_500L,
                businessName = "New Display Name"
            )
            val receiptAfter = (receipts.buildSaleReceipt(saleId, modifiedSettings) as NexoraResult.Success).value
            assertEquals(saleBefore, db.saleDao().getById(saleId))
            assertEquals(cashBefore, db.financialAccountDao().getById(NexoraDatabase.ACCOUNT_CASH_ID)!!.currentBalanceMinor)
            assertEquals(receiptBefore.totalMinor, receiptAfter.totalMinor)
            assertEquals(receiptBefore.taxMinor, receiptAfter.taxMinor)
            assertEquals(receiptBefore.lines, receiptAfter.lines)
            assertEquals(receiptBefore.receiptNo, receiptAfter.receiptNo)
        } finally {
            db.close()
        }
    }

    @Test
    fun `NexoraSettingsScreen switches immediately between Burmese and English and fires callbacks`() {
        var chosenLang = "my"
        var chosenTheme = ThemeMode.SYSTEM
        composeRule.setContent {
            NexoraSettingsScreen(
                state = SettingsUiState(settings = NexoraSettings(languageTag = chosenLang, themeMode = chosenTheme)),
                onSetLanguage = { chosenLang = it },
                onSetThemeMode = { chosenTheme = it },
                onSetAccentTheme = {},
                onSetCustomColors = { _, _, _ -> },
                onResetCustomColors = {},
                onSetCurrencyStyle = {},
                onSetDateTimeFormats = { _, _ -> },
                onSaveProfile = { _, _, _, _, _ -> },
                onSetReceiptLanguage = {},
                onSavePrinter = { _, _, _, _, _, _ -> },
                onOpenPrinterPicker = {},
                onDismissPrinterPicker = {},
                onSelectPrinterDevice = {},
                onDisconnectPrinter = {},
                onTestPrint = {},
                onSetSoundEnabled = {},
                onSaveTaxPolicy = { _, _, _ -> },
                onDismissFeedback = {},
                versionName = "1.0.0",
                versionCode = 1
            )
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("ဆက်တင်များ").assertIsDisplayed()
        composeRule.onNodeWithTag("settings_lang_en").performClick()
        assertEquals("en", chosenLang)
    }
}
