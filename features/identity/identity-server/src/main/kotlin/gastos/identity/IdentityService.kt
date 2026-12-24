package gastos.identity

import gastos.contracts.SetupRequest
import gastos.contracts.User
import gastos.server.Database
import gastos.server.execute
import gastos.server.query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.sql.ResultSet
import java.time.Duration
import java.time.Instant
import java.util.UUID

class IdentityService(
    private val database: Database,
    private val setupCode: String,
    private val now: () -> Instant = Instant::now,
) {
    class Session(val token: String, val user: User)

    sealed interface Result {
        class Success(val session: Session) : Result

        /** The reason is shown to the user, so it is written in Portuguese. */
        class Rejected(val reason: String) : Result
    }

    suspend fun needsSetup(): Boolean =
        database.transaction { c -> c.query("SELECT 1 FROM user_account LIMIT 1") { true }.isEmpty() }

    suspend fun setUp(request: SetupRequest): Result {
        val username = request.username.trim().lowercase()
        val name = request.name.trim()
        when {
            !constantTimeEquals(request.code.trim(), setupCode) -> return Result.Rejected("Código de configuração incorreto")
            !USERNAME.matches(username) -> return Result.Rejected("Use de 3 a 30 letras sem acento, números, ponto, hífen ou sublinhado no login")
            name.length !in 1..60 -> return Result.Rejected("Informe um nome de até 60 caracteres")
            request.password.length !in PASSWORD_LENGTH -> return Result.Rejected("A senha precisa ter de 10 a 200 caracteres")
        }
        val hash = withContext(Dispatchers.Default) { Passwords.hash(request.password) }
        val user = User(UUID.randomUUID().toString(), username, name)
        val created = database.transaction { c ->
            c.execute(
                """
                INSERT INTO user_account (id, username, name, password_hash, created_at)
                SELECT ?, ?, ?, ?, ? WHERE NOT EXISTS (SELECT 1 FROM user_account)
                """,
                user.id, user.username, user.name, hash, now().toString(),
            ) == 1
        }
        return if (created) Result.Success(openSession(user)) else Result.Rejected("A primeira conta já foi criada")
    }

    suspend fun logIn(username: String, password: String): Result {
        val found = database.transaction { c ->
            c.query(
                "SELECT id, username, name, password_hash FROM user_account WHERE username = ?", username.trim().lowercase(),
            ) { it.toUser() to it.getString("password_hash") }.firstOrNull()
        }
        // Hash even when there is no such user, so response time does not reveal which usernames exist.
        val matches = password.length <= PASSWORD_LENGTH.last &&
            withContext(Dispatchers.Default) { Passwords.verify(password, found?.second ?: DUMMY_HASH) }
        return if (found != null && matches) Result.Success(openSession(found.first))
        else Result.Rejected("Login ou senha incorretos")
    }

    suspend fun userForToken(token: String): User? = database.transaction { c ->
        c.query(
            """
            SELECT u.id, u.username, u.name FROM session s JOIN user_account u ON u.id = s.user_id
            WHERE s.token_digest = ? AND s.expires_at > ?
            """,
            Passwords.tokenDigest(token), now().epochSecond,
        ) { it.toUser() }.firstOrNull()
    }

    suspend fun logOut(token: String) {
        database.transaction { it.execute("DELETE FROM session WHERE token_digest = ?", Passwords.tokenDigest(token)) }
    }

    private suspend fun openSession(user: User): Session {
        val token = Passwords.newToken()
        database.transaction { c ->
            c.execute("DELETE FROM session WHERE expires_at <= ?", now().epochSecond)
            c.execute(
                "INSERT INTO session (token_digest, user_id, expires_at) VALUES (?, ?, ?)",
                Passwords.tokenDigest(token), user.id, now().plus(SESSION_DURATION).epochSecond,
            )
        }
        return Session(token, user)
    }

    private fun ResultSet.toUser() = User(getString("id"), getString("username"), getString("name"))

    private fun constantTimeEquals(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    companion object {
        val SESSION_DURATION: Duration = Duration.ofDays(30)
        private val PASSWORD_LENGTH = 10..200
        private val USERNAME = Regex("[a-z0-9._-]{3,30}")
        private val DUMMY_HASH by lazy { Passwords.hash("no user has this password") }
    }
}
