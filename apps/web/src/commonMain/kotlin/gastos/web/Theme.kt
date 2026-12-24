package gastos.web

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val Cobalt = Color(0xFF1240E0)
private val Ink = Color(0xFF0B0E14)
private val DeepBlue = Color(0xFF06145A)

private val Light = lightColorScheme(
    primary = Cobalt,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDDE4FF),
    onPrimaryContainer = DeepBlue,
    secondaryContainer = Color(0xFFDDE4FF),
    onSecondaryContainer = DeepBlue,
    background = Color.White,
    onBackground = Ink,
    surface = Color.White,
    onSurface = Ink,
    surfaceVariant = Color(0xFFEEF1F8),
    onSurfaceVariant = Color(0xFF4A5164),
    error = Color(0xFFC2410C),
    inverseSurface = Ink,
    inverseOnSurface = Color.White,
    inversePrimary = Color(0xFF9DB1FF),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF9DB1FF),
    onPrimary = DeepBlue,
    primaryContainer = Color(0xFF1737A8),
    onPrimaryContainer = Color(0xFFDDE4FF),
    secondaryContainer = Color(0xFF1737A8),
    onSecondaryContainer = Color(0xFFDDE4FF),
    background = Color(0xFF0A0D18),
    onBackground = Color(0xFFEEF1FB),
    surface = Color(0xFF0A0D18),
    onSurface = Color(0xFFEEF1FB),
    surfaceVariant = Color(0xFF161C33),
    onSurfaceVariant = Color(0xFFAAB3CF),
    error = Color(0xFFFF9A6B),
    inverseSurface = Color(0xFFEEF1FB),
    inverseOnSurface = Ink,
    inversePrimary = Cobalt,
)

/** The same components work inside the panel at the top of the month, because it only swaps the colors. */
private fun panelScheme(isDark: Boolean) = lightColorScheme(
    primary = Color.White,
    onPrimary = Color(0xFF0B2BA0),
    background = if (isDark) Color(0xFF1737A8) else Cobalt,
    onBackground = Color.White,
    surface = if (isDark) Color(0xFF1737A8) else Cobalt,
    onSurface = Color.White,
    surfaceVariant = Color.White.copy(alpha = 0.16f),
    onSurfaceVariant = Color.White.copy(alpha = 0.86f),
    error = Color.White,
)

/** One hue for what matters and quiet tones for what it is compared with. */
class ChartColors(
    val line: Color,
    val comparison: Color,
    val comparisonColumn: Color,
    val grid: Color,
    val track: Color,
    /** The second and the third part of a stacked column. The first one uses [line]. */
    val second: Color,
    val third: Color,
    val alertTrack: Color,
    /** From a day with no spending to the days with the most. */
    val heat: List<Color>,
    val onHeat: List<Color>,
)

private val LightCharts = ChartColors(
    line = Cobalt,
    comparison = Color(0xFFA9B1C6),
    comparisonColumn = Color(0xFFBCC5DC),
    grid = Color(0xFFE6E9F2),
    track = Color(0xFFD3DCFF),
    second = Color(0xFF7F97FF),
    third = Color(0xFFD3DCFF),
    alertTrack = Color(0xFFFBD9C9),
    heat = emptyList(),
    onHeat = emptyList(),
)

private val DarkCharts = ChartColors(
    line = Color(0xFF9DB1FF),
    comparison = Color(0xFF66709A),
    comparisonColumn = Color(0xFF4A5684),
    grid = Color(0xFF1F2847),
    track = Color(0xFF26367A),
    second = Color(0xFF5B77EE),
    third = Color(0xFF26367A),
    alertTrack = Color(0xFF4A2416),
    heat = emptyList(),
    onHeat = emptyList(),
)

private val PanelCharts = ChartColors(
    line = Color.White,
    comparison = Color.White.copy(alpha = 0.45f),
    comparisonColumn = Color.White.copy(alpha = 0.32f),
    grid = Color.White.copy(alpha = 0.16f),
    track = Color.White.copy(alpha = 0.24f),
    second = Color.White.copy(alpha = 0.64f),
    third = Color.White.copy(alpha = 0.32f),
    alertTrack = Color.White.copy(alpha = 0.24f),
    heat = listOf(0.10f, 0.24f, 0.55f, 0.80f, 1f).map { Color.White.copy(alpha = it) },
    onHeat = listOf(Color.White, Color.White, DeepBlue, DeepBlue, DeepBlue),
)

private val LocalChartColors = staticCompositionLocalOf { LightCharts }

val chartColors: ChartColors
    @Composable get() = LocalChartColors.current

/** The floating bar at the bottom of the month. */
val barColor: Color
    @Composable get() = if (isSystemInDarkTheme()) Color(0xFF232C52) else Ink

@Composable
fun GastosTheme(font: FontFamily, content: @Composable () -> Unit) {
    val isDark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalChartColors provides if (isDark) DarkCharts else LightCharts) {
        MaterialTheme(colorScheme = if (isDark) Dark else Light, typography = typography(font), content = content)
    }
}

@Composable
fun PanelTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalChartColors provides PanelCharts) {
        MaterialTheme(panelScheme(isSystemInDarkTheme()), typography = MaterialTheme.typography, content = content)
    }
}

/** Digits always have the same width, so amounts line up and do not shake while they change. */
private fun typography(font: FontFamily): Typography {
    fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, spacing: Double = 0.0) = TextStyle(
        fontFamily = font,
        fontSize = size.sp,
        lineHeight = line.sp,
        fontWeight = weight,
        letterSpacing = spacing.sp,
        fontFeatureSettings = "tnum",
    )
    return Typography(
        displaySmall = style(48, 52, FontWeight.SemiBold, -1.8),
        headlineMedium = style(32, 38, FontWeight.SemiBold, -1.0),
        headlineSmall = style(26, 32, FontWeight.SemiBold, -0.6),
        titleLarge = style(20, 26, FontWeight.SemiBold, -0.3),
        titleMedium = style(19, 25, FontWeight.SemiBold, -0.3),
        titleSmall = style(15, 21, FontWeight.Medium),
        bodyLarge = style(15, 21),
        bodyMedium = style(13, 18),
        bodySmall = style(12, 16),
        labelLarge = style(14, 20, FontWeight.Medium),
        labelMedium = style(12, 16, FontWeight.Medium),
        labelSmall = style(11, 16, FontWeight.Medium),
    )
}
