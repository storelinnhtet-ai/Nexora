package com.nexora.pos.core.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.nexora.pos.core.datastore.AccentTheme
import com.nexora.pos.core.datastore.NexoraSettings
import com.nexora.pos.core.datastore.ThemeMode

data class NexoraPalette(
    val lightPrimary: Long,
    val lightSecondary: Long,
    val lightAccent: Long,
    val lightContainer: Long,
    val darkPrimary: Long,
    val darkSecondary: Long,
    val darkAccent: Long,
    val darkContainer: Long
)

/**
 * White & Gold (Light) / Black & Gold (Dark) Material 3 theme engine with 5 presets
 * and user-customizable primary, secondary, and accent colors.
 */
object NexoraThemePalettes {
    val ObsidianBg = Color(0xFF0E0E10)
    val ObsidianSurface = Color(0xFF18181C)
    val ObsidianSurfaceVariant = Color(0xFF232329)
    val IvoryBg = Color(0xFFFBF9F3)
    val IvorySurface = Color(0xFFFFFFFF)
    val IvorySurfaceVariant = Color(0xFFF3EFE2)

    /** Curated swatches safe for readable UI contrast on White & Gold / Black & Gold surfaces. */
    val CustomColorSwatches: List<Long> = listOf(
        0xFFD4AF37L, // Gold
        0xFFB8941FL, // Deep Gold
        0xFF1D4ED8L, // Sapphire Blue
        0xFF0F766EL, // Emerald Teal
        0xFFB45309L, // Copper Amber
        0xFFBE123CL, // Ruby Rose
        0xFF6D28D9L, // Royal Violet
        0xFF334155L  // Graphite Slate
    )

    fun presetFor(accent: AccentTheme): NexoraPalette = when (accent) {
        AccentTheme.GOLD -> NexoraPalette(
            lightPrimary = 0xFFB8941FL,
            lightSecondary = 0xFF8C6D16L,
            lightAccent = 0xFFC89B2BL,
            lightContainer = 0xFFF6E9B2L,
            darkPrimary = 0xFFD4AF37L,
            darkSecondary = 0xFFE6C969L,
            darkAccent = 0xFFF1D784L,
            darkContainer = 0xFF33290BL
        )
        AccentTheme.SAPPHIRE -> NexoraPalette(
            lightPrimary = 0xFF1D4ED8L,
            lightSecondary = 0xFF3B82F6L,
            lightAccent = 0xFF0284C7L,
            lightContainer = 0xFFDBEAFEL,
            darkPrimary = 0xFF60A5FAL,
            darkSecondary = 0xFF93C5FDL,
            darkAccent = 0xFF38BDF8L,
            darkContainer = 0xFF172554L
        )
        AccentTheme.EMERALD -> NexoraPalette(
            lightPrimary = 0xFF047857L,
            lightSecondary = 0xFF0F766EL,
            lightAccent = 0xFF059669L,
            lightContainer = 0xFFD1FAE5L,
            darkPrimary = 0xFF34D399L,
            darkSecondary = 0xFF2DD4BFL,
            darkAccent = 0xFF6EE7B7L,
            darkContainer = 0xFF064E3BL
        )
        AccentTheme.COPPER -> NexoraPalette(
            lightPrimary = 0xFFB45309L,
            lightSecondary = 0xFF9A3412L,
            lightAccent = 0xFFD97706L,
            lightContainer = 0xFFFEF3C7L,
            darkPrimary = 0xFFFBBF24L,
            darkSecondary = 0xFFFB923CL,
            darkAccent = 0xFFFCD34DL,
            darkContainer = 0xFF451A03L
        )
        AccentTheme.GRAPHITE -> NexoraPalette(
            lightPrimary = 0xFF334155L,
            lightSecondary = 0xFF475569L,
            lightAccent = 0xFFB8941FL,
            lightContainer = 0xFFE2E8F0L,
            darkPrimary = 0xFFCBD5E1L,
            darkSecondary = 0xFF94A3B8L,
            darkAccent = 0xFFD4AF37L,
            darkContainer = 0xFF1E293BL
        )
    }

    /** Integer relative luminance check (0..255) for high-contrast foreground selection. */
    fun contrastingOnColor(argb: Long): Color {
        val r = ((argb shr 16) and 0xFFL).toInt()
        val g = ((argb shr 8) and 0xFFL).toInt()
        val b = (argb and 0xFFL).toInt()
        val luma = (299 * r + 587 * g + 114 * b) / 1000
        return if (luma >= 150) Color(0xFF14120C) else Color(0xFFFFFFFF)
    }

