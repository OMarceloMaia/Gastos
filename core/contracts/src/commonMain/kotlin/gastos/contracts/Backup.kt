package gastos.contracts

import kotlinx.serialization.Serializable

/** What a backup file holds, shown before anything changes. */
@Serializable
data class BackupPreview(val createdOn: String, val spaces: List<BackupSpacePreview>)

/** The lists are shown to the user, such as "12 lançamentos". An empty one means that there is nothing. */
@Serializable
data class BackupSpacePreview(
    /** The space that would be replaced. */
    val spaceId: String,
    val name: String,
    val inFile: List<String>,
    val inApp: List<String>,
)
