package com.rimon.pdf.ui

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.rimon.pdf.Prefs

val Rimon = Color(0xFFC62839)
val RimonDark = Color(0xFF8E1526)
val RimonSoft = Color(0xFFFFDAD9)

/** Warm, high-contrast light scheme (pomegranate accent). */
private val Light = lightColorScheme(
    primary = Rimon,
    onPrimary = Color.White,
    primaryContainer = RimonSoft,
    onPrimaryContainer = Color(0xFF410008),
    secondary = Color(0xFF775653),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFDAD6),
    onSecondaryContainer = Color(0xFF2C1513),
    tertiary = Color(0xFF2E7D5B),
    background = Color(0xFFFFF8F7),
    onBackground = Color(0xFF231919),
    surface = Color(0xFFFFFBFA),
    onSurface = Color(0xFF231919),
    surfaceVariant = Color(0xFFF3DDDA),
    onSurfaceVariant = Color(0xFF534341),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFF1EF),
    surfaceContainer = Color(0xFFFBEEEC),
    surfaceContainerHigh = Color(0xFFF5E3E1),
    surfaceContainerHighest = Color(0xFFEFDDDB),
    outline = Color(0xFF857371),
    outlineVariant = Color(0xFFD8C2BF),
    error = Color(0xFFBA1A1A),
)

/** Deep warm dark scheme — light content on dark surfaces, softened accent. */
private val Dark = darkColorScheme(
    primary = Color(0xFFFFB3B1),
    onPrimary = Color(0xFF680013),
    primaryContainer = RimonDark,
    onPrimaryContainer = Color(0xFFFFDAD9),
    secondary = Color(0xFFE7BDB9),
    onSecondary = Color(0xFF442927),
    secondaryContainer = Color(0xFF5D3F3D),
    onSecondaryContainer = Color(0xFFFFDAD7),
    tertiary = Color(0xFF8CD5B0),
    background = Color(0xFF181213),
    onBackground = Color(0xFFF0DEDD),
    surface = Color(0xFF1E1718),
    onSurface = Color(0xFFF0DEDD),
    surfaceVariant = Color(0xFF4A3D3C),
    onSurfaceVariant = Color(0xFFD8C2BF),
    surfaceContainerLowest = Color(0xFF130D0E),
    surfaceContainerLow = Color(0xFF221A1B),
    surfaceContainer = Color(0xFF261E1F),
    surfaceContainerHigh = Color(0xFF312828),
    surfaceContainerHighest = Color(0xFF3C3233),
    outline = Color(0xFFA08C8A),
    outlineVariant = Color(0xFF534341),
    error = Color(0xFFFFB4AB),
)

/** Applies the app-theme preference to AppCompat (status bars, window background, isSystemInDarkTheme). */
fun applyNightMode() {
    AppCompatDelegate.setDefaultNightMode(
        when (Prefs.appTheme) {
            "LIGHT" -> AppCompatDelegate.MODE_NIGHT_NO
            "DARK" -> AppCompatDelegate.MODE_NIGHT_YES
            else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
    )
}

@Composable
fun isAppDark(): Boolean = isSystemInDarkTheme()

@Composable
fun RimonTheme(content: @Composable () -> Unit) {
    val scheme = if (isAppDark()) Dark else Light
    MaterialTheme(
        colorScheme = scheme,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp)
        )
    ) {
        // Default content colour everywhere, so nothing falls back to black on dark surfaces.
        CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
    }
}