    /** Pure Kotlin tint blend toward white or black using integer interpolation (no Float math). */
    fun softContainer(argb: Long, darkTheme: Boolean): Color {
        val targetR = if (darkTheme) 24 else 248
        val targetG = if (darkTheme) 24 else 245
        val targetB = if (darkTheme) 28 else 236
        val keepWeight = if (darkTheme) 28 else 18
        val bgWeight = 100 - keepWeight
        val r = ((((argb shr 16) and 0xFFL).toInt() * keepWeight) + (targetR * bgWeight)) / 100
        val g = ((((argb shr 8) and 0xFFL).toInt() * keepWeight) + (targetG * bgWeight)) / 100
        val b = (((argb and 0xFFL).toInt() * keepWeight) + (targetB * bgWeight)) / 100
        return Color(0xFF000000.toInt() or (r shl 16) or (g shl 8) or b)
    }

    fun buildColorScheme(
        darkTheme: Boolean,
        accentTheme: AccentTheme = AccentTheme.GOLD,
        customPrimaryArgb: Long? = null,
        customSecondaryArgb: Long? = null,
        customAccentArgb: Long? = null
    ): ColorScheme {
        val preset = presetFor(accentTheme)
        val primaryArgb = customPrimaryArgb ?: if (darkTheme) preset.darkPrimary else preset.lightPrimary
        val secondaryArgb = customSecondaryArgb ?: if (darkTheme) preset.darkSecondary else preset.lightSecondary
        val tertiaryArgb = customAccentArgb ?: if (darkTheme) preset.darkAccent else preset.lightAccent

        val primaryContainer = if (customPrimaryArgb != null) {
            softContainer(primaryArgb, darkTheme)
        } else {
            Color(if (darkTheme) preset.darkContainer else preset.lightContainer)
        }
        val secondaryContainer = softContainer(secondaryArgb, darkTheme)
        val tertiaryContainer = softContainer(tertiaryArgb, darkTheme)

        return if (darkTheme) {
            darkColorScheme(
                primary = Color(primaryArgb),
                onPrimary = contrastingOnColor(primaryArgb),
                primaryContainer = primaryContainer,
                onPrimaryContainer = Color(0xFFF6E9B2),
                secondary = Color(secondaryArgb),
                onSecondary = contrastingOnColor(secondaryArgb),
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = Color(0xFFF5F3EC),
                tertiary = Color(tertiaryArgb),
                onTertiary = contrastingOnColor(tertiaryArgb),
                tertiaryContainer = tertiaryContainer,
                onTertiaryContainer = Color(0xFFF5F3EC),
                background = ObsidianBg,
                onBackground = Color(0xFFF5F3EC),
                surface = ObsidianSurface,
                onSurface = Color(0xFFF5F3EC),
                surfaceVariant = ObsidianSurfaceVariant,
                onSurfaceVariant = Color(0xFFC9C4B4),
                outlineVariant = Color(0xFF2D2B24)
            )
        } else {
            lightColorScheme(
                primary = Color(primaryArgb),
                onPrimary = contrastingOnColor(primaryArgb),
                primaryContainer = primaryContainer,
                onPrimaryContainer = Color(0xFF2B2102),
                secondary = Color(secondaryArgb),
                onSecondary = contrastingOnColor(secondaryArgb),
                secondaryContainer = secondaryContainer,
                onSecondaryContainer = Color(0xFF1B1914),
                tertiary = Color(tertiaryArgb),
                onTertiary = contrastingOnColor(tertiaryArgb),
                tertiaryContainer = tertiaryContainer,
                onTertiaryContainer = Color(0xFF1B1914),
                background = IvoryBg,
                onBackground = Color(0xFF1B1914),
                surface = IvorySurface,
                onSurface = Color(0xFF1B1914),
                surfaceVariant = IvorySurfaceVariant,
                onSurfaceVariant = Color(0xFF565041),
                outlineVariant = Color(0xFFE6DEC5)
            )
        }
    }
}

@Composable
fun NexoraTheme(
    settings: NexoraSettings,
    content: @Composable () -> Unit
) {
    val isDark = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme = NexoraThemePalettes.buildColorScheme(
        darkTheme = isDark,
        accentTheme = settings.accentTheme,
        customPrimaryArgb = settings.customPrimaryColorArgb,
        customSecondaryArgb = settings.customSecondaryColorArgb,
        customAccentArgb = settings.customAccentColorArgb
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun NexoraTheme(
    darkTheme: Boolean = false,
    accentTheme: AccentTheme = AccentTheme.GOLD,
    customPrimaryArgb: Long? = null,
    customSecondaryArgb: Long? = null,
    customAccentArgb: Long? = null,
    content: @Composable () -> Unit
) {
    val scheme = NexoraThemePalettes.buildColorScheme(
        darkTheme = darkTheme,
        accentTheme = accentTheme,
        customPrimaryArgb = customPrimaryArgb,
        customSecondaryArgb = customSecondaryArgb,
        customAccentArgb = customAccentArgb
    )
    MaterialTheme(colorScheme = scheme, content = content)
}
