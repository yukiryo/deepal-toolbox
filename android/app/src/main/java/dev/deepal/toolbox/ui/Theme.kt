package dev.deepal.toolbox.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Blue = Color(0xFF315DA8)
private val LightBlue = Color(0xFFAAC7FF)
private val LightSurface = Color(0xFFF8F9FF)
private val DarkSurface = Color(0xFF111318)

private val LightColors = lightColorScheme(
    primary = Blue,
    onPrimary = Color.White,
    secondary = Blue,
    surface = LightSurface,
    onSurface = Color(0xFF191C20),
    surfaceContainer = Color(0xFFEBEEF7),
    onSurfaceVariant = Color(0xFF44474F)
)

private val DarkColors = darkColorScheme(
    primary = LightBlue,
    onPrimary = Color(0xFF003064),
    secondary = LightBlue,
    surface = DarkSurface,
    onSurface = Color(0xFFE2E2E9),
    surfaceContainer = Color(0xFF1D2026),
    onSurfaceVariant = Color(0xFFC4C6D0)
)

@Composable
fun DeepalTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = Typography(),
        content = content
    )
}
