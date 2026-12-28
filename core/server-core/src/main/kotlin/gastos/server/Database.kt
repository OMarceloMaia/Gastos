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
import java.sql.SQLException

/**
 * One connection, one transaction at a time. SQLite only takes a single writer,
 * and for a household this is simpler and more than enough.
 */
class Database private constructor(
    private val connection: Connection,
    private val migrations: Map<String, List<Migration>>,
) : AutoCloseable {
    private val mutex = Mutex()

    suspend fun <T> transaction(block: (Connection) -> T): T = mutex.withLock {
        withContext(Dispatchers.IO) { connection.inTransaction(block) }
    }

    /** Writes a complete copy, consistent even while the app is in use. */
    suspend fun copyTo(target: Path) = mutex.withLock {
        withContext(Dispatchers.IO) { connection.copyTo(target) }
    }

    /**
     * Reads a copy of this database, even one made by an older version. The file never changes: it is another copy, thrown
     * away at the end, that gets the migrations it lacks.
     */
    suspend fun <T> readCopy(file: Path, block: (Connection) -> T): T = withContext(Dispatchers.IO) {
        val dir = Files.createTempDirectory("copy")
        try {
            val temporary = Files.copy(file, dir.resolve("copy.db"))
            open(temporary, migrations).use { it.connection.inTransaction(block) }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    override fun close() = connection.close()

    companion object {
        /** [beforeUpdate] runs only when a database that already has data is about to change to a newer version. */
        fun open(file: Path, migrations: Map<String, List<Migration>>, beforeUpdate: (Connection) -> Unit = {}): Database {
            file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            val connection = DriverManager.getConnection("jdbc:sqlite:${file.toAbsolutePath()}")
            try {
                connection.createStatement().use {
                    it.execute("PRAGMA journal_mode = WAL")
                    it.execute("PRAGMA synchronous = FULL")
                    it.execute("PRAGMA foreign_keys = ON")
                    it.execute("PRAGMA busy_timeout = 5000")
                }
                if (Migrator.isUpdate(connection, migrations)) beforeUpdate(connection)
                Migrator.migrate(connection, migrations)
            } catch (e: Throwable) {
                connection.close()
                throw e
            }
            return Database(connection, migrations)
        }

        /** Whether the file is a whole and healthy database of this app. */
        fun isHealthy(file: Path): Boolean = try {
            DriverManager.getConnection("jdbc:sqlite:${file.toAbsolutePath()}").use { c ->
                c.execute("PRAGMA query_only = ON")
                c.query("PRAGMA integrity_check") { it.getString(1) } == listOf("ok") &&
                    c.query("SELECT COUNT(*) FROM schema_migration") { it.getInt(1) }.single() > 0
            }
        } catch (_: SQLException) {
            false
        }
    }
}

/** The target must not exist. Not allowed inside a transaction. */
fun Connection.copyTo(target: Path) {
    prepareStatement("VACUUM INTO ?").use {
        it.setString(1, target.toAbsolutePath().toString())
        it.execute()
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
