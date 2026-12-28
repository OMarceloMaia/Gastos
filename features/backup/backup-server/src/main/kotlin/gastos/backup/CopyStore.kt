package gastos.backup

import gastos.contracts.CopiesView
import gastos.contracts.CopyInfo
import gastos.contracts.CopyPlace
import gastos.contracts.CopyReason
import gastos.server.CopyFolders
import gastos.server.Database
import gastos.server.copyTo
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isDirectory
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.moveTo
import kotlin.io.path.name

/** The files with the copies. What a file is comes from its name alone, so a folder can be moved or restored as it is. */
class CopyStore(private val folders: CopyFolders, private val now: () -> LocalDateTime = LocalDateTime::now) {
    private var mainError: String? = null
    private var extraError: String? = null

    private val extra: Path? get() = folders.extra?.takeIf { it.isDirectory() }

    /** After [HOUR], the copy of the day is due. Before that, the one of the day before. */
    fun isDailyDue(): Boolean {
        val time = now()
        val due = if (time.hour >= HOUR) time.toLocalDate() else time.toLocalDate().minusDays(1)
        return copiesIn(folders.main).none { it.reason == CopyReason.DAILY && it.date >= due.toString() }
    }

    /** Makes a copy with [write], and only keeps it when it can be read back. Then takes it to the second folder. */
    fun add(reason: CopyReason, write: (Path) -> Unit): Boolean {
        val time = now()
        val temporary = folders.main.resolve(TEMPORARY)
        mainError = try {
            Files.createDirectories(folders.main)
            temporary.deleteIfExists()
            write(temporary)
            if (!Database.isHealthy(temporary)) throw IOException("The copy is damaged")
            temporary.moveTo(folders.main.resolve(nameOf(time, reason)), REPLACE_EXISTING)
            null
        } catch (e: IOException) {
            failed(e)
        } catch (e: SQLException) {
            failed(e)
        }
        syncExtra()
        prune(folders.main, survivors(copiesIn(folders.main)))
        return mainError == null
    }

    private fun failed(e: Exception): String {
        println("Backup copy failed: $e")
        runCatching { folders.main.resolve(TEMPORARY).deleteIfExists() }
        return "Não consegui gerar a cópia. Confira se há espaço livre no disco."
    }

    /** Takes what is missing to the second folder, so it catches up after a disk was away. */
    fun syncExtra() {
        val target = extra
        if (target == null) {
            extraError = null
            return
        }
        extraError = try {
            val existing = copiesIn(target)
            val all = survivors((existing + copiesIn(folders.main)).distinctBy { it.name })
            all.filter { copy -> existing.none { it.name == copy.name } }.forEach { copy ->
                val temporary = target.resolve(TEMPORARY)
                val source = folders.main.resolve(copy.name)
                Files.copy(source, temporary, REPLACE_EXISTING, COPY_ATTRIBUTES)
                if (Files.mismatch(source, temporary) != -1L) throw IOException("The copy is different from the original")
                temporary.moveTo(target.resolve(copy.name), REPLACE_EXISTING)
            }
            // Finds out that the folder is read only or away even when there is nothing to copy.
            if (!Files.isWritable(target)) throw IOException("The folder is read only")
            prune(target, all)
            null
        } catch (e: IOException) {
            println("Backup copy to the second folder failed: $e")
            "Não consegui gravar nesta pasta. Confira se o disco está conectado e se o app pode gravar nela."
        }
    }

    fun view(): CopiesView = CopiesView(all(), placeOf(folders.main, mainError), extra?.let { placeOf(it, extraError) })

    /** Null for a name that is not one of the copies, so nobody reaches another file. */
    fun find(name: String): Pair<CopyInfo, Path>? {
        val copy = all().find { it.name == name } ?: return null
        return listOfNotNull(folders.main, extra).map { it.resolve(name) }.find { it.exists() }?.let { copy to it }
    }

    private fun all(): List<CopyInfo> =
        (copiesIn(folders.main) + extra?.let(::copiesIn).orEmpty()).distinctBy { it.name }.sortedByDescending { it.name.sortKey() }

