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

/** The copies of the whole database that the server makes by itself. */
@Serializable
data class CopiesView(
    /** The most recent first. */
    val copies: List<CopyInfo>,
    val main: CopyPlace,
    /** Null while nobody chose a second folder. */
    val extra: CopyPlace?,
)

@Serializable
data class CopyInfo(
    val name: String,
    val date: String,
    /** Such as 16:05. Only the daily one has none. */
    val time: String?,
    val reason: CopyReason,
)

@Serializable
enum class CopyReason { DAILY, MANUAL, BEFORE_UPDATE, BEFORE_RESTORE }

@Serializable
data class CopyPlace(
    /** Date and time of the newest copy, on the clock of the server. */
    val lastAt: String?,
    /** Why the last attempt failed. */
    val error: String?,
)
