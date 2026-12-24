package gastos.server

import gastos.contracts.User
import io.ktor.server.application.ApplicationCall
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

class ServerContext(
    val database: Database,
    val config: Config,
    val authenticator: Authenticator,
    val spaceAccess: SpaceAccess,
)

/** Finds who is making a request. Provided by the identity feature. */
fun interface Authenticator {
    suspend fun authenticate(call: ApplicationCall): User?
}

/** Tells whether a user may see and change a space. Provided by the spaces feature. */
fun interface SpaceAccess {
    suspend fun canAccess(userId: String, spaceId: String): Boolean
}

/** Stops the request with this status. The message is shown to the user, so it is written in Portuguese. */
class ApiFailure(val status: Int, override val message: String) : Exception(message)

suspend fun ApplicationCall.requireUser(context: ServerContext): User =
    context.authenticator.authenticate(this) ?: throw ApiFailure(401, "Entre para continuar")

/** Reads {spaceId} from the path. An unknown space and a forbidden one get the same answer. */
suspend fun ApplicationCall.requireSpace(context: ServerContext, user: User): String {
    val spaceId = parameters["spaceId"].orEmpty()
    if (!context.spaceAccess.canAccess(user.id, spaceId)) throw ApiFailure(404, "Espaço não encontrado")
    return spaceId
}

data class Config(
    val version: String,
    val setupCode: String,
    val secureCookie: Boolean,
)
