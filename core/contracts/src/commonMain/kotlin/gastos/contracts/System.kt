package gastos.contracts

import kotlinx.serialization.Serializable

@Serializable
data class SystemStatus(
    val version: String,
    val needsSetup: Boolean,
    val features: List<String>,
)

/** The message is shown to the user, so it is written in Portuguese. */
@Serializable
data class ApiError(val message: String)
