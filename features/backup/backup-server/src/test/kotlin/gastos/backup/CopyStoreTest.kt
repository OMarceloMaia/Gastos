package gastos.backup

import gastos.contracts.CopyReason
import gastos.server.CopyFolders
import gastos.server.Database
import gastos.server.Migration
import gastos.server.execute
import gastos.server.query
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CopyStoreTest {
    private val dir = Files.createTempDirectory("gastos")
    private val file = dir.resolve("gastos.db")
    private val main = dir.resolve("backups")
    private val extra = dir.resolve("extra")
    private var now = LocalDateTime.parse("2026-12-28T03:00")
    private val store = CopyStore(CopyFolders(main, extra)) { now }
    private val v1 = Migration(1, "CREATE TABLE note (body TEXT NOT NULL)")
    private val v2 = Migration(2, "ALTER TABLE note ADD COLUMN color TEXT")

    private fun open(vararg migrations: Migration) = Database.open(file, mapOf("notes" to migrations.toList()), store::beforeUpdate)

    private fun Database.write(text: String) = runBlocking { transaction { it.execute("INSERT INTO note (body) VALUES (?)", text) } }

    private fun notes(database: Database) = runBlocking { database.transaction { c -> c.query("SELECT body FROM note") { it.getString(1) } } }

    private fun Database.copy(reason: CopyReason) = store.add(reason) { target -> runBlocking { copyTo(target) } }

    private fun namesIn(folder: java.nio.file.Path) = folder.listDirectoryEntries().map { it.name }.sorted()

    @Test
    fun copiesEverythingAndTakesItToTheSecondFolder() = open(v1).use { db ->
        db.write("hi")
        assertTrue(store.isDailyDue())
        assertTrue(db.copy(CopyReason.DAILY))
        assertFalse(store.isDailyDue())
        assertEquals(listOf("gastos-2026-12-28.db"), namesIn(main))
        assertNull(store.view().extra)

        // The folder was chosen later, so it gets what already existed.
        extra.createDirectories()
        store.syncExtra()
        assertEquals(namesIn(main), namesIn(extra))
        now = now.withHour(16).withMinute(5)
        db.write("later")
        db.copy(CopyReason.MANUAL)
        assertEquals(listOf("gastos-2026-12-28-16h05-manual.db", "gastos-2026-12-28.db"), store.view().copies.map { it.name })
        assertEquals(namesIn(main), namesIn(extra))

        val (copy, path) = assertNotNull(store.find("gastos-2026-12-28.db"))
        assertEquals("2026-12-28" to null, copy.date to copy.time)
        assertEquals(listOf("hi"), runBlocking { db.readCopy(path) { c -> c.query("SELECT body FROM note") { it.getString(1) } } })
        listOf("../gastos.db", "gastos.db", "copy.tmp", "").forEach { assertNull(store.find(it), it) }
    }

    @Test
    fun theDailyCopyIsDueAtThreeAndAfterBeingOff() = open(v1).use { db ->
        now = LocalDateTime.parse("2026-12-28T01:00")
        db.copy(CopyReason.DAILY)
        assertFalse(store.isDailyDue())
        now = LocalDateTime.parse("2026-12-29T02:59")
        assertFalse(store.isDailyDue())
        now = LocalDateTime.parse("2026-12-29T03:00")
        assertTrue(store.isDailyDue())
        // Turned on before three, with the one of the day before missing.
        now = LocalDateTime.parse("2026-12-31T00:30")
        assertTrue(store.isDailyDue())
    }

    @Test
    fun keepsSevenDaysFourWeeksAndTheLastOthers() = open(v1).use { db ->
        extra.createDirectories()
        val first = LocalDate.parse("2026-10-01")
        val other = extra.resolve("holiday.db").apply { writeText("not mine") }
        generateSequence(first) { it.plusDays(1) }.takeWhile { it <= LocalDate.parse("2026-12-28") }.forEach { day ->
            now = day.atTime(3, 0)
            db.copy(CopyReason.DAILY)
            if (day.dayOfMonth == 1) CopyReason.entries.drop(1).forEach { db.copy(it) }
        }
        val daily = store.view().copies.filter { it.reason == CopyReason.DAILY }.map { it.date }
        assertEquals((22..28).map { "2026-12-$it" }.reversed(), daily.take(7))
        // The last day of each week before that. The week of the 21st only has the 21st outside the seven days.
        assertEquals(listOf("2026-12-21", "2026-12-20", "2026-12-13", "2026-12-06"), daily.drop(7))
        assertEquals(listOf("2026-12-01", "2026-11-01", "2026-10-01"), store.view().copies.filter { it.reason == CopyReason.MANUAL }.map { it.date })
        assertEquals(namesIn(main), namesIn(extra) - other.name)
        assertTrue(other.exists())
    }

    @Test
    fun oneFolderWithAProblemDoesNotStopTheOther() = open(v1).use { db ->
        // Nothing can be written over a folder that is not empty.
        val obstacle = extra.resolve("copy.tmp").createDirectories().resolve("x").apply { writeText("x") }
        assertTrue(db.copy(CopyReason.DAILY))
        store.view().run {
            assertEquals(1, copies.size)
            assertNull(main.error)
            assertNotNull(assertNotNull(extra).error)
        }
        Files.delete(obstacle)
        store.syncExtra()
        assertNull(store.view().extra?.error)
        assertEquals(namesIn(main), namesIn(extra))

        assertFalse(store.add(CopyReason.MANUAL) { it.writeText("this is not a database") })
        assertNotNull(store.view().main.error)
        assertEquals(listOf("gastos-2026-12-28.db"), namesIn(main))
    }

    @Test
    fun savesTheOldVersionBeforeAnUpdate() = runBlocking {
        open(v1).use { it.write("hi") }
        assertFalse(main.exists())
        open(v1, v2).use { db ->
            val (copy, path) = assertNotNull(store.find(store.view().copies.single().name))
            assertEquals(CopyReason.BEFORE_UPDATE, copy.reason)
            // An old copy is read with what it lacks, and stays as it was.
            assertEquals(listOf("hi"), db.readCopy(path) { c -> c.query("SELECT body, color FROM note") { it.getString(1) } })
            assertEquals(listOf("hi"), db.readCopy(path) { c -> c.query("SELECT body, color FROM note") { it.getString(1) } })
        }
        open(v1, v2).close()
        assertEquals(1, store.view().copies.size)
    }

    @Test
    fun aCopyTakesThePlaceOfTheDatabase() {
        extra.createDirectories()
        open(v1).use { db ->
            db.write("hi")
            db.copy(CopyReason.DAILY)
            db.write("lost")
        }
        val recovery = extra.resolve("restaurar.db")
        recovery.writeText("not a database")
        store.recover(file)
        open(v1).use { assertEquals(listOf("hi", "lost"), notes(it)) }

        Files.delete(recovery)
        Files.copy(main.resolve("gastos-2026-12-28.db"), recovery)
        store.recover(file)
        assertFalse(recovery.exists())
        open(v1).use { db ->
            assertEquals(listOf("hi"), notes(db))
            val before = assertNotNull(store.find(store.view().copies.single { it.reason == CopyReason.BEFORE_RESTORE }.name)).second
            assertEquals(listOf("hi", "lost"), runBlocking { db.readCopy(before) { c -> c.query("SELECT body FROM note") { it.getString(1) } } })
        }

        // Even with nothing left to save, and with what a crash leaves behind.
        file.writeText("broken")
        dir.resolve("gastos.db-wal").writeText("broken")
        Files.copy(main.resolve("gastos-2026-12-28.db"), recovery)
        store.recover(file)
        open(v1).use { assertEquals(listOf("hi"), notes(it)) }
        assertTrue(dir.listDirectoryEntries("damaged-*.db").size == 1)
    }
}
