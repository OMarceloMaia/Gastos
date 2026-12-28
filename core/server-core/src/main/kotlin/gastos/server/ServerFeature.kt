package gastos.server

import gastos.contracts.HouseholdUser
import gastos.contracts.Space
import gastos.contracts.User
import io.ktor.server.application.ApplicationCall
import io.ktor.server.routing.Route
import kotlinx.serialization.json.JsonElement
import java.nio.file.Path
import java.sql.Connection

/**
 * What a feature must provide to be part of the server.
 * It owns its tables and never imports the internal code of another feature.
 */
interface ServerFeature {
    val id: String
    val migrations: List<Migration>

    /** Null when the feature keeps nothing inside a space. */
    val backup: SpaceBackup? get() = null

    /** Routes are mounted under /api/{id}. */
    fun Route.routes(context: ServerContext)
}

/** How the data that a feature keeps inside a space goes to a backup file and comes back. */
interface SpaceBackup {
    fun export(connection: Connection, spaceId: String): JsonElement

    /** Checks everything and lists what is in there, in Portuguese. Throws an [ApiFailure] when it cannot be restored. */
    fun describe(data: JsonElement): List<String>

    /**
     * Replaces everything that the feature keeps in the space, inside the caller's transaction. The file may come from
     * another server, so [userId] finds who a user of the file is on this one, and [sharedSpaceId] is where the shared
     * items show up here.
     */
    fun restore(connection: Connection, spaceId: String, data: JsonElement, sharedSpaceId: String?, userId: (String) -> String)
}

class ServerContext(
    val database: Database,
    val config: Config,
    val authenticator: Authenticator,
    val spaceAccess: SpaceAccess,
    val household: Household,
    /** By feature id. */
    val backups: Map<String, SpaceBackup>,
)

/** Finds who is making a request. Provided by the identity feature. */
fun interface Authenticator {
    suspend fun authenticate(call: ApplicationCall): User?
}

/** Tells which spaces a user may see and change. Provided by the spaces feature. */
interface SpaceAccess {
    suspend fun canAccess(userId: String, spaceId: String): Boolean

    suspend fun spacesOf(userId: String): List<Space>
}

/** Everyone who has an account here. Provided by the identity feature. */
fun interface Household {
    suspend fun users(): List<HouseholdUser>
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
    /** Null turns off the automatic copies. */
    val copies: CopyFolders? = null,
)

/** Where the automatic copies of the database go. */
data class CopyFolders(
    val main: Path,
    /** Chosen by whoever runs the server. While it does not exist, nobody chose it. */
    val extra: Path?,
)
