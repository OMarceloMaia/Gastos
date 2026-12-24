package gastos.server

import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MigratorTest {
    private val file = Files.createTempDirectory("gastos").resolve("test.db")
    private val v1 = Migration(1, "CREATE TABLE note (body TEXT NOT NULL)")
    private val v2 = Migration(2, "ALTER TABLE note ADD COLUMN color TEXT")

    private fun open(vararg migrations: Migration) = Database.open(file, mapOf("notes" to migrations.toList()))

    @Test
    fun upgradesWithoutLosingData() = runBlocking {
        open(v1).use { db -> db.transaction { it.execute("INSERT INTO note (body) VALUES (?)", "hi") } }
        open(v1, v2).use { db ->
            assertEquals(listOf("hi"), db.transaction { c -> c.query("SELECT body, color FROM note") { it.getString(1) } })
        }
    }

    @Test
    fun rejectsEditedMigrationAndNewerDatabase() {
        open(v1, v2).close()
        assertFailsWith<IllegalStateException> { open(Migration(1, "CREATE TABLE other (x TEXT)"), v2) }
        assertFailsWith<IllegalStateException> { open(v1) }
    }

    @Test
    fun failureRollsBackTheWholeTransaction() = runBlocking {
        open(v1).use { db ->
            assertFailsWith<SQLException> {
                db.transaction {
                    it.execute("INSERT INTO note (body) VALUES (?)", "gone")
                    it.execute("INSERT INTO note (body) VALUES (?)", null)
                }
            }
            assertEquals(0, db.transaction { c -> c.query("SELECT body FROM note") { 1 } }.size)
        }
    }
}
