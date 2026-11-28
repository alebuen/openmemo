package com.openmemo.glasses.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val HudGreen = Color(0xFF00E676)
val HudGreenDim = Color(0xFF00A152)
val BgDark = Color(0xFF0A0E12)
val SurfaceDark = Color(0xFF131A22)
val SurfaceCard = Color(0xFF1A232E)
val TextPrimary = Color(0xFFEAF2F8)
val TextMuted = Color(0xFF8FA3B8)
val DangerRed = Color(0xFFFF5252)
val WarnAmber = Color(0xFFFFB74D)

private val OpenMemoColors = darkColorScheme(
    primary = HudGreen,
    onPrimary = Color(0xFF00210E),
    primaryContainer = Color(0xFF0A3820),
    onPrimaryContainer = HudGreen,
    secondary = Color(0xFF40C4FF),
    onSecondary = Color(0xFF001F2A),
    background = BgDark,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceCard,
    onSurfaceVariant = TextMuted,
    error = DangerRed
)

@Composable
fun OpenMemoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OpenMemoColors,
        content = content
    )
}
