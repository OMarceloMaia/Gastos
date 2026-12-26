package gastos.backup

import gastos.contracts.HouseholdUser
import gastos.contracts.SpaceKind
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** The file that the user keeps. It has no logins and no passwords. */
@Serializable
internal class BackupFile(
    val app: String,
    /** Changes only when an older server could not read the file. */
    val format: Int,
    val version: String,
    val createdOn: String,
    /** Who made each entry, to find the same people on another server. */
    val users: List<HouseholdUser>,
    val spaces: List<BackupSpace>,
)

/** What each feature keeps in the space, by feature id. */
@Serializable
internal class BackupSpace(val kind: SpaceKind, val name: String, val data: Map<String, JsonElement>)
