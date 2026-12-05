package com.example.ui.theme

import androidx.compose.ui.graphics.Color
import kotlin.math.absoluteValue

// Pure AMOLED Black & Nothing-Inspired Minimal Dot-Matrix Palette (Dark)
val AmoledBlack = Color(0xFF000000)
val SurfaceElevatedDark = Color(0xFF0C0C0C)
val SurfaceContainerDark = Color(0xFF141414)
val SurfaceContainerHighDark = Color(0xFF1E1E1E)

val PureWhite = Color(0xFFFFFFFF)
val MutedSilver = Color(0xFFA3A3A3)
val DimGraphite = Color(0xFF525252)
val StructuralHairline = Color(0xFF262626)
val SubtleDotGrid = Color(0xFF1A1A1A)

// Minimalist Monochrome Paper Palette (Light)
val PaperOffWhite = Color(0xFFF4F4F1)
val PaperSurface = Color(0xFFFFFFFF)
val PaperContainer = Color(0xFFE9E9E4)
val PaperContainerHigh = Color(0xFFDDDDD7)
val InkBlack = Color(0xFF0B0B0B)
val InkMuted = Color(0xFF595959)
val PaperHairline = Color(0xFFD2D2CC)
val PaperDotGrid = Color(0xFFE0E0D9)

// Nothing-Inspired Signature Red Accent
val NothingRed = Color(0xFFD71921)
val NothingRedContainerDark = Color(0xFF330608)
val NothingRedContainerLight = Color(0xFFFCE4E5)
val NothingRedMuted = Color(0xFF8C1015)

// Electric Blue Accent
val ElectricBlueDark = Color(0xFF3B82F6)
val ElectricBlueLight = Color(0xFF1D4ED8)
val ElectricBlueContainerDark = Color(0xFF0B2244)
val ElectricBlueContainerLight = Color(0xFFDBEAFE)

// Soft Amber Accent
val SoftAmberDark = Color(0xFFF59E0B)
val SoftAmberLight = Color(0xFFB45309)
val SoftAmberContainerDark = Color(0xFF362205)
val SoftAmberContainerLight = Color(0xFFFEF3C7)

// Stable, high-contrast deterministic fallback palette for missing app icons
val FallbackIconPalette: List<Color> = listOf(
    Color(0xFF2E5EAA), // Cobalt Slate
    Color(0xFF2A7F62), // Deep Sage
    Color(0xFFB55D2B), // Terracotta
    Color(0xFF6B4E9B), // Muted Plum
    Color(0xFF1E7B85), // Petrol Teal
    Color(0xFF9C4146), // Brick Crimson
    Color(0xFF7D6B2D), // Warm Ochre
    Color(0xFF455A64)  // Steel Graphite
)

fun fallbackColorForPackage(packageName: String): Color {
    val index = packageName.hashCode().absoluteValue % FallbackIconPalette.size
    return FallbackIconPalette[index]
}
