package gastos.spaces

import gastos.server.Migration
import gastos.server.ServerContext
import gastos.server.ServerFeature
import gastos.server.requireUser
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

object SpacesFeature : ServerFeature {
    override val id = "spaces"

    override val migrations = listOf(
        Migration(
            1,
            """
            CREATE TABLE space (
                id TEXT PRIMARY KEY,
                kind TEXT NOT NULL CHECK (kind IN ('PERSONAL', 'SHARED')),
                name TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE space_member (
                space_id TEXT NOT NULL REFERENCES space(id),
                user_id TEXT NOT NULL,
                PRIMARY KEY (space_id, user_id)
            )
            """,
        ),
    )

    override fun Route.routes(context: ServerContext) {
        val service = SpacesService(context.database)

        get {
            call.respond(service.spacesOf(call.requireUser(context).id))
        }
    }
}
