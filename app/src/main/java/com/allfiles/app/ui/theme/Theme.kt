package com.allfiles.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.allfiles.app.data.ThemeMode

// Default palette (used when Material You dynamic colour is not available): deep teal + warm amber.
private val LightColors = lightColorScheme(
    primary = Color(0xFF006A6A),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF9CF1F0),
    onPrimaryContainer = Color(0xFF002020),
    secondary = Color(0xFF4A6363),
    secondaryContainer = Color(0xFFCCE8E7),
    onSecondaryContainer = Color(0xFF051F1F),
    tertiary = Color(0xFF8B5000),
    tertiaryContainer = Color(0xFFFFDCBE),
    onTertiaryContainer = Color(0xFF2C1600),
    background = Color(0xFFF7FAF9),
    surface = Color(0xFFF7FAF9),
    surfaceVariant = Color(0xFFDAE5E4),
    onSurfaceVariant = Color(0xFF3F4948),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF80D5D4),
    onPrimary = Color(0xFF003737),
    primaryContainer = Color(0xFF004F4F),
    onPrimaryContainer = Color(0xFF9CF1F0),
    secondary = Color(0xFFB0CCCB),
    secondaryContainer = Color(0xFF324B4B),
    onSecondaryContainer = Color(0xFFCCE8E7),
    tertiary = Color(0xFFFFB870),
    tertiaryContainer = Color(0xFF693C00),
    onTertiaryContainer = Color(0xFFFFDCBE),
    background = Color(0xFF0F1414),
    surface = Color(0xFF0F1414),
    surfaceVariant = Color(0xFF3F4948),
    onSurfaceVariant = Color(0xFFBEC9C8),
)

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
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> DarkColors
        else -> LightColors
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalCodeColors provides if (dark) DarkCode else LightCode,
        LocalIsDark provides dark,
    ) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}
