package gastos.contracts

import kotlinx.serialization.Serializable

@Serializable
data class User(val id: String, val username: String, val name: String)

@Serializable
data class HouseholdUser(val id: String, val name: String)

@Serializable
data class Invitation(val code: String, val validDays: Int)

/** Also used to register with an invitation, where the code is the invitation code. The code keeps anyone else on the network from creating the first account before you do. */
@Serializable
data class SetupRequest(
    val code: String,
    val username: String,
    val name: String,
    val password: String,
)

@Serializable
data class LoginRequest(val username: String, val password: String)
