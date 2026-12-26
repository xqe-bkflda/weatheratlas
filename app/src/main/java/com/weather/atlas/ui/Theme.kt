package com.weather.atlas.ui

import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object AtlasColors {
    val bg = Color(0xFF0A0F1A)
    val surface = Color(0xFF121A2B)
    val surfaceHigh = Color(0xFF1B2740)
    val outline = Color(0xFF2A3A5C)
    val accent = Color(0xFF5AC8FA)
    val accent2 = Color(0xFF7EE0C3)
    val warn = Color(0xFFFFB74D)
    val danger = Color(0xFFFF6B6B)
    val text = Color(0xFFE8EEF9)
    val textDim = Color(0xFF8FA3C4)
}

private val DarkColors = darkColorScheme(
    primary = AtlasColors.accent,
    onPrimary = AtlasColors.bg,
    secondary = AtlasColors.accent2,
    tertiary = AtlasColors.warn,
    background = AtlasColors.bg,
    onBackground = AtlasColors.text,
    surface = AtlasColors.surface,
    onSurface = AtlasColors.text,
    surfaceVariant = AtlasColors.surfaceHigh,
    onSurfaceVariant = AtlasColors.textDim,
    outline = AtlasColors.outline,
    error = AtlasColors.danger,
)

@Composable
fun AtlasTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DarkColors, content = content)
}
