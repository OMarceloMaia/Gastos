package gastos.contracts

import kotlinx.serialization.Serializable

@Serializable
enum class SpaceKind { PERSONAL, SHARED }

/** A personal space is seen only by its owner. The shared one is seen by the whole household. */
@Serializable
data class Space(val id: String, val kind: SpaceKind, val name: String)
