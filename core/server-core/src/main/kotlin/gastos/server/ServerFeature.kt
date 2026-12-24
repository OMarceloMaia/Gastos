package gastos.server

import io.ktor.server.routing.Route

/**
 * What a feature must provide to be part of the server.
 * It owns its tables and never imports the internal code of another feature.
 */
interface ServerFeature {
    val id: String
    val migrations: List<Migration>

    /** Routes are mounted under /api/{id}. */
    fun Route.routes(context: ServerContext)
}

class ServerContext(val database: Database, val config: Config)

data class Config(
    val version: String,
    val setupCode: String,
    val secureCookie: Boolean,
)
