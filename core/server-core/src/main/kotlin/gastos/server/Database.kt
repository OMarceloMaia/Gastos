package gastos.server

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet

/**
 * One connection, one transaction at a time. SQLite only takes a single writer,
 * and for a household this is simpler and more than enough.
 */
class Database private constructor(private val connection: Connection) : AutoCloseable {
    private val mutex = Mutex()

    suspend fun <T> transaction(block: (Connection) -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) { connection.inTransaction(block) }
    }

    override fun close() = connection.close()

    companion object {
        fun open(file: Path, migrations: Map<String, List<Migration>>): Database {
            file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            val connection = DriverManager.getConnection("jdbc:sqlite:${file.toAbsolutePath()}")
            try {
                connection.createStatement().use {
                    it.execute("PRAGMA journal_mode = WAL")
                    it.execute("PRAGMA synchronous = FULL")
                    it.execute("PRAGMA foreign_keys = ON")
                    it.execute("PRAGMA busy_timeout = 5000")
                }
                Migrator.migrate(connection, migrations)
            } catch (e: Throwable) {
                connection.close()
                throw e
            }
            return Database(connection)
        }
    }
}

internal fun <T> Connection.inTransaction(block: (Connection) -> T): T {
    autoCommit = false
    try {
        val result = block(this)
        commit()
        return result
    } catch (e: Throwable) {
        rollback()
        throw e
    } finally {
        autoCommit = true
    }
}

private fun PreparedStatement.bind(values: Array<out Any?>) =
    values.forEachIndexed { i, value -> setObject(i + 1, value) }

/** Runs a statement and returns how many rows changed. */
fun Connection.execute(sql: String, vararg values: Any?): Int =
    prepareStatement(sql).use { it.bind(values); it.executeUpdate() }

/** Runs a query and maps each row. */
fun <T> Connection.query(sql: String, vararg values: Any?, mapRow: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { statement ->
        statement.bind(values)
        statement.executeQuery().use { rows -> buildList { while (rows.next()) add(mapRow(rows)) } }
    }
