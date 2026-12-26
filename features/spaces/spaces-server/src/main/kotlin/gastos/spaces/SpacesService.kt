package gastos.spaces

import gastos.contracts.Space
import gastos.contracts.SpaceKind
import gastos.server.Database
import gastos.server.SpaceAccess
import gastos.server.execute
import gastos.server.query
import java.sql.Connection
import java.util.UUID

class SpacesService(private val database: Database) : SpaceAccess {

    /** Everyone gets one personal space, and all accounts of this server share a single home space. */
    override suspend fun spacesOf(userId: String): List<Space> = database.transaction { c ->
        if (c.spaces(userId).none { it.kind == SpaceKind.PERSONAL }) {
            c.addMember(c.createSpace(SpaceKind.PERSONAL, "Pessoal"), userId)
        }
        if (c.spaces(userId).none { it.kind == SpaceKind.SHARED }) {
            val home = c.query("SELECT id FROM space WHERE kind = 'SHARED' LIMIT 1") { it.getString(1) }.firstOrNull()
            c.addMember(home ?: c.createSpace(SpaceKind.SHARED, "Casa"), userId)
        }
        c.spaces(userId)
    }

    override suspend fun canAccess(userId: String, spaceId: String): Boolean = database.transaction { c ->
        c.query("SELECT 1 FROM space_member WHERE space_id = ? AND user_id = ?", spaceId, userId) { true }.isNotEmpty()
    }

    private fun Connection.spaces(userId: String): List<Space> = query(
        """
        SELECT s.id, s.kind, s.name FROM space s JOIN space_member m ON m.space_id = s.id
        WHERE m.user_id = ? ORDER BY s.kind
        """,
        userId,
    ) { Space(it.getString(1), SpaceKind.valueOf(it.getString(2)), it.getString(3)) }

    private fun Connection.createSpace(kind: SpaceKind, name: String): String {
        val id = UUID.randomUUID().toString()
        execute("INSERT INTO space (id, kind, name) VALUES (?, ?, ?)", id, kind.name, name)
        return id
    }

    private fun Connection.addMember(spaceId: String, userId: String) {
        execute("INSERT INTO space_member (space_id, user_id) VALUES (?, ?)", spaceId, userId)
    }
}
