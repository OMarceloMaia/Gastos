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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

private fun pageOrigin(): String = js("window.location.origin")

private fun currentYear(): Int = js("new Date().getFullYear()")

private fun currentMonth(): Int = js("new Date().getMonth() + 1")

private fun currentDay(): Int = js("new Date().getDate()")

private fun prefersReducedMotion(): Boolean = js("window.matchMedia('(prefers-reduced-motion: reduce)').matches")

private fun navigateTo(url: String): Unit = js("window.location.assign(url)")

private fun removeLoadingPage(): Unit = js("document.getElementById('loading')?.remove()")

/** The limit is the same as on the server. */
private fun pickTextFile(onText: (name: String, text: String) -> Unit, onFailure: (name: String) -> Unit): Unit = js(
    """{
        const input = document.createElement('input');
        input.type = 'file';
        input.accept = '.json,application/json';
        input.style.display = 'none';
        input.onchange = () => {
            const file = input.files[0];
            input.remove();
            if (!file) return;
            if (file.size > 20 * 1024 * 1024) { onFailure(file.name); return; }
            file.text().then(text => onText(file.name, text), () => onFailure(file.name));
        };
        input.oncancel = () => input.remove();
        document.body.appendChild(input);
        input.click();
    }""",
)

private suspend fun loadFont(api: Api): FontFamily = try {
    coroutineScope {
        val fonts = listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold).map { weight ->
            async {
                val name = "geist-${weight.weight}"
                val data = api.file("/fonts/$name.ttf")
                LoadedFont(name, { data }, weight, FontStyle.Normal)
            }
        }
        FontFamily(fonts.awaitAll())
    }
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
        pickFile = { onPicked ->
            pickTextFile({ name, text -> onPicked(PickedFile(name, text)) }, { name -> onPicked(PickedFile(name, null)) })
        },
        reducesMotion = prefersReducedMotion(),
    )
    ComposeViewport("app") {
        // Waits for the font, so the text does not change under the person's eyes.
        var font by remember { mutableStateOf<FontFamily?>(null) }
        LaunchedEffect(Unit) {
            font = loadFont(api)
            removeLoadingPage()
        }
        font?.let { App(api, platform, it) }
    }
}
