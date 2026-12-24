package gastos.identity

import gastos.contracts.SetupRequest
import gastos.identity.IdentityService.Result
import gastos.server.Database
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IdentityServiceTest {
    private var now = Instant.parse("2026-12-24T12:00:00Z")
    private val database = Database.open(
        Files.createTempDirectory("gastos").resolve("test.db"),
        mapOf("identity" to IdentityFeature.migrations),
    )
    private val service = IdentityService(database, "right-code") { now }
    private val request = SetupRequest("right-code", "Ana.Test", "Ana", "a-long-password")

    @Test
    fun createsOnlyTheFirstAccount() = runBlocking {
        assertTrue(service.needsSetup())
        assertIs<Result.Rejected>(service.setUp(request.copy(code = "wrong")))
        assertIs<Result.Rejected>(service.setUp(request.copy(password = "short")))
        assertIs<Result.Success>(service.setUp(request))
        assertFalse(service.needsSetup())
        assertIs<Result.Rejected>(service.setUp(request.copy(username = "other")))
        Unit
    }

    @Test
    fun logsInLogsOutAndExpires() = runBlocking {
        service.setUp(request)
        assertIs<Result.Rejected>(service.logIn("ana.test", "the-wrong-password"))
        assertIs<Result.Rejected>(service.logIn("nobody", "a-long-password"))

        val first = assertIs<Result.Success>(service.logIn("ANA.test ", "a-long-password")).session
        assertEquals("ana.test", service.userForToken(first.token)?.username)
        service.logOut(first.token)
        assertNull(service.userForToken(first.token))

        val second = assertIs<Result.Success>(service.logIn("ana.test", "a-long-password")).session
        now += Duration.ofDays(31)
        assertNull(service.userForToken(second.token))
    }

    @Test
    fun invitationWorksOnceAndExpires() = runBlocking {
        val ana = assertIs<Result.Success>(service.setUp(request)).session.user
        val guest = SetupRequest("", "bia", "Bia", "another-long-password")
        assertIs<Result.Rejected>(service.register(guest.copy(code = "right-code")))

        val code = service.invite(ana).code
        assertIs<Result.Rejected>(service.register(guest.copy(code = code, username = "ana.test")))
        assertIs<Result.Success>(service.register(guest.copy(code = " ${code.lowercase()} ")))
        assertIs<Result.Rejected>(service.register(guest.copy(code = code, username = "carla")))
        assertEquals(listOf("Ana", "Bia"), service.householdUsers().map { it.name })

        val late = service.invite(ana).code
        now += Duration.ofDays(8)
        assertIs<Result.Rejected>(service.register(guest.copy(code = late, username = "carla")))
        Unit
    }
}
