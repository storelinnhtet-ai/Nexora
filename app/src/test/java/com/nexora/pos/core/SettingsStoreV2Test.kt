package com.nexora.pos.core

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.nexora.pos.core.common.NexoraResult
import com.nexora.pos.core.datastore.AccentTheme
import com.nexora.pos.core.datastore.CurrencyDisplayStyle
import com.nexora.pos.core.datastore.DateDisplayFormat
import com.nexora.pos.core.datastore.PrinterRenderMode
import com.nexora.pos.core.datastore.SettingsStore
import com.nexora.pos.core.datastore.ThemeMode
import com.nexora.pos.core.datastore.TimeDisplayFormat
import com.nexora.pos.core.domain.model.CostingPolicy
import com.nexora.pos.core.domain.model.PriceTier
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36]) // Keep pinned to 36; Robolectric 4.16.1 does not support API 37
class SettingsStoreV2Test {

    @Test
    fun `SettingsStore persists and restores all preference fields including Phase 8 customization`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)

        store.setLanguage("en")
        store.setCostingPolicy(CostingPolicy.LAST_PURCHASE_COST)
        store.setDefaultPriceTier(PriceTier.WHOLESALE)
        store.setTheme(ThemeMode.DARK, AccentTheme.SAPPHIRE)
        store.setCustomColors(
            primaryArgb = 0xFFD4AF37L,
            secondaryArgb = 0xFF0F766EL,
            accentArgb = 0xFFBE123CL
        )
        store.setCurrencyDisplayStyle(CurrencyDisplayStyle.CODE_MMK)
        store.setDateTimeFormats(DateDisplayFormat.DMY_SLASH, TimeDisplayFormat.HOUR_12)
        store.setAllowNegativeStock(true)
        store.setReceiptLanguage("my")
        store.setSoundEnabled(false)
        store.setTaxPolicy(enabled = true, rateBps = 500L, inclusive = true)
        store.setPrinter(
            name = "XP-58",
            mac = "00:11:22:33:44:55",
            paperWidthMm = 80,
            autoPrint = true,
            renderMode = PrinterRenderMode.TEXT_ESC_POS,
            density = 9
        )
        val profileOk = store.updateBusinessProfile(
            name = "လင်းထက်စတိုး",
            description = "Plastic & Kitchen",
            phone = "09-123-4567",
            address = "Yangon",
            footer = "Thank you"
        )
        assertTrue(profileOk is NexoraResult.Success)
        // Invalid profile MUST fail without overwriting saved values
        val profileBad = store.updateBusinessProfile("", "desc", "091", "addr", "footer")
        assertTrue(profileBad is NexoraResult.Failure)

        store.markOnboarded()

        val loaded = store.settingsFlow.first()
        assertEquals("en", loaded.languageTag)
        assertEquals(CostingPolicy.LAST_PURCHASE_COST, loaded.costingPolicy)
        assertEquals(PriceTier.WHOLESALE, loaded.defaultPriceTier)
        assertEquals(ThemeMode.DARK, loaded.themeMode)
        assertEquals(AccentTheme.SAPPHIRE, loaded.accentTheme)
        assertEquals(0xFFD4AF37L, loaded.customPrimaryColorArgb)
        assertEquals(0xFF0F766EL, loaded.customSecondaryColorArgb)
        assertEquals(0xFFBE123CL, loaded.customAccentColorArgb)
        assertEquals(CurrencyDisplayStyle.CODE_MMK, loaded.currencyDisplayStyle)
        assertEquals(DateDisplayFormat.DMY_SLASH, loaded.dateDisplayFormat)
        assertEquals(TimeDisplayFormat.HOUR_12, loaded.timeDisplayFormat)
        assertTrue(loaded.allowNegativeStock)
        assertEquals("my", loaded.receiptLanguage)
        assertFalse(loaded.soundEnabled)
        assertTrue(loaded.taxEnabled)
        assertEquals(500L, loaded.taxRateBps)
        assertTrue(loaded.taxInclusive)
        assertEquals("XP-58", loaded.printerName)
        assertEquals("00:11:22:33:44:55", loaded.printerMac)
        assertEquals(80, loaded.printerPaperWidthMm)
        assertEquals(PrinterRenderMode.TEXT_ESC_POS, loaded.printerRenderMode)
        assertEquals(5, loaded.printerDensity)
        assertTrue(loaded.autoPrintAfterSale)
        assertEquals("လင်းထက်စတိုး", loaded.businessName)
        assertEquals("09-123-4567", loaded.businessPhone)
        assertEquals("Thank you", loaded.receiptFooter)
        assertTrue(loaded.onboardingCompleted)

        // Reset back to Burmese default, clear custom colors, and verify printer lower-bound clamp
        store.setLanguage("my")
        store.clearCustomColors()
        store.setCurrencyDisplayStyle(CurrencyDisplayStyle.SYMBOL_KS)
        store.setDateTimeFormats(DateDisplayFormat.YMD_ISO, TimeDisplayFormat.HOUR_24)
        store.setTheme(ThemeMode.LIGHT, AccentTheme.GOLD)
        store.setPrinter(
            name = "XP-80",
            mac = "AA:BB:CC:DD:EE:FF",
            paperWidthMm = 58,
            autoPrint = false,
            renderMode = PrinterRenderMode.RASTER_BITMAP,
            density = 0
        )
        // Fresh store read simulates restart persistence check on same DataStore file
        val reloaded = SettingsStore(context).settingsFlow.first()
        assertEquals("my", reloaded.languageTag)
        assertEquals(ThemeMode.LIGHT, reloaded.themeMode)
        assertEquals(AccentTheme.GOLD, reloaded.accentTheme)
        assertNull(reloaded.customPrimaryColorArgb)
        assertNull(reloaded.customSecondaryColorArgb)
        assertNull(reloaded.customAccentColorArgb)
        assertEquals(CurrencyDisplayStyle.SYMBOL_KS, reloaded.currencyDisplayStyle)
        assertEquals(DateDisplayFormat.YMD_ISO, reloaded.dateDisplayFormat)
        assertEquals(TimeDisplayFormat.HOUR_24, reloaded.timeDisplayFormat)
        assertEquals(58, reloaded.printerPaperWidthMm)
        assertEquals(PrinterRenderMode.RASTER_BITMAP, reloaded.printerRenderMode)
        assertEquals(1, reloaded.printerDensity)
        assertFalse(reloaded.autoPrintAfterSale)
    }
}
