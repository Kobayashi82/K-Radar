package net.kobayashi82.radar.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val RadarGreen = Color(0xFF2EE6A6)
val RadarYellow = Color(0xFFFFCF4A)

private val colors = darkColorScheme(
    primary = RadarGreen,
    onPrimary = Color(0xFF062018),
    primaryContainer = Color(0xFF1B4D3E),
    onPrimaryContainer = Color(0xFFBFF8E2),
    secondary = RadarYellow,
    onSecondary = Color(0xFF2A2000),
    background = Color(0xFF0F1A1C),
    onBackground = Color(0xFFE6EFEE),
    surface = Color(0xFF0F1A1C),
    onSurface = Color(0xFFE6EFEE),
    surfaceVariant = Color(0xFF1A2A2C),
    onSurfaceVariant = Color(0xFF93A7A5),
    surfaceContainer = Color(0xFF162426),
    surfaceContainerHigh = Color(0xFF1C2D30),
    surfaceContainerHighest = Color(0xFF223538),
    outline = Color(0xFF3A5357),
    outlineVariant = Color(0xFF23373A),
    error = Color(0xFFFF8A80),
)

@Composable
fun RadarTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
