package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val JarvisDarkColorScheme = darkColorScheme(
    primary = ArcCyan,
    onPrimary = VoidObsidian,
    primaryContainer = PanelHighlight,
    onPrimaryContainer = ArcCyan,
    secondary = PlasmaIndigo,
    onSecondary = TextPrimary,
    secondaryContainer = PanelElevated,
    onSecondaryContainer = TextPrimary,
    tertiary = PulseEmerald,
    onTertiary = VoidObsidian,
    background = VoidObsidian,
    onBackground = TextPrimary,
    surface = DeepSpace,
    onSurface = TextPrimary,
    surfaceVariant = PanelSurface,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = VoidObsidian,
    surfaceContainerLow = DeepSpace,
    surfaceContainer = PanelSurface,
    surfaceContainerHigh = PanelElevated,
    surfaceContainerHighest = PanelHighlight,
    outline = HairlineBorder,
    outlineVariant = SubtleDivider,
    error = SignalCoral,
    onError = VoidObsidian
)

val JarvisShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun JarvisTheme(
    content: @Composable () -> Unit
) {
    // Jarvis intentionally commits to its signature dark futuristic HUD aesthetic.
    MaterialTheme(
        colorScheme = JarvisDarkColorScheme,
        typography = JarvisTypography,
        shapes = JarvisShapes,
        content = content
    )
}
