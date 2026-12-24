package gastos.app

import gastos.server.Config
import gastos.server.Database
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class ApplicationTest {

    @Test
    fun setsUpAuthenticatesAndLogsOut() = testApplication {
        val dir = Files.createTempDirectory("gastos")
        val database = Database.open(dir.resolve("test.db"), features.associate { it.id to it.migrations })
        val webDir = dir.resolve("web").toFile().apply { mkdirs() }
        webDir.resolve("index.html").writeText("page")
        application { gastos(database, Config("test", "abc", secureCookie = false), features, webDir) }

        assertContains(client.get("/api/status").bodyAsText(), "\"needsSetup\":true")
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/identity/me").status)

        val setup = client.post("/api/identity/setup") {
            contentType(ContentType.Application.Json)
            setBody("""{"code":"abc","username":"ana","name":"Ana","password":"a-long-password"}""")
        }
        assertEquals(HttpStatusCode.OK, setup.status)
        val cookie = assertNotNull(setup.headers[HttpHeaders.SetCookie])
        assertContains(cookie, "HttpOnly")
        assertContains(cookie, "SameSite=Lax")
        val session = cookie.substringBefore(';')

        assertContains(client.get("/api/identity/me") { header(HttpHeaders.Cookie, session) }.bodyAsText(), "Ana")

        val spaces = client.get("/api/spaces") { header(HttpHeaders.Cookie, session) }.bodyAsText()
        assertContains(spaces, "Casa")
        val space = assertNotNull(Regex("\"id\":\"([^\"]+)\"").find(spaces)).groupValues[1]
        val options = client.get("/api/ledger/$space/options") { header(HttpHeaders.Cookie, session) }.bodyAsText()
        val ids = Regex("\"id\":\"([^\"]+)\"").findAll(options).map { it.groupValues[1] }.toList()
        val saved = client.put("/api/ledger/$space/entries/7d444840-9dc0-11d1-b245-5ffdce74fad2") {
            header(HttpHeaders.Cookie, session)
            contentType(ContentType.Application.Json)
            setBody(
                """{"kind":"EXPENSE","amountCents":1990,"description":"Pão","date":"2026-12-24","accountId":"${ids[0]}","categoryId":"${ids[2]}"}""",
            )
        }
        assertEquals(HttpStatusCode.NoContent, saved.status)
        assertContains(
            client.get("/api/ledger/$space/entries?month=2026-12") { header(HttpHeaders.Cookie, session) }.bodyAsText(),
            "\"expenseCents\":1990",
        )
        assertContains(client.get("/api/ledger/$space/export.csv") { header(HttpHeaders.Cookie, session) }.bodyAsText(), "-19,90")
        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/ledger/$space/options").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/api/ledger/other/options") { header(HttpHeaders.Cookie, session) }.status)

        client.post("/api/identity/logout") { header(HttpHeaders.Cookie, session) }
        assertEquals(
            HttpStatusCode.Unauthorized,
            client.get("/api/identity/me") { header(HttpHeaders.Cookie, session) }.status,
        )

        assertEquals(HttpStatusCode.NotFound, client.get("/api/does-not-exist").status)
        assertEquals("page", client.get("/").bodyAsText())
        database.close()
    }
}
