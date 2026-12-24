package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.nexora.data.prefs.AccentPreset
import com.example.nexora.data.prefs.ThemeMode

@Immutable
data class NexoraExtraColors(
    val glassSurface: Color,
    val glassBorder: Color,
    val success: Color,
    val danger: Color,
    val warning: Color,
    val accentGlow: Color,
    val isDark: Boolean
)

val LocalNexoraColors = staticCompositionLocalOf {
    NexoraExtraColors(
        glassSurface = LightSurfaceGlass,
        glassBorder = LightBorder,
        success = SemanticSuccessLight,
        danger = SemanticDangerLight,
        warning = SemanticWarningLight,
        accentGlow = GoldLightPrimary.copy(alpha = 0.14f),
        isDark = false
    )
}

private val NexoraShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun NexoraTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    accentPreset: AccentPreset = AccentPreset.GOLD,
    isBurmese: Boolean = true,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val (primary, primaryContainer, onPrimaryContainer) = when (accentPreset) {
        AccentPreset.GOLD -> if (darkTheme) {
            Triple(GoldDarkPrimary, GoldDarkContainer, GoldDarkOnContainer)
        } else {
            Triple(GoldLightPrimary, GoldLightContainer, GoldLightOnContainer)
        }
        AccentPreset.SAPPHIRE -> if (darkTheme) {
            Triple(SapphireDarkPrimary, SapphireDarkContainer, Color(0xFFDCEBFF))
        } else {
            Triple(SapphireLightPrimary, SapphireLightContainer, Color(0xFF0A2444))
        }
        AccentPreset.EMERALD -> if (darkTheme) {
            Triple(EmeraldDarkPrimary, EmeraldDarkContainer, Color(0xFFD4F8EB))
        } else {
            Triple(EmeraldLightPrimary, EmeraldLightContainer, Color(0xFF082E22))
        }
        AccentPreset.COPPER -> if (darkTheme) {
            Triple(CopperDarkPrimary, CopperDarkContainer, Color(0xFFFFDFD5))
        } else {
            Triple(CopperLightPrimary, CopperLightContainer, Color(0xFF3E180E))
        }
        AccentPreset.GRAPHITE -> if (darkTheme) {
            Triple(GraphiteDarkPrimary, GraphiteDarkContainer, Color(0xFFE7ECF2))
        } else {
            Triple(GraphiteLightPrimary, GraphiteLightContainer, Color(0xFF1D2229))
        }
    }

    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = primary,
            onPrimary = Color(0xFF14110A),
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = primary,
            onSecondary = Color(0xFF14110A),
            secondaryContainer = DarkSurfaceVariant,
            onSecondaryContainer = DarkInk,
            tertiary = SemanticSuccessDark,
            background = DarkBackground,
            onBackground = DarkInk,
            surface = DarkSurface,
            onSurface = DarkInk,
            surfaceVariant = DarkSurfaceVariant,
            onSurfaceVariant = DarkInkMuted,
            outline = DarkBorder,
            outlineVariant = DarkBorder.copy(alpha = 0.6f),
            error = SemanticDangerDark,
            onError = Color(0xFF2B0A0A)
        )
    } else {
        lightColorScheme(
            primary = primary,
            onPrimary = Color.White,
            primaryContainer = primaryContainer,
            onPrimaryContainer = onPrimaryContainer,
            secondary = primary,
            onSecondary = Color.White,
            secondaryContainer = LightSurfaceVariant,
            onSecondaryContainer = LightInk,
            tertiary = SemanticSuccessLight,
            background = LightBackground,
            onBackground = LightInk,
            surface = LightSurface,
            onSurface = LightInk,
            surfaceVariant = LightSurfaceVariant,
            onSurfaceVariant = LightInkMuted,
            outline = LightBorder,
            outlineVariant = LightBorder.copy(alpha = 0.7f),
            error = SemanticDangerLight,
            onError = Color.White
        )
    }

    val extraColors = NexoraExtraColors(
        glassSurface = if (darkTheme) DarkSurfaceGlass else LightSurfaceGlass,
        glassBorder = if (darkTheme) DarkBorder else LightBorder,
        success = if (darkTheme) SemanticSuccessDark else SemanticSuccessLight,
        danger = if (darkTheme) SemanticDangerDark else SemanticDangerLight,
        warning = if (darkTheme) SemanticWarningDark else SemanticWarningLight,
        accentGlow = primary.copy(alpha = if (darkTheme) 0.14f else 0.10f),
        isDark = darkTheme
    )

    CompositionLocalProvider(LocalNexoraColors provides extraColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = buildNexoraTypography(isBurmese = isBurmese),
            shapes = NexoraShapes,
            content = content
        )
    }
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    NexoraTheme(
        themeMode = if (darkTheme) ThemeMode.DARK else ThemeMode.LIGHT,
        accentPreset = AccentPreset.GOLD,
        isBurmese = true,
        content = content
    )
}
