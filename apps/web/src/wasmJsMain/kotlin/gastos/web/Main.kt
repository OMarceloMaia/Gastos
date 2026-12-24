@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalWasmJsInterop::class)

package gastos.web

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.LoadedFont
import androidx.compose.ui.window.ComposeViewport

private fun pageOrigin(): String = js("window.location.origin")

private fun currentYear(): Int = js("new Date().getFullYear()")

private fun currentMonth(): Int = js("new Date().getMonth() + 1")

private fun currentDay(): Int = js("new Date().getDate()")

private fun prefersReducedMotion(): Boolean = js("window.matchMedia('(prefers-reduced-motion: reduce)').matches")

private fun navigateTo(url: String): Unit = js("window.location.assign(url)")

private suspend fun loadFont(api: Api): FontFamily = try {
    FontFamily(
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold).map { weight ->
            val name = "geist-${weight.weight}"
            val data = api.file("/fonts/$name.ttf")
            LoadedFont(name, { data }, weight, FontStyle.Normal)
        },
    )
} catch (_: Throwable) {
    // The app works with the default font too.
    FontFamily.Default
}

fun main() {
    val origin = pageOrigin()
    val api = Api(origin)
    val platform = Platform(
        today = { dateOf(currentYear(), currentMonth(), currentDay()) },
        download = { path -> navigateTo(origin + path) },
        reducesMotion = prefersReducedMotion(),
    )
    ComposeViewport("app") {
        // Waits for the font, so the text does not change under the person's eyes.
        var font by remember { mutableStateOf<FontFamily?>(null) }
        LaunchedEffect(Unit) { font = loadFont(api) }
        font?.let { App(api, platform, it) }
    }
}
