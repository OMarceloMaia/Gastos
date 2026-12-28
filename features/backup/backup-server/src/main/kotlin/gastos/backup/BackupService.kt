package gastos.backup

import gastos.contracts.BackupPreview
import gastos.contracts.BackupSpacePreview
import gastos.contracts.HouseholdUser
import gastos.contracts.Space
import gastos.contracts.SpaceKind
import gastos.contracts.User
import gastos.model.CalendarDate
import gastos.server.ApiFailure
import gastos.server.ServerContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException

/** Saves and restores every space that a user can see. */
class BackupService(private val context: ServerContext) {
    private val database = context.database
    private val backups = context.backups

    suspend fun export(user: User, today: CalendarDate): String {
        val spaces = context.spaceAccess.spacesOf(user.id)
        val users = context.household.users()
        val saved = database.transaction { c -> spaces.map { c.save(it) } }
        return Json.encodeToString(BackupFile(APP, FORMAT, context.config.version, today.iso, users, saved))
    }

    /** Checks the whole file, so whoever sees the preview knows that it can be restored. */
    suspend fun preview(user: User, text: String): BackupPreview = preview(user, read(text))

    /** [beforeChange] runs once the file was read, and before anything changes. */
    suspend fun restore(user: User, text: String, spaceIds: Set<String>, beforeChange: suspend () -> Unit) =
        restore(user, read(text), spaceIds, beforeChange)

    /** From a copy of the database, which has the data of everyone, only what this person can see. */
    suspend fun previewCopy(user: User, copy: Path, date: String): BackupPreview {
        val preview = preview(user, fromCopy(user, copy, date))
        if (preview.spaces.all { it.inFile.isEmpty() }) throw ApiFailure(400, "Esta cópia não tem nada dos seus espaços.")
        return preview
    }

    suspend fun restoreCopy(user: User, copy: Path, date: String, spaceIds: Set<String>, beforeChange: suspend () -> Unit) =
        restore(user, fromCopy(user, copy, date), spaceIds, beforeChange)

    private suspend fun fromCopy(user: User, copy: Path, date: String): BackupFile {
        val spaces = context.spaceAccess.spacesOf(user.id)
        val saved = try {
            database.readCopy(copy) { c -> spaces.map { space -> c.save(space) } }
        } catch (e: IllegalStateException) {
            println("Could not open the copy: $e")
            throw tooNew()
        } catch (e: SQLException) {
            println("Could not read the copy: $e")
            throw ApiFailure(400, "Esta cópia está danificada. Escolha outra.")
        }
        // It comes from this same server, so the people are the ones of today.
        return BackupFile(APP, FORMAT, context.config.version, date, context.household.users(), saved)
    }

    private fun Connection.save(space: Space) =
        BackupSpace(space.kind, space.name, backups.mapValues { (_, backup) -> backup.export(this, space.id) })

    private suspend fun preview(user: User, file: BackupFile): BackupPreview {
        val targets = targets(user, file)
        return database.transaction { c ->
            BackupPreview(
                file.createdOn,
                targets.map { (space, saved) -> BackupSpacePreview(space.id, space.name, saved.describe(), c.describe(space)) },
            )
        }
    }

    /** Replaces the chosen spaces, all of them or none. */
    private suspend fun restore(user: User, file: BackupFile, spaceIds: Set<String>, beforeChange: suspend () -> Unit) {
        val chosen = targets(user, file).filter { (space, _) -> space.id in spaceIds }
        if (chosen.isEmpty() || chosen.size != spaceIds.size) throw ApiFailure(400, "Escolha o que restaurar")
        val shared = context.spaceAccess.spacesOf(user.id).find { it.kind == SpaceKind.SHARED }?.id
        val userIds = sameUsers(file.users, context.household.users())
        beforeChange()
        database.transaction { c ->
            chosen.forEach { (space, saved) ->
                saved.data.forEach { (feature, data) ->
                    backups.getValue(feature).restore(c, space.id, data, shared) { userIds[it] ?: user.id }
                }
            }
        }
    }

    private fun read(text: String): BackupFile = try {
        val content = Json.parseToJsonElement(text).jsonObject
        if (content["app"]?.jsonPrimitive?.content != APP) throw notABackup()
        if (content.getValue("format").jsonPrimitive.int > FORMAT) throw tooNew()
        Json.decodeFromJsonElement<BackupFile>(content).also { file ->
            requireNotNull(CalendarDate.parse(file.createdOn))
            require(file.spaces.distinctBy { it.kind }.size == file.spaces.size)
            if (file.spaces.any { space -> space.data.keys.any { it !in backups } }) throw tooNew()
        }
    } catch (_: SerializationException) {
        throw notABackup()
    } catch (_: IllegalArgumentException) {
        throw notABackup()
    } catch (_: NoSuchElementException) {
        throw notABackup()
    }

    private fun notABackup() = ApiFailure(400, "Não consegui ler este arquivo. Escolha um backup gerado pelo Gastos.")

    private fun tooNew() = ApiFailure(400, "Este backup é de uma versão mais nova do Gastos. Atualize o app antes de restaurar.")

    /** Each person has one space of each kind, and that is where the data goes, even on a new server. */
    private suspend fun targets(user: User, file: BackupFile): List<Pair<Space, BackupSpace>> =
        context.spaceAccess.spacesOf(user.id).mapNotNull { space ->
            file.spaces.find { it.kind == space.kind }?.let { space to it }
        }

    private fun BackupSpace.describe(): List<String> = data.flatMap { (feature, content) -> backups.getValue(feature).describe(content) }

    private fun Connection.describe(space: Space): List<String> = backups.values.flatMap { it.describe(it.export(this, space.id)) }

    /** By id on the same server. On another one, by name, as long as only one person has it. */
    private fun sameUsers(saved: List<HouseholdUser>, current: List<HouseholdUser>): Map<String, String> = saved.mapNotNull { user ->
        val same = current.find { it.id == user.id } ?: current.filter { it.name.equals(user.name, ignoreCase = true) }.singleOrNull()
        same?.let { user.id to it.id }
    }.toMap()

    private companion object {
        const val APP = "gastos"
        const val FORMAT = 1
    }
}
