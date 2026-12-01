package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import com.example.model.ThemeMode

private val DotDarkColorScheme = darkColorScheme(
    primary = PureWhite,
    onPrimary = AmoledBlack,
    primaryContainer = SurfaceContainerHighDark,
    onPrimaryContainer = PureWhite,
    secondary = NothingRed,
    onSecondary = PureWhite,
    secondaryContainer = NothingRedContainerDark,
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

private val DotLightColorScheme = lightColorScheme(
    primary = InkBlack,
    onPrimary = PaperSurface,
    primaryContainer = PaperContainerHigh,
    onPrimaryContainer = InkBlack,
    secondary = NothingRed,
    onSecondary = PureWhite,
    secondaryContainer = NothingRedContainerLight,
    onSecondaryContainer = NothingRed,
    tertiary = InkMuted,
    onTertiary = PaperSurface,
    background = PaperOffWhite,
    onBackground = InkBlack,
    surface = PaperOffWhite,
    onSurface = InkBlack,
    surfaceVariant = PaperSurface,
    onSurfaceVariant = InkMuted,
    surfaceContainerLowest = PaperSurface,
    surfaceContainerLow = PaperOffWhite,
    surfaceContainer = PaperContainer,
    surfaceContainerHigh = PaperContainerHigh,
    outline = PaperHairline,
    outlineVariant = PaperDotGrid,
    error = NothingRed,
    onError = PureWhite
)

private val DotLauncherShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun DotHomeTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    content: @Composable () -> Unit
) {
    val useDarkTheme = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }

    MaterialTheme(
        colorScheme = if (useDarkTheme) DotDarkColorScheme else DotLightColorScheme,
        typography = DotHomeTypography,
        shapes = DotLauncherShapes,
        content = content
    )
}
