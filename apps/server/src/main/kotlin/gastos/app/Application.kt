package gastos.app

import gastos.backup.BackupFeature
import gastos.contracts.ApiError
import gastos.contracts.SystemStatus
import gastos.identity.IdentityFeature
import gastos.identity.IdentityService
import gastos.ledger.LedgerFeature
import gastos.server.ApiFailure
import gastos.server.Config
import gastos.server.Database
import gastos.server.ServerContext
import gastos.server.ServerFeature
import gastos.spaces.SpacesFeature
import gastos.spaces.SpacesService
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.http.content.staticFiles
import io.ktor.server.plugins.compression.Compression
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.ratelimit.RateLimit
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import java.io.File
import kotlin.time.Duration.Companion.minutes

/** To enable a new feature on the server, add it here. */
val features: List<ServerFeature> = listOf(
    IdentityFeature,
    SpacesFeature,
    LedgerFeature,
    BackupFeature,
)

fun Application.gastos(database: Database, config: Config, features: List<ServerFeature>, webDir: File) {
    install(ContentNegotiation) { json() }
    install(Compression)
    install(StatusPages) {
        exception<ApiFailure> { call, failure ->
            call.respond(HttpStatusCode.fromValue(failure.status), ApiError(failure.message))
        }
    }
    install(RateLimit) {
        register(IdentityFeature.LOGIN_RATE_LIMIT) { rateLimiter(limit = 20, refillPeriod = 1.minutes) }
    }

    val identity = IdentityService(database, config.setupCode)
    val context = ServerContext(
        database, config, IdentityFeature.authenticator(identity), SpacesService(database),
        household = { identity.householdUsers() },
        backups = features.mapNotNull { feature -> feature.backup?.let { feature.id to it } }.toMap(),
    )

    routing {
        route("/api") {
            get("/status") {
                call.respond(SystemStatus(config.version, identity.needsSetup(), features.map { it.id }))
            }
            features.forEach { feature ->
                route("/${feature.id}") { with(feature) { routes(context) } }
            }
            route("{...}") {
                handle { call.respond(HttpStatusCode.NotFound, ApiError("Endereço não encontrado")) }
            }
        }
        staticFiles("/", webDir) {
            default("index.html")
            contentType { if (it.extension == "wasm") ContentType("application", "wasm") else null }
        }
    }
}
