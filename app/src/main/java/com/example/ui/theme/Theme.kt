package com.example.ui.theme

import android.content.Context
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.model.AccentPalette
import com.example.model.ThemeMode

private fun buildDarkPaletteScheme(
    accent: Color,
    onAccent: Color,
    accentContainer: Color,
    onAccentContainer: Color
): ColorScheme = darkColorScheme(
    primary = PureWhite,
    onPrimary = AmoledBlack,
    primaryContainer = SurfaceContainerHighDark,
    onPrimaryContainer = PureWhite,
    secondary = accent,
    onSecondary = onAccent,
    secondaryContainer = accentContainer,
    onSecondaryContainer = onAccentContainer,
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

private fun buildLightPaletteScheme(
    accent: Color,
    onAccent: Color,
    accentContainer: Color,
    onAccentContainer: Color
): ColorScheme = lightColorScheme(
    primary = InkBlack,
    onPrimary = PaperSurface,
    primaryContainer = PaperContainerHigh,
    onPrimaryContainer = InkBlack,
    secondary = accent,
    onSecondary = onAccent,
    secondaryContainer = accentContainer,
    onSecondaryContainer = onAccentContainer,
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

private val DarkRedScheme = buildDarkPaletteScheme(
    accent = NothingRed,
    onAccent = PureWhite,
    accentContainer = NothingRedContainerDark,
    onAccentContainer = PureWhite
)

private val DarkBlueScheme = buildDarkPaletteScheme(
    accent = ElectricBlueDark,
    onAccent = PureWhite,
    accentContainer = ElectricBlueContainerDark,
    onAccentContainer = PureWhite
)

private val DarkAmberScheme = buildDarkPaletteScheme(
    accent = SoftAmberDark,
    onAccent = InkBlack,
    accentContainer = SoftAmberContainerDark,
    onAccentContainer = PureWhite
)

private val LightRedScheme = buildLightPaletteScheme(
    accent = NothingRed,
    onAccent = PureWhite,
    accentContainer = NothingRedContainerLight,
    onAccentContainer = NothingRed
)

private val LightBlueScheme = buildLightPaletteScheme(
    accent = ElectricBlueLight,
    onAccent = PureWhite,
    accentContainer = ElectricBlueContainerLight,
    onAccentContainer = ElectricBlueLight
)

private val LightAmberScheme = buildLightPaletteScheme(
    accent = SoftAmberLight,
    onAccent = PureWhite,
    accentContainer = SoftAmberContainerLight,
    onAccentContainer = SoftAmberLight
)

private val DotLauncherShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

fun supportsDynamicColor(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
    sdkInt >= Build.VERSION_CODES.S

/**
 * Computes a lightweight fingerprint of the current Android 12+ Material You system palette.
 * Returns 0 on API < 31. Used on Activity resume/configuration changes so wallpaper updates
 * refresh Dynamic Color immediately without polling or unnecessary recompositions.
 */
fun readDynamicColorSignature(context: Context): Int {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0
    return runCatching {
        val accent1 = ContextCompat.getColor(context, android.R.color.system_accent1_500)
        val neutral1 = ContextCompat.getColor(context, android.R.color.system_neutral1_900)
        accent1 xor (neutral1 shl 1)
    }.getOrDefault(0)
}

fun accentPreviewColor(palette: AccentPalette, isDark: Boolean): Color = when (palette) {
    AccentPalette.NOTHING_RED -> NothingRed
    AccentPalette.ELECTRIC_BLUE -> if (isDark) ElectricBlueDark else ElectricBlueLight
    AccentPalette.SOFT_AMBER -> if (isDark) SoftAmberDark else SoftAmberLight
}

fun resolveLauncherColorScheme(
    useDarkTheme: Boolean,
    accentPalette: AccentPalette,
    useDynamicColor: Boolean,
    context: Context,
    isDynamicSupported: Boolean = supportsDynamicColor()
): ColorScheme {
    if (useDynamicColor && isDynamicSupported && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val dynamic = if (useDarkTheme) {
            dynamicDarkColorScheme(context)
        } else {
            dynamicLightColorScheme(context)
        }
        return if (useDarkTheme) {
            dynamic.copy(
                primary = PureWhite,
                onPrimary = AmoledBlack,
                secondary = dynamic.primary,
                onSecondary = dynamic.onPrimary,
                secondaryContainer = dynamic.primaryContainer,
                onSecondaryContainer = dynamic.onPrimaryContainer,
                background = AmoledBlack,
                onBackground = PureWhite,
                surface = AmoledBlack,
                onSurface = PureWhite,
                surfaceContainerLowest = AmoledBlack
            )
        } else {
            dynamic.copy(
                primary = InkBlack,
                onPrimary = PaperSurface,
                secondary = dynamic.primary,
                onSecondary = dynamic.onPrimary,
                secondaryContainer = dynamic.primaryContainer,
                onSecondaryContainer = dynamic.onPrimaryContainer
            )
        }
    }

    return if (useDarkTheme) {
        when (accentPalette) {
            AccentPalette.NOTHING_RED -> DarkRedScheme
            AccentPalette.ELECTRIC_BLUE -> DarkBlueScheme
            AccentPalette.SOFT_AMBER -> DarkAmberScheme
        }
    } else {
        when (accentPalette) {
            AccentPalette.NOTHING_RED -> LightRedScheme
            AccentPalette.ELECTRIC_BLUE -> LightBlueScheme
            AccentPalette.SOFT_AMBER -> LightAmberScheme
        }
    }
}

@Composable
fun DotHomeTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    accentPalette: AccentPalette = AccentPalette.NOTHING_RED,
    useDynamicColor: Boolean = false,
    dynamicColorSignature: Int = 0,
    content: @Composable () -> Unit
) {
    val useDarkTheme = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val uiMode = LocalConfiguration.current.uiMode
    val effectiveDynamicSignature = if (useDynamicColor) dynamicColorSignature else 0
    val colorScheme = remember(
        useDarkTheme,
        accentPalette,
        useDynamicColor,
        uiMode,
        effectiveDynamicSignature
    ) {
        resolveLauncherColorScheme(
            useDarkTheme = useDarkTheme,
            accentPalette = accentPalette,
            useDynamicColor = useDynamicColor,
            context = context
        )
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = DotHomeTypography,
        shapes = DotLauncherShapes,
        content = content
    )
}
