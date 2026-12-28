package gastos.backup

import gastos.model.CalendarDate
import gastos.server.ApiFailure
import gastos.server.Migration
import gastos.server.ServerContext
import gastos.server.ServerFeature
import gastos.server.requireUser
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.launch
import kotlinx.io.readByteArray

object BackupFeature : ServerFeature {
    private const val MAX_BYTES = 20L * 1024 * 1024

    override val id = "backup"

    override val migrations = emptyList<Migration>()

    override fun Route.routes(context: ServerContext) {
        val service = BackupService(context)
        val copies = context.config.copies?.let { CopyService(context.database, CopyStore(it)) }
        if (copies != null) application.launch { copies.keepCopying() }

        // The device tells the date, because the server may be in another time zone.
        get {
            val user = call.requireUser(context)
            val today = CalendarDate.parse(call.request.queryParameters["today"].orEmpty()) ?: throw ApiFailure(400, "Data inválida")
            val file = service.export(user, today)
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"gastos-${today.iso}.json\"")
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respondText(file, ContentType.Application.Json)
        }
        post("/preview") {
            val user = call.requireUser(context)
            call.respond(service.preview(user, call.receiveFile()))
        }
        post("/restore") {
            val user = call.requireUser(context)
            service.restore(user, call.receiveFile(), call.chosenSpaces()) { copies?.beforeRestore() }
            call.respond(HttpStatusCode.NoContent)
        }
        if (copies != null) route("/copies") {
            get {
                call.requireUser(context)
                call.respond(copies.view())
            }
            post {
                call.requireUser(context)
                call.respond(copies.copyNow())
            }
            get("/{name}/preview") {
                val user = call.requireUser(context)
                val (copy, file) = copies.find(call.parameters["name"].orEmpty())
                call.respond(service.previewCopy(user, file, copy.date))
            }
            post("/{name}/restore") {
                val user = call.requireUser(context)
                val (copy, file) = copies.find(call.parameters["name"].orEmpty())
                service.restoreCopy(user, file, copy.date, call.chosenSpaces()) { copies.beforeRestore() }
                call.respond(HttpStatusCode.NoContent)
            }
        }
    }

    private fun ApplicationCall.chosenSpaces(): Set<String> =
        request.queryParameters["spaces"].orEmpty().split(',').filter { it.isNotEmpty() }.toSet()

    private suspend fun ApplicationCall.receiveFile(): String {
        val bytes = receiveChannel().readRemaining(MAX_BYTES + 1).readByteArray()
        if (bytes.size > MAX_BYTES) throw ApiFailure(413, "O arquivo é grande demais para ser um backup do Gastos")
        return bytes.decodeToString()
    }
}
