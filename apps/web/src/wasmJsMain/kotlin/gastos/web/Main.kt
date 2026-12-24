@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalWasmJsInterop::class)

package gastos.web

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport

private fun pageOrigin(): String = js("window.location.origin")

private fun currentYear(): Int = js("new Date().getFullYear()")

private fun currentMonth(): Int = js("new Date().getMonth() + 1")

private fun currentDay(): Int = js("new Date().getDate()")

private fun navigateTo(url: String): Unit = js("window.location.assign(url)")

fun main() {
    val origin = pageOrigin()
    val platform = Platform(
        today = { dateOf(currentYear(), currentMonth(), currentDay()) },
        download = { path -> navigateTo(origin + path) },
    )
    ComposeViewport("app") { App(Api(origin), platform) }
}
