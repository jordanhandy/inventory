package com.inventory.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.inventory.app.R

internal val CatalogicLightColors: ColorScheme = lightColorScheme(
    primary = Color(0xFF1E45C8),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE6ECFC),
    onPrimaryContainer = Color(0xFF16349A),
    inversePrimary = Color(0xFF8FAAFF),
    secondary = Color(0xFF4A5568),
    onSecondary = Color(0xFFF2F4F7),
    secondaryContainer = Color(0xFFE6ECFC),
    onSecondaryContainer = Color(0xFF16349A),
    tertiary = Color(0xFF4A5568),
    onTertiary = Color(0xFFF2F4F7),
    tertiaryContainer = Color(0xFFFFCE1F),
    onTertiaryContainer = Color(0xFF101828),
    background = Color(0xFFF2F4F7),
    onBackground = Color(0xFF101828),
    surface = Color(0xFFF2F4F7),
    onSurface = Color(0xFF101828),
    surfaceVariant = Color(0xFFE6E9F0),
    onSurfaceVariant = Color(0xFF4A5568),
    surfaceTint = Color(0xFFF2F4F7),
    inverseSurface = Color(0xFF101828),
    inverseOnSurface = Color(0xFFFFFFFF),
    error = Color(0xFFB42318),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFDECEB),
    onErrorContainer = Color(0xFFB42318),
    outline = Color(0xFF7A8598),
    outlineVariant = Color(0xFFD9DEE7),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFF2F4F7),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFFFFFFF),
    surfaceContainerHighest = Color(0xFFFFFFFF),
)

internal val CatalogicDarkColors: ColorScheme = darkColorScheme(
    primary = Color(0xFF8FAAFF),
    onPrimary = Color(0xFF0D1117),
    primaryContainer = Color(0xFF1B2C66),
    onPrimaryContainer = Color(0xFFFFFFFF),
    inversePrimary = Color(0xFF1E45C8),
    secondary = Color(0xFFA9B4C4),
    onSecondary = Color(0xFF0D1117),
    secondaryContainer = Color(0xFF1B2C66),
    onSecondaryContainer = Color(0xFFFFFFFF),
    tertiary = Color(0xFFA9B4C4),
    onTertiary = Color(0xFF0D1117),
    tertiaryContainer = Color(0xFFFFCE1F),
    onTertiaryContainer = Color(0xFF101828),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFEEF2F8),
    surface = Color(0xFF0D1117),
    onSurface = Color(0xFFEEF2F8),
    surfaceVariant = Color(0xFF2A3444),
    onSurfaceVariant = Color(0xFFA9B4C4),
    surfaceTint = Color(0xFF0D1117),
    inverseSurface = Color(0xFFEEF2F8),
    inverseOnSurface = Color(0xFF0D1117),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF0D1117),
    errorContainer = Color(0xFF3A1A18),
    onErrorContainer = Color(0xFFFFB4AB),
    outline = Color(0xFF6B7A90),
    outlineVariant = Color(0xFF2A3444),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF161D27),
    surfaceDim = Color(0xFF0D1117),
    surfaceContainerLowest = Color(0xFF161D27),
    surfaceContainerLow = Color(0xFF161D27),
    surfaceContainer = Color(0xFF161D27),
    surfaceContainerHigh = Color(0xFF161D27),
    surfaceContainerHighest = Color(0xFF161D27),
)

val DisplayFont = FontFamily(
    Font(R.font.bricolage_semibold, FontWeight.SemiBold),
    Font(R.font.bricolage_bold, FontWeight.Bold),
)

val SansFont = FontFamily(
    Font(R.font.plex_sans_regular, FontWeight.Normal),
    Font(R.font.plex_sans_medium, FontWeight.Medium),
    Font(R.font.plex_sans_semibold, FontWeight.SemiBold),
)

val MonoFont = FontFamily(
    Font(R.font.plex_mono_medium, FontWeight.Medium),
    Font(R.font.plex_mono_semibold, FontWeight.SemiBold),
)

/** Asset IDs, location headings and currency codes. */
val MonoTag = TextStyle(fontFamily = MonoFont, fontWeight = FontWeight.SemiBold, fontSize = 12.sp, lineHeight = 16.sp)

val InventoryTypography = Typography(
    displayLarge = TextStyle(fontFamily = DisplayFont, fontWeight = FontWeight.Bold, fontSize = 57.sp, lineHeight = 64.sp),
    displayMedium = TextStyle(fontFamily = DisplayFont, fontWeight = FontWeight.Bold, fontSize = 45.sp, lineHeight = 52.sp),
    displaySmall = TextStyle(fontFamily = DisplayFont, fontWeight = FontWeight.Bold, fontSize = 38.sp, lineHeight = 44.sp),
    headlineLarge = TextStyle(fontFamily = DisplayFont, fontWeight = FontWeight.Bold, fontSize = 32.sp, lineHeight = 38.sp),
    headlineMedium = TextStyle(fontFamily = DisplayFont, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp),
    headlineSmall = TextStyle(fontFamily = DisplayFont, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 24.sp),
    titleLarge = TextStyle(fontFamily = DisplayFont, fontWeight = FontWeight.Bold, fontSize = 28.sp, lineHeight = 34.sp),
    titleMedium = TextStyle(fontFamily = SansFont, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontFamily = SansFont, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = SansFont, fontWeight = FontWeight.Normal, fontSize = 15.sp, lineHeight = 22.sp),
    bodyMedium = TextStyle(fontFamily = SansFont, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = SansFont, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontFamily = SansFont, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp),
    labelMedium = TextStyle(fontFamily = SansFont, fontWeight = FontWeight.Medium, fontSize = 12.sp, lineHeight = 16.sp, fontFeatureSettings = "tnum"),
    labelSmall = TextStyle(fontFamily = SansFont, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 14.sp, fontFeatureSettings = "tnum"),
)

val InventoryShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(18.dp),
)

@Composable
fun InventoryTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor -> LocalContext.current.let { if (darkTheme) dynamicDarkColorScheme(it) else dynamicLightColorScheme(it) }
        darkTheme -> CatalogicDarkColors
        else -> CatalogicLightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = InventoryTypography,
        shapes = InventoryShapes,
        content = content,
    )
}
