package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val ColorErrorText = androidx.compose.ui.graphics.Color(0xFFFFB4B8)

private val PulsoDarkColorScheme = darkColorScheme(
    primary = CrimsonCore,
    onPrimary = SmokeWhite,
    primaryContainer = CrimsonContainer,
    onPrimaryContainer = CrimsonOnContainer,
    secondary = CrimsonGlow,
    onSecondary = SmokeWhite,
    secondaryContainer = ElevatedSlate,
    onSecondaryContainer = SmokeWhite,
    tertiary = StatusWarning,
    onTertiary = ObsidianBg,
    tertiaryContainer = StatusWarningContainer,
    onTertiaryContainer = StatusWarning,
    background = ObsidianBg,
    onBackground = SmokeWhite,
    surface = CharcoalSurface,
    onSurface = SmokeWhite,
    surfaceVariant = ElevatedSlate,
    onSurfaceVariant = SilverGray,
    surfaceContainerLowest = ObsidianBg,
    surfaceContainerLow = CharcoalSurface,
    surfaceContainer = CharcoalSurface,
    surfaceContainerHigh = ElevatedSlate,
    surfaceContainerHighest = CardPressed,
    outline = HairlineBorder,
    outlineVariant = HairlineBorder,
    error = StatusError,
    onError = SmokeWhite,
    errorContainer = StatusErrorContainer,
    onErrorContainer = ColorErrorText
)

val PulsoShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun PulsoMediaTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = PulsoDarkColorScheme,
        typography = Typography,
        shapes = PulsoShapes,
        content = content
    )
}
