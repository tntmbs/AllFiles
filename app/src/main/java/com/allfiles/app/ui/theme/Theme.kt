package com.allfiles.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.allfiles.app.data.ThemeMode

// Brand palette: vivid indigo/violet with a warm coral accent. Used on every Android version (no wallpaper
// colours), so the app always looks the same and stays colourful.
private val LightColors = lightColorScheme(
    primary = Color(0xFF5B4BDB),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFE4DFFF),
    onPrimaryContainer = Color(0xFF1A0F6B),
    secondary = Color(0xFF00897B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCDF3EE),
    onSecondaryContainer = Color(0xFF00201C),
    tertiary = Color(0xFFFF6B4A),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDBD1),
    onTertiaryContainer = Color(0xFF3B0A00),
    background = Color(0xFFF6F5FF),
    onBackground = Color(0xFF1B1A26),
    surface = Color(0xFFF6F5FF),
    onSurface = Color(0xFF1B1A26),
    surfaceVariant = Color(0xFFE5E1F4),
    onSurfaceVariant = Color(0xFF474459),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFEFEDFB),
    surfaceContainerHigh = Color(0xFFE9E6F8),
    surfaceContainerHighest = Color(0xFFE3E0F4),
    outline = Color(0xFF787590),
    outlineVariant = Color(0xFFCAC5DE),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB8AEFF),
    onPrimary = Color(0xFF2A1A9E),
    primaryContainer = Color(0xFF4335C2),
    onPrimaryContainer = Color(0xFFE4DFFF),
    secondary = Color(0xFF5FDBC9),
    onSecondary = Color(0xFF003731),
    secondaryContainer = Color(0xFF005048),
    onSecondaryContainer = Color(0xFFCDF3EE),
    tertiary = Color(0xFFFF9B80),
    onTertiary = Color(0xFF5F1500),
    tertiaryContainer = Color(0xFF8A2A10),
    onTertiaryContainer = Color(0xFFFFDBD1),
    background = Color(0xFF12111C),
    onBackground = Color(0xFFE6E2F2),
    surface = Color(0xFF12111C),
    onSurface = Color(0xFFE6E2F2),
    surfaceVariant = Color(0xFF474459),
    onSurfaceVariant = Color(0xFFC9C4DC),
    surfaceContainerLowest = Color(0xFF0D0C16),
    surfaceContainerLow = Color(0xFF1B1A27),
    surfaceContainer = Color(0xFF1F1E2C),
    surfaceContainerHigh = Color(0xFF2A2937),
    surfaceContainerHighest = Color(0xFF353342),
    outline = Color(0xFF928FA7),
    outlineVariant = Color(0xFF474459),
)

/** Rounder corners everywhere: friendlier and more modern than the defaults. */
private val AppShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

/** Bolder headings; body text stays as Material's default. */
private val AppTypography = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(fontWeight = FontWeight.ExtraBold),
        headlineLarge = t.headlineLarge.copy(fontWeight = FontWeight.ExtraBold),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.Bold),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold),
    )
}

/** Colours for syntax highlighting, tuned for light and dark backgrounds. */
@Immutable
data class CodeColors(
    val keyword: Color,
    val string: Color,
    val comment: Color,
    val number: Color,
    val tag: Color,
    val attribute: Color,
    val key: Color,
    val lineNumber: Color,
    val searchMatch: Color,
)

private val LightCode = CodeColors(
    keyword = Color(0xFF0033B3), string = Color(0xFF067D17), comment = Color(0xFF8C8C8C),
    number = Color(0xFF1750EB), tag = Color(0xFF0033B3), attribute = Color(0xFF871094), key = Color(0xFF871094),
    lineNumber = Color(0xFF9AA0A6), searchMatch = Color(0x66FFD54F),
)
private val DarkCode = CodeColors(
    keyword = Color(0xFFCF8E6D), string = Color(0xFF6AAB73), comment = Color(0xFF7A7E85),
    number = Color(0xFF2AACB8), tag = Color(0xFFD5B778), attribute = Color(0xFFC77DBB), key = Color(0xFFC77DBB),
    lineNumber = Color(0xFF6F737A), searchMatch = Color(0x66FFB300),
)

val LocalCodeColors = staticCompositionLocalOf { LightCode }
val LocalIsDark = staticCompositionLocalOf { false }

@Composable
fun AllFilesTheme(themeMode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val colors = if (dark) DarkColors else LightColors
    androidx.compose.runtime.CompositionLocalProvider(
        LocalCodeColors provides if (dark) DarkCode else LightCode,
        LocalIsDark provides dark,
    ) {
        MaterialTheme(colorScheme = colors, shapes = AppShapes, typography = AppTypography, content = content)
    }
}
