package com.example.cardrecognition.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val DarkColorScheme = darkColorScheme(
    primary = BrandGrayLight,
    onPrimary = BrandGrayDark,
    primaryContainer = BrandGray,
    onPrimaryContainer = Color.White,
    secondary = BrandAccent,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFF004F58),
    onSecondaryContainer = Color(0xFFA8EFF8),
    background = DarkBackground,
    onBackground = DarkOnSurface,
    surface = DarkSurface,
    onSurface = DarkOnSurface,
    surfaceVariant = DarkSurfaceVariant,
    onSurfaceVariant = DarkOnSurfaceVariant,
    outline = BrandGrayLight.copy(alpha = 0.55f)
)

private val LightColorScheme = lightColorScheme(
    primary = BrandGray,
    onPrimary = Color.White,
    primaryContainer = BrandGrayLight,
    onPrimaryContainer = BrandGrayDark,
    secondary = BrandAccent,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDFF6F9),
    onSecondaryContainer = Color(0xFF004F58),
    background = LightBackground,
    onBackground = LightOnSurface,
    surface = LightSurface,
    onSurface = LightOnSurface,
    surfaceVariant = LightSurfaceVariant,
    onSurfaceVariant = LightOnSurfaceVariant,
    outline = BrandGray
)

@Composable
fun CardRecognitionTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}
