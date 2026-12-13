package com.goeh8080.prism.android.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val PrismViolet = Color(0xFF7C6CFF)
val PrismTeal = Color(0xFF34C3B5)

private val Dark = darkColorScheme(
    primary = Color(0xFFA99FFF), onPrimary = Color(0xFF1B1446),
    primaryContainer = Color(0xFF2E2766), onPrimaryContainer = Color(0xFFE4E0FF),
    secondary = PrismTeal, onSecondary = Color(0xFF00201D),
    secondaryContainer = Color(0xFF123E3A), onSecondaryContainer = Color(0xFFB8F2EA),
    background = Color(0xFF0F1117), onBackground = Color(0xFFE6E7EE),
    surface = Color(0xFF0F1117), onSurface = Color(0xFFE6E7EE),
    surfaceVariant = Color(0xFF232634), onSurfaceVariant = Color(0xFFB9BCCB),
    surfaceContainer = Color(0xFF181B24), surfaceContainerHigh = Color(0xFF1F2230), surfaceContainerHighest = Color(0xFF272A39),
    outline = Color(0xFF4A4E61), outlineVariant = Color(0xFF2E3242),
    error = Color(0xFFFF8A80), onError = Color(0xFF3B0907), errorContainer = Color(0xFF5C1712), onErrorContainer = Color(0xFFFFDAD5),
)

private val Light = lightColorScheme(
    primary = Color(0xFF5B4BE0), onPrimary = Color.White,
    primaryContainer = Color(0xFFE6E2FF), onPrimaryContainer = Color(0xFF1B1446),
    secondary = Color(0xFF00897B), onSecondary = Color.White,
    secondaryContainer = Color(0xFFCDF3EE), onSecondaryContainer = Color(0xFF00201D),
    background = Color(0xFFF6F6FB), onBackground = Color(0xFF181A22),
    surface = Color(0xFFF6F6FB), onSurface = Color(0xFF181A22),
    surfaceVariant = Color(0xFFE5E6EF), onSurfaceVariant = Color(0xFF4A4D5C),
    surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFF0F0F7), surfaceContainerHighest = Color(0xFFE8E8F1),
    outline = Color(0xFF7B7F92), outlineVariant = Color(0xFFD5D7E2),
    error = Color(0xFFC62828), onError = Color.White, errorContainer = Color(0xFFFFDAD5), onErrorContainer = Color(0xFF410002),
)

private val base = Typography()
private val PrismType = base.copy(
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.Medium),
)

@Composable
fun PrismTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) Dark else Light, typography = PrismType, content = content)
}

val Mono = TextStyle(fontFeatureSettings = "tnum")
