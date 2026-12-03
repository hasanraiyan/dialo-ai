package com.simaigateway.companion.dialer

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Palette modelled on Samsung's Phone app: pure black / white pages with a raised rounded card. */
data class DialerColors(
    val bg: Color,
    val card: Color,
    val text: Color,
    val subtext: Color,
    val divider: Color,
    val green: Color,
    val red: Color,
    val accent: Color,
    val isDark: Boolean,
)

private val DarkPalette = DialerColors(
    bg = Color(0xFF000000), card = Color(0xFF1B1B1D), text = Color(0xFFFFFFFF), subtext = Color(0xFF9E9EA3),
    divider = Color(0xFF3A3A3D), green = Color(0xFF13AA5F), red = Color(0xFFE5483C), accent = Color(0xFF6AA8FF), isDark = true
)

private val LightPalette = DialerColors(
    bg = Color(0xFFF6F6F6), card = Color(0xFFFFFFFF), text = Color(0xFF000000), subtext = Color(0xFF6E6E73),
    divider = Color(0xFFE2E2E4), green = Color(0xFF0E9A53), red = Color(0xFFD93025), accent = Color(0xFF1F6FEB), isDark = false
)

val LocalDialerColors = staticCompositionLocalOf { DarkPalette }

@Composable
fun DialerTheme(content: @Composable () -> Unit) {
    val dark = when (DialerPrefs.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val p = if (dark) DarkPalette else LightPalette
    val scheme = if (dark) darkColorScheme(
        primary = p.accent, background = p.bg, surface = p.bg, onSurface = p.text, onBackground = p.text,
        onSurfaceVariant = p.subtext, surfaceVariant = p.card, primaryContainer = Color(0xFF2A3F63), onPrimaryContainer = Color.White,
        secondaryContainer = Color(0xFF2B2B2E), outline = p.divider
    ) else lightColorScheme(
        primary = p.accent, background = p.bg, surface = p.bg, onSurface = p.text, onBackground = p.text,
        onSurfaceVariant = p.subtext, surfaceVariant = p.card, primaryContainer = Color(0xFFDCE8FF), onPrimaryContainer = Color.Black,
        secondaryContainer = Color(0xFFE9E9EC), outline = p.divider
    )
    CompositionLocalProvider(LocalDialerColors provides p) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
