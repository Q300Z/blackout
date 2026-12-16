package com.maalsi.blackout.app.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/** MAALSI design tokens — dark mode only. Source: .stitch/DESIGN.md */
object BlackoutColors {
    val BgTop = Color(0xFF033868)
    val BgBottom = Color(0xFF021430)
    val Surface = Color(0xFF0A2748)
    val SurfaceRaised = Color(0xFF0E3260)
    val Border = Color(0xFF1E4A7E)
    val Primary = Color(0xFFFF7A00)
    val PrimaryActive = Color(0xFFFF8C26)
    val OnPrimary = Color(0xFFFFFFFF)
    val Text = Color(0xFFFFFFFF)
    val TextMuted = Color(0xFF9FB6D4)
    val TextDisabled = Color(0xFF5C7492)
    val Success = Color(0xFF4CAF7D)

    /** Critical severity (P2 mesh alerts). */
    val Danger = Color(0xFFE5484D)
}

@Composable
fun BlackoutTheme(content: @Composable () -> Unit) {
    val colorScheme = darkColorScheme(
        primary = BlackoutColors.Primary,
        onPrimary = BlackoutColors.OnPrimary,
        primaryContainer = BlackoutColors.SurfaceRaised,
        onPrimaryContainer = BlackoutColors.Text,
        secondary = BlackoutColors.TextMuted,
        onSecondary = BlackoutColors.Text,
        secondaryContainer = BlackoutColors.SurfaceRaised,
        onSecondaryContainer = BlackoutColors.TextMuted,
        background = BlackoutColors.BgBottom,
        onBackground = BlackoutColors.Text,
        surface = BlackoutColors.Surface,
        onSurface = BlackoutColors.Text,
        surfaceVariant = BlackoutColors.SurfaceRaised,
        onSurfaceVariant = BlackoutColors.TextMuted,
        outline = BlackoutColors.Border,
        outlineVariant = BlackoutColors.Border,
        // Never red in this app: critical/attention states render in orange.
        error = BlackoutColors.Primary,
        onError = BlackoutColors.OnPrimary,
    )
    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography(),
        content = content,
    )
}

/** Full-screen navy gradient background (#033868 → #021430). */
@Composable
fun ScreenBackground(content: @Composable () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(BlackoutColors.BgTop, BlackoutColors.BgBottom)
                )
            )
    ) {
        content()
    }
}