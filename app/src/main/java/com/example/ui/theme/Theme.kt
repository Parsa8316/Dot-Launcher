package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val DotHomeColorScheme = darkColorScheme(
    primary = PureWhite,
    onPrimary = AmoledBlack,
    primaryContainer = SurfaceContainerHighDark,
    onPrimaryContainer = PureWhite,
    secondary = NothingRed,
    onSecondary = PureWhite,
    secondaryContainer = NothingRedContainer,
    onSecondaryContainer = PureWhite,
    tertiary = MutedSilver,
    onTertiary = AmoledBlack,
    background = AmoledBlack,
    onBackground = PureWhite,
    surface = AmoledBlack,
    onSurface = PureWhite,
    surfaceVariant = SurfaceElevatedDark,
    onSurfaceVariant = MutedSilver,
    surfaceContainerLowest = AmoledBlack,
    surfaceContainerLow = SurfaceElevatedDark,
    surfaceContainer = SurfaceContainerDark,
    surfaceContainerHigh = SurfaceContainerHighDark,
    outline = StructuralHairline,
    outlineVariant = SubtleDotGrid,
    error = NothingRed,
    onError = PureWhite
)

private val DotHomeShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun DotHomeTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = DotHomeColorScheme,
        typography = DotHomeTypography,
        shapes = DotHomeShapes,
        content = content
    )
}
