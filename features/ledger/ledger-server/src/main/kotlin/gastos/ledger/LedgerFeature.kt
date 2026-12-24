package gastos.ledger

import gastos.model.Month
import gastos.server.ApiFailure
import gastos.server.Migration
import gastos.server.ServerContext
import gastos.server.ServerFeature
import gastos.server.requireSpace
import gastos.server.requireUser
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.withCharset
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.put
import io.ktor.server.routing.route

object LedgerFeature : ServerFeature {
    override val id = "ledger"

    override val migrations = listOf(
        Migration(
            1,
            """
            CREATE TABLE account (
                id TEXT PRIMARY KEY,
                space_id TEXT NOT NULL,
                name TEXT NOT NULL,
                position INTEGER NOT NULL,
                archived_at TEXT
            )
            """,
            """
            CREATE TABLE category (
                id TEXT PRIMARY KEY,
                space_id TEXT NOT NULL,
                kind TEXT NOT NULL CHECK (kind IN ('EXPENSE', 'INCOME')),
                name TEXT NOT NULL,
                position INTEGER NOT NULL,
                archived_at TEXT
            )
            """,
            """
            CREATE TABLE entry (
                id TEXT PRIMARY KEY,
                space_id TEXT NOT NULL,
                kind TEXT NOT NULL CHECK (kind IN ('EXPENSE', 'INCOME')),
                amount_cents INTEGER NOT NULL CHECK (amount_cents > 0),
                description TEXT NOT NULL,
                occurred_on TEXT NOT NULL,
                account_id TEXT NOT NULL REFERENCES account(id),
                category_id TEXT NOT NULL REFERENCES category(id),
                created_by TEXT NOT NULL,
                created_at TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                deleted_at TEXT
            )
            """,
            "CREATE INDEX entry_by_month ON entry (space_id, occurred_on)",
            "CREATE INDEX account_by_space ON account (space_id)",
            "CREATE INDEX category_by_space ON category (space_id)",
        ),
    )

    override fun Route.routes(context: ServerContext) {
        val service = LedgerService(context.database)

        suspend fun ApplicationCall.space(): String = requireSpace(context, requireUser(context))
        fun ApplicationCall.itemId(): String = parameters["id"].orEmpty()

        route("/{spaceId}") {
            get("/options") { call.respond(service.options(call.space())) }

            put("/accounts/{id}") {
                service.saveAccount(call.space(), call.itemId(), call.receive())
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/accounts/{id}") {
                service.archiveAccount(call.space(), call.itemId())
                call.respond(HttpStatusCode.NoContent)
            }
            put("/categories/{id}") {
                service.saveCategory(call.space(), call.itemId(), call.receive())
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/categories/{id}") {
                service.archiveCategory(call.space(), call.itemId())
                call.respond(HttpStatusCode.NoContent)
            }

            get("/entries") {
                val space = call.space()
                val month = Month.parse(call.request.queryParameters["month"].orEmpty()) ?: throw ApiFailure(400, "Mês inválido")
                call.respond(service.month(space, month))
            }
            put("/entries/{id}") {
                val user = call.requireUser(context)
                val space = call.requireSpace(context, user)
                service.saveEntry(space, user.id, call.itemId(), call.receive())
                call.respond(HttpStatusCode.NoContent)
            }
            delete("/entries/{id}") {
                service.deleteEntry(call.space(), call.itemId())
                call.respond(HttpStatusCode.NoContent)
            }

            get("/export.csv") {
                val csv = service.exportCsv(call.space())
                call.response.header(HttpHeaders.ContentDisposition, "attachment; filename=\"gastos.csv\"")
                call.respondText(csv, ContentType.Text.CSV.withCharset(Charsets.UTF_8))
            }
        }
    }
}
