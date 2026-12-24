@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalWasmJsInterop::class)

package gastos.web

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.ComposeViewport

private fun pageOrigin(): String = js("window.location.origin")

fun main() {
    val api = Api(pageOrigin())
    ComposeViewport("app") { App(api) }
}
