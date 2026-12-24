package gastos.identity

import gastos.contracts.ApiError
import gastos.contracts.LoginRequest
import gastos.contracts.SetupRequest
import gastos.server.Migration
import gastos.server.ServerContext
import gastos.server.ServerFeature
import io.ktor.http.Cookie
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post

object IdentityFeature : ServerFeature {
    /** The server registers this limit: it slows down password guessing. */
    val LOGIN_RATE_LIMIT = RateLimitName("login")

    private const val COOKIE = "gastos_session"

    override val id = "identity"

    override val migrations = listOf(
        Migration(
            1,
            """
            CREATE TABLE user_account (
                id TEXT PRIMARY KEY,
                username TEXT NOT NULL UNIQUE,
                name TEXT NOT NULL,
                password_hash TEXT NOT NULL,
                created_at TEXT NOT NULL
            )
            """,
            """
            CREATE TABLE session (
                token_digest TEXT PRIMARY KEY,
                user_id TEXT NOT NULL REFERENCES user_account(id) ON DELETE CASCADE,
                expires_at INTEGER NOT NULL
            )
            """,
        ),
    )

    override fun Route.routes(context: ServerContext) {
        val service = IdentityService(context.database, context.config.setupCode)
        val secure = context.config.secureCookie

        rateLimit(LOGIN_RATE_LIMIT) {
            post("/setup") {
                call.respondResult(service.setUp(call.receive<SetupRequest>()), secure, HttpStatusCode.BadRequest)
            }
            post("/login") {
                val request = call.receive<LoginRequest>()
                call.respondResult(service.logIn(request.username, request.password), secure, HttpStatusCode.Unauthorized)
            }
        }
        get("/me") {
            val user = call.request.cookies[COOKIE]?.let { service.userForToken(it) }
            if (user == null) call.respond(HttpStatusCode.Unauthorized, ApiError("Entre para continuar"))
            else call.respond(user)
        }
        post("/logout") {
            call.request.cookies[COOKIE]?.let { service.logOut(it) }
            call.setSessionCookie("", 0, secure)
            call.respond(HttpStatusCode.NoContent)
        }
    }

    private suspend fun ApplicationCall.respondResult(
        result: IdentityService.Result,
        secure: Boolean,
        rejectedStatus: HttpStatusCode,
    ) = when (result) {
        is IdentityService.Result.Rejected -> respond(rejectedStatus, ApiError(result.reason))
        is IdentityService.Result.Success -> {
            setSessionCookie(result.session.token, IdentityService.SESSION_DURATION.seconds.toInt(), secure)
            respond(result.session.user)
        }
    }

    private fun ApplicationCall.setSessionCookie(value: String, maxAgeSeconds: Int, secure: Boolean) {
        response.cookies.append(
            Cookie(
                name = COOKIE,
                value = value,
                maxAge = maxAgeSeconds,
                path = "/",
                secure = secure,
                httpOnly = true,
                extensions = mapOf("SameSite" to "Lax"),
            ),
        )
    }
}
