package com.betalab.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BgDark = Color(0xFF0F1419)
val SurfaceDark = Color(0xFF171F28)
val SurfaceElevated = Color(0xFF1F2A36)
val AccentOrange = Color(0xFFFF7A3D)
val AccentCyan = Color(0xFF38BDF8)
val AccentGreen = Color(0xFF22C55E)
val AccentAmber = Color(0xFFF59E0B)
val DangerRed = Color(0xFFEF4444)
val TextPrimary = Color(0xFFF1F5F9)
val TextSecondary = Color(0xFF94A3B8)
val BorderSubtle = Color(0xFF2B3948)

private val BetaLabColorScheme = darkColorScheme(
    primary = AccentOrange,
    onPrimary = Color(0xFF1A0D06),
    secondary = AccentCyan,
    onSecondary = Color(0xFF041A24),
    background = BgDark,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceElevated,
    onSurfaceVariant = TextSecondary,
    outline = BorderSubtle,
    error = DangerRed
)

@Composable
fun BetaLabTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = BetaLabColorScheme,
        content = content
    )
}
