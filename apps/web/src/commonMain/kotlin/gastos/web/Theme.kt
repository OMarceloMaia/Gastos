package gastos.web

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Light = lightColorScheme(
    primary = Color(0xFF1240E0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE4FF),
    onPrimaryContainer = Color(0xFF06145A),
    secondaryContainer = Color(0xFFDDE4FF),
    onSecondaryContainer = Color(0xFF06145A),
    background = Color.White,
    onBackground = Color(0xFF0B0E14),
    surface = Color.White,
    onSurface = Color(0xFF0B0E14),
    surfaceVariant = Color(0xFFEEF2FF),
    onSurfaceVariant = Color(0xFF4A5164),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9DB1FF),
    onPrimary = Color(0xFF06145A),
    primaryContainer = Color(0xFF1737A8),
    onPrimaryContainer = Color(0xFFDDE4FF),
    secondaryContainer = Color(0xFF1737A8),
    onSecondaryContainer = Color(0xFFDDE4FF),
    background = Color(0xFF0A0D18),
    onBackground = Color(0xFFEEF1FB),
    surface = Color(0xFF0A0D18),
    onSurface = Color(0xFFEEF1FB),
    surfaceVariant = Color(0xFF18203F),
    onSurfaceVariant = Color(0xFFAAB3CF),
)

@Composable
fun GastosTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) Dark else Light, content = content)
}
