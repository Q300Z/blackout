package com.maalsi.blackout.app.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * MAALSI design tokens, light + dark (system-driven). Source: .stitch/DESIGN.md.
 *
 * The palette is exposed through a [compositionLocalOf] so every screen can keep
 * using the static-looking `BlackoutColors.X` facade while following the system
 * theme. Orange (#FF7A00) stays the accent in both themes; the primary turns
 * navy (#033868) in light mode and orange in dark mode.
 */
data class MaalsiPalette(
    val isDark: Boolean,
    val bgTop: Color,
    val bgBottom: Color,
    val surface: Color,
    val surfaceRaised: Color,
    val border: Color,
    /** Main action color: orange in dark, navy in light. */
    val primary: Color,
    val primaryActive: Color,
    val onPrimary: Color,
    /** Always orange: map dots, mesh severity, highlights. */
    val accent: Color,
    val text: Color,
    val textMuted: Color,
    val textDisabled: Color,
    val success: Color,
    /** Critical severity (mesh alerts) — never red in the UI chrome. */
    val danger: Color,
    val mapBackground: Color,
    val mapStreet: Color,
    val mapRiver: Color,
    val mapDotLabel: Color,
)

private val DarkPalette = MaalsiPalette(
    isDark = true,
    bgTop = Color(0xFF033868),
    bgBottom = Color(0xFF021430),
    surface = Color(0xFF0A2748),
    surfaceRaised = Color(0xFF0E3260),
    border = Color(0xFF1E4A7E),
    primary = Color(0xFFFF7A00),
    primaryActive = Color(0xFFFF8C26),
    onPrimary = Color(0xFFFFFFFF),
    accent = Color(0xFFFF7A00),
    text = Color(0xFFFFFFFF),
    textMuted = Color(0xFF9FB6D4),
    textDisabled = Color(0xFF5C7492),
    success = Color(0xFF4CAF7D),
    danger = Color(0xFFE5484D),
    mapBackground = Color(0xFF0B2A50),
    mapStreet = Color(0xFF1D4576),
    mapRiver = Color(0xFF071C38),
    mapDotLabel = Color(0xFF021430),
)

private val LightPalette = MaalsiPalette(
    isDark = false,
    bgTop = Color(0xFFE7EDF5),
    bgBottom = Color(0xFFF7F9FC),
    surface = Color(0xFFFFFFFF),
    surfaceRaised = Color(0xFFF1F4FA),
    border = Color(0xFFD9E1EC),
    primary = Color(0xFF033868),
    primaryActive = Color(0xFF0A4A85),
    onPrimary = Color(0xFFFFFFFF),
    accent = Color(0xFFFF7A00),
    text = Color(0xFF021430),
    textMuted = Color(0xFF4E6076),
    textDisabled = Color(0xFF76889C),
    success = Color(0xFF1F7A4D),
    danger = Color(0xFFC62F33),
    mapBackground = Color(0xFFE9EEF6),
    mapStreet = Color(0xFFFFFFFF),
    mapRiver = Color(0xFFC9DCF0),
    mapDotLabel = Color(0xFFFFFFFF),
)

internal val LocalMaalsiPalette = compositionLocalOf<MaalsiPalette> {
    error("No MaalsiPalette provided — wrap the UI in BlackoutTheme")
}

/**
 * Token facade. Getters are composable read-only: they resolve against the
 * current palette, so every existing `BlackoutColors.X` usage keeps working
 * and follows the system theme automatically.
 */
object BlackoutColors {
    val BgTop: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.bgTop

    val BgBottom: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.bgBottom

    val Surface: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.surface

    val SurfaceRaised: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.surfaceRaised

    val Border: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.border

    val Primary: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.primary

    val PrimaryActive: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.primaryActive

    val OnPrimary: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.onPrimary

    val Accent: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.accent

    val Text: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.text

    val TextMuted: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.textMuted

    val TextDisabled: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.textDisabled

    val Success: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.success

    val Danger: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.danger

    val MapBackground: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.mapBackground

    val MapStreet: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.mapStreet

    val MapRiver: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.mapRiver

    val MapDotLabel: Color
        @Composable @androidx.compose.runtime.ReadOnlyComposable
        get() = LocalMaalsiPalette.current.mapDotLabel
}

/** Follows the system light/dark setting (P3 point 1). */
@Composable
fun BlackoutTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    val palette = if (darkTheme) DarkPalette else LightPalette
    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.primary,
            onPrimary = palette.onPrimary,
            primaryContainer = palette.surfaceRaised,
            onPrimaryContainer = palette.text,
            secondary = palette.textMuted,
            onSecondary = palette.text,
            secondaryContainer = palette.surfaceRaised,
            onSecondaryContainer = palette.textMuted,
            background = palette.bgBottom,
            onBackground = palette.text,
            surface = palette.surface,
            onSurface = palette.text,
            surfaceVariant = palette.surfaceRaised,
            onSurfaceVariant = palette.textMuted,
            outline = palette.border,
            outlineVariant = palette.border,
            // Never red in this app: critical/attention states render in orange.
            error = palette.accent,
            onError = palette.onPrimary,
        )
    } else {
        lightColorScheme(
            primary = palette.primary,
            onPrimary = palette.onPrimary,
            primaryContainer = Color(0xFFD6E2F0),
            onPrimaryContainer = palette.text,
            secondary = palette.textMuted,
            onSecondary = palette.text,
            secondaryContainer = palette.surfaceRaised,
            onSecondaryContainer = palette.textMuted,
            background = palette.bgBottom,
            onBackground = palette.text,
            surface = palette.surface,
            onSurface = palette.text,
            surfaceVariant = palette.surfaceRaised,
            onSurfaceVariant = palette.textMuted,
            outline = palette.border,
            outlineVariant = palette.border,
            error = palette.accent,
            onError = palette.onPrimary,
        )
    }
    CompositionLocalProvider(LocalMaalsiPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography(),
            content = content,
        )
    }
}

/** Full-screen background gradient (navy in dark, soft blue-grey in light). */
@Composable
fun ScreenBackground(content: @Composable () -> Unit) {
    val palette = LocalMaalsiPalette.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(palette.bgTop, palette.bgBottom)
                )
            )
    ) {
        content()
    }
}