    private fun placeOf(folder: Path, error: String?): CopyPlace {
        val last = copiesIn(folder).maxOfOrNull { folder.resolve(it.name).getLastModifiedTime().toInstant() }
        val time = last?.let { LocalDateTime.ofInstant(it, ZoneId.systemDefault()).truncatedTo(ChronoUnit.MINUTES) }
        return CopyPlace(time?.format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")), error)
    }

    /** Runs with the database open, right before the first change of a new version. */
    fun beforeUpdate(connection: Connection) {
        add(CopyReason.BEFORE_UPDATE) { connection.copyTo(it) }
    }

    /**
     * For when the whole server was lost. A copy renamed to [RECOVERY_NAME], in any of the folders, takes the place of the
     * database when the app starts. What was there before becomes a copy too.
     */
    fun recover(database: Path) {
        val chosen = listOfNotNull(extra, folders.main, database.parent).map { it.resolve(RECOVERY_NAME) }.find { it.exists() } ?: return
        if (!Database.isHealthy(chosen)) {
            println("$RECOVERY_NAME is not a healthy copy of the database, so nothing changed.")
            return
        }
        val incoming = database.resolveSibling("recovery.tmp")
        try {
            Files.createDirectories(database.parent)
            Files.copy(chosen, incoming, REPLACE_EXISTING)
            // When the file cannot be removed, every start would throw away what is new.
            Files.delete(chosen)
        } catch (e: IOException) {
            incoming.deleteIfExists()
            println("Could not use $RECOVERY_NAME, so nothing changed: $e")
            return
        }
        if (database.exists()) setAside(database)
        listOf("-wal", "-shm").forEach { database.resolveSibling(database.name + it).deleteIfExists() }
        incoming.moveTo(database, REPLACE_EXISTING)
        println("The database was replaced by $RECOVERY_NAME.")
    }

    private fun setAside(database: Path) {
        val isSaved = Database.isHealthy(database) && add(CopyReason.BEFORE_RESTORE) { target ->
            DriverManager.getConnection("jdbc:sqlite:$database").use { it.copyTo(target) }
        }
        if (isSaved) return
        // Too damaged for a copy, but still not something to erase.
        val name = "damaged-${now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss"))}.db"
        listOf("", "-wal").forEach { suffix ->
            val file = database.resolveSibling(database.name + suffix)
            if (file.exists()) file.moveTo(database.resolveSibling(name + suffix), REPLACE_EXISTING)
        }
    }

    internal companion object {
        const val HOUR = 3
        const val RECOVERY_NAME = "restaurar.db"
        private const val TEMPORARY = "copy.tmp"
        private const val DAYS = 7
        private const val WEEKS = 4
        private const val OTHERS = 3

        /** Whoever opens the folder reads these names, so they are in Portuguese. */
        private val LABELS = mapOf(
            CopyReason.MANUAL to "manual",
            CopyReason.BEFORE_UPDATE to "antes-de-atualizar",
            CopyReason.BEFORE_RESTORE to "antes-de-restaurar",
        )
        private val NAME = Regex("gastos-(\\d{4}-\\d{2}-\\d{2})(?:-(\\d{2})h(\\d{2})-(${LABELS.values.joinToString("|")}))?\\.db")

        fun nameOf(time: LocalDateTime, reason: CopyReason): String {
            val label = LABELS[reason] ?: return "gastos-${time.toLocalDate()}.db"
            return "gastos-${time.toLocalDate()}-${time.format(DateTimeFormatter.ofPattern("HH'h'mm"))}-$label.db"
        }

        fun parse(name: String): CopyInfo? {
            val (date, hour, minute, label) = NAME.matchEntire(name)?.destructured ?: return null
            if (runCatching { LocalDate.parse(date) }.isFailure) return null
            val reason = LABELS.entries.find { it.value == label }?.key ?: CopyReason.DAILY
            return CopyInfo(name, date, if (hour.isEmpty()) null else "$hour:$minute", reason)
        }

        /** The daily one is made at dawn, so it comes before the others of the same day. */
        private fun String.sortKey(): String = parse(this)?.let { "${it.date} ${it.time ?: "%02d:00".format(HOUR)}" }.orEmpty()

        private fun copiesIn(folder: Path): List<CopyInfo> =
            if (folder.isDirectory()) folder.listDirectoryEntries("gastos-*.db").mapNotNull { parse(it.name) } else emptyList()

        /** The last days, then one for each of the weeks before them. The other kinds only keep the last few. */
        fun survivors(copies: List<CopyInfo>): List<CopyInfo> {
            val newest = copies.sortedByDescending { it.name.sortKey() }
            val daily = newest.filter { it.reason == CopyReason.DAILY }
            val weekly = daily.drop(DAYS).distinctBy {
                LocalDate.parse(it.date).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            }
            val others = LABELS.keys.flatMap { reason -> newest.filter { it.reason == reason }.take(OTHERS) }
            return daily.take(DAYS) + weekly.take(WEEKS) + others
        }

        private fun prune(folder: Path, kept: List<CopyInfo>) {
            copiesIn(folder).filter { copy -> kept.none { it.name == copy.name } }.forEach { copy ->
                runCatching { folder.resolve(copy.name).deleteIfExists() }
            }
        }
    }
}
