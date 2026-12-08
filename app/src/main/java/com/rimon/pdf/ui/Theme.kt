package com.rimon.pdf.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import com.rimon.pdf.Prefs

val Rimon = Color(0xFFC62839)
val RimonDark = Color(0xFF8E1526)
val RimonSoft = Color(0xFFFFDAD9)

private val Light = lightColorScheme(
    primary = Rimon,
    onPrimary = Color.White,
    primaryContainer = RimonSoft,
    onPrimaryContainer = Color(0xFF410008),
    secondary = Color(0xFF775653),
    secondaryContainer = Color(0xFFFFDAD6),
    tertiary = Color(0xFF2E7D5B),
    background = Color(0xFFFFF8F7),
    surface = Color(0xFFFFF8F7),
    surfaceVariant = Color(0xFFF5DDDB),
    surfaceContainer = Color(0xFFFCEBE9),
    surfaceContainerHigh = Color(0xFFF7E4E2),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFFFB3B1),
    onPrimary = Color(0xFF680013),
    primaryContainer = RimonDark,
    onPrimaryContainer = Color(0xFFFFDAD9),
    secondary = Color(0xFFE7BDB9),
    tertiary = Color(0xFF8CD5B0),
    background = Color(0xFF1A1111),
    surface = Color(0xFF1A1111),
    surfaceVariant = Color(0xFF534341),
    surfaceContainer = Color(0xFF271D1C),
    surfaceContainerHigh = Color(0xFF322827),
)

@Composable
fun isAppDark(): Boolean = when (Prefs.appTheme) {
    "LIGHT" -> false
    "DARK" -> true
    else -> isSystemInDarkTheme()
}

@Composable
fun RimonTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isAppDark()) Dark else Light,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp)
        ),
        content = content
    )
}
