package gastos.server

import java.security.MessageDigest
import java.sql.Connection
import java.time.Instant

/** A database change. Once released, do not edit it: add the next version instead. */
class Migration(val version: Int, vararg val statements: String) {
    val checksum: String = MessageDigest.getInstance("SHA-256")
        .digest(statements.joinToString(";") { it.trimIndent() }.toByteArray())
        .joinToString("") { "%02x".format(it) }
}

/** Each feature has its own version sequence, so features evolve independently. */
object Migrator {
    fun migrate(connection: Connection, migrationsByFeature: Map<String, List<Migration>>) {
        connection.execute(
            """
            CREATE TABLE IF NOT EXISTS schema_migration (
                feature TEXT NOT NULL,
                version INTEGER NOT NULL,
                checksum TEXT NOT NULL,
                applied_at TEXT NOT NULL,
                PRIMARY KEY (feature, version)
            )
            """,
        )
        migrationsByFeature.forEach { (feature, migrations) -> migrateFeature(connection, feature, migrations) }
    }

    private fun migrateFeature(connection: Connection, feature: String, migrations: List<Migration>) {
        check(migrations.map { it.version } == (1..migrations.size).toList()) {
            "Migrations of '$feature' must be numbered 1, 2, 3..."
        }
        val applied = connection.query(
            "SELECT version, checksum FROM schema_migration WHERE feature = ?", feature,
        ) { it.getInt(1) to it.getString(2) }.toMap()

        check(applied.keys.all { it <= migrations.size }) {
            "The database is newer than this program for '$feature'. Run a more recent version."
        }
        migrations.forEach { migration ->
            val previous = applied[migration.version]
            if (previous != null) {
                check(previous == migration.checksum) {
                    "Migration ${migration.version} of '$feature' changed after it was applied."
                }
                return@forEach
            }
            connection.inTransaction { c ->
                migration.statements.forEach { c.execute(it) }
                c.execute(
                    "INSERT INTO schema_migration (feature, version, checksum, applied_at) VALUES (?, ?, ?, ?)",
                    feature, migration.version, migration.checksum, Instant.now().toString(),
                )
            }
        }
    }
}
