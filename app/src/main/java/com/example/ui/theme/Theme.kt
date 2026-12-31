package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val TexturedMonochromeScheme = darkColorScheme(
    primary = AlabasterInk,
    onPrimary = ObsidianCharcoal,
    primaryContainer = BrushedSlate,
    onPrimaryContainer = AlabasterInk,
    secondary = SilverChalk,
    onSecondary = ObsidianCharcoal,
    secondaryContainer = ElevatedAsh,
    onSecondaryContainer = SilverChalk,
    tertiary = StoneGray,
    onTertiary = ObsidianCharcoal,
    tertiaryContainer = DarkroomSurface,
    onTertiaryContainer = SilverChalk,
    background = ObsidianCharcoal,
    onBackground = AlabasterInk,
    surface = MatteGraphite,
    onSurface = AlabasterInk,
    surfaceVariant = DarkroomSurface,
    onSurfaceVariant = StoneGray,
    surfaceContainerLowest = CarbonShadow,
    surfaceContainerLow = ObsidianCharcoal,
    surfaceContainer = MatteGraphite,
    surfaceContainerHigh = DarkroomSurface,
    surfaceContainerHighest = ElevatedAsh,
    outline = HairlineInk,
    outlineVariant = BrushedSlate,
    error = DangerCharcoal,
    onError = ObsidianCharcoal,
    errorContainer = DangerContainer,
    onErrorContainer = AlabasterInk
)

val GrainCutShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp)
)

@Composable
fun GrainCutTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = TexturedMonochromeScheme,
        typography = GrainCutTypography,
        shapes = GrainCutShapes,
        content = content
    )
}
