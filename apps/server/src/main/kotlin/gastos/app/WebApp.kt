package gastos.app

import io.ktor.http.CacheControl
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.server.http.content.staticFiles
import io.ktor.server.response.header
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.io.File
import java.security.MessageDigest

private const val YEAR_IN_SECONDS = 365 * 24 * 60 * 60

/**
 * The web app is almost 5 MB, so the browser keeps it and only asks for the small first page every time. That page points
 * to a script whose address changes with its content, and the script does the same with everything else.
 */
fun Route.webApp(dir: File) {
    val page = File(dir, "index.html").takeIf { it.isFile }?.readText().orEmpty()
        .replace("src=\"gastos.js\"", "src=\"gastos.js?v=${File(dir, "gastos.js").fingerprint()}\"")

    get("/") {
        call.response.header(HttpHeaders.CacheControl, "no-cache")
        call.respondText(page, ContentType.Text.Html)
    }
    staticFiles("/", dir) {
        contentType { if (it.extension == "wasm") ContentType("application", "wasm") else null }
        cacheControl { file ->
            // A font that changes needs a new name.
            val isKept = file.extension in setOf("js", "wasm", "ttf")
            listOf(if (isKept) CacheControl.MaxAge(YEAR_IN_SECONDS, visibility = CacheControl.Visibility.Public) else CacheControl.NoCache(null))
        }
    }
}

private fun File.fingerprint(): String =
    if (isFile) MessageDigest.getInstance("SHA-256").digest(readBytes()).toHexString().take(16) else "none"
