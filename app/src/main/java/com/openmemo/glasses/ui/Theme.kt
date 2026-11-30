package com.openmemo.glasses.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// "Golden hour": one warm amber accent over warm neutral darks.
val Accent = Color(0xFFEEA765)
val AccentDeep = Color(0xFFD9843F)
val AccentSoft = Color(0x1FEEA765)
val OnAccent = Color(0xFF1A0F06)
val BgDark = Color(0xFF100E0D)
val SurfaceDark = Color(0xFF1A1715)
val SurfaceCard = Color(0xFF1A1715)
val CardRaised = Color(0xFF221E1B)
val CardLine = Color(0x0FFFFFFF)
val TextPrimary = Color(0xFFF6F0EA)
val TextMuted = Color(0xFF9A8F86)
val TextFaint = Color(0xFF625951)
val DangerRed = Color(0xFFE5484D)
val WarnAmber = Color(0xFFF2C94C)

private val OpenMemoColors = darkColorScheme(
    primary = Accent,
    onPrimary = OnAccent,
    primaryContainer = AccentSoft,
    onPrimaryContainer = Accent,
    secondary = Accent,
    onSecondary = OnAccent,
    secondaryContainer = CardRaised,
    onSecondaryContainer = TextPrimary,
    background = BgDark,
    onBackground = TextPrimary,
    surface = SurfaceDark,
    onSurface = TextPrimary,
    surfaceVariant = CardRaised,
    onSurfaceVariant = TextMuted,
    surfaceContainerHigh = SurfaceCard,
    surfaceContainerHighest = CardRaised,
    surfaceContainerLow = SurfaceCard,
    outline = TextFaint,
    outlineVariant = CardLine,
    error = DangerRed
)

@Composable
fun OpenMemoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = OpenMemoColors,
        content = content
    )
}
