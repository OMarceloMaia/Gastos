package gastos.app

import gastos.server.Config
import gastos.server.CopyFolders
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
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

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
            "\"amountCents\":1990",
        )
        assertContains(client.get("/api/ledger/$space/export.csv") { header(HttpHeaders.Cookie, session) }.bodyAsText(), "-19,90")

        val rule = "/api/ledger/$space/recurring/7d444840-9dc0-11d1-b245-5ffdce74fad3"
        val rent = """{"kind":"EXPENSE","amountCents":5000,"description":"Aluguel","date":"2026-12-05","accountId":"${ids[0]}","categoryId":"${ids[2]}"}"""
        suspend fun put(path: String, body: String) = client.put(path) {
            header(HttpHeaders.Cookie, session)
            contentType(ContentType.Application.Json)
            setBody(body)
        }.status
        assertEquals(HttpStatusCode.NoContent, put(rule, """{"entry":$rent,"intervalMonths":1}"""))
        assertEquals(
            HttpStatusCode.NoContent,
            put("$rule/2026-12", """{"entryId":"7d444840-9dc0-11d1-b245-5ffdce74fad4","entry":$rent}"""),
        )
        assertEquals(HttpStatusCode.NoContent, client.put("$rule/2027-01/skip") { header(HttpHeaders.Cookie, session) }.status)
        val december = client.get("/api/ledger/$space/entries?month=2026-12") { header(HttpHeaders.Cookie, session) }.bodyAsText()
        assertContains(december, "\"amountCents\":5000")

        val accounts = "/api/ledger/$space/accounts"
        assertEquals(HttpStatusCode.NoContent, put("$accounts/${ids[0]}/balance", """{"balanceCents":100000,"date":"2026-12-24"}"""))
        val transfer = """{"amountCents":2500,"description":"","date":"2026-12-24","fromAccountId":"${ids[0]}","toAccountId":"${ids[1]}"}"""
        assertEquals(HttpStatusCode.NoContent, put("/api/ledger/$space/transfers/7d444840-9dc0-11d1-b245-5ffdce74fad5", transfer))
        assertContains(
            client.get("/api/ledger/$space/balances?date=2026-12-24") { header(HttpHeaders.Cookie, session) }.bodyAsText(),
            "\"balanceCents\":97500",
        )

        val card = "7d444840-9dc0-11d1-b245-5ffdce74fad6"
        assertEquals(HttpStatusCode.NoContent, put("$accounts/$card", """{"name":"Cartão","card":{"closingDay":3,"dueDay":10}}"""))
        val split = """{"kind":"EXPENSE","amountCents":10000,"description":"","date":"2026-12-24","accountId":"$card","categoryId":"${ids[2]}","installments":2}"""
        assertEquals(HttpStatusCode.NoContent, put("/api/ledger/$space/entries/7d444840-9dc0-11d1-b245-5ffdce74fad7", split))
        assertContains(
            client.get("/api/ledger/$space/cards/$card/statements/2027-01") { header(HttpHeaders.Cookie, session) }.bodyAsText(),
            "\"totalCents\":5000",
        )
        assertContains(
            client.get("/api/ledger/$space/cards?from=2026-12") { header(HttpHeaders.Cookie, session) }.bodyAsText(),
            "\"month\":\"2027-02\"",
        )
        assertContains(
            client.get("/api/ledger/$space/entries?month=2027-01") { header(HttpHeaders.Cookie, session) }.bodyAsText(),
            "\"totalCents\":5000",
        )
        assertContains(
            client.get("/api/ledger/$space/entries?month=2027-02") { header(HttpHeaders.Cookie, session) }.bodyAsText(),
            "\"installment\":2",
        )

        assertContains(
            client.get("/api/ledger/$space/summary?month=2026-12&today=2026-12-24") { header(HttpHeaders.Cookie, session) }.bodyAsText(),
            "\"expenseCents\":6990",
        )
        assertEquals(
            HttpStatusCode.NoContent,
            put("/api/ledger/$space/budget?from=2026-12", """{"limits":[{"categoryId":"${ids[2]}","limitCents":50000}]}"""),
        )
        for ((path, expected) in listOf(
            "summary?month=2027-01&today=2026-12-24" to "\"limitCents\":50000",
            "budget?month=2026-12" to "\"limitCents\":50000",
            "outlook?today=2026-12-24" to "\"month\":\"2027-12\"",
        )) {
            assertContains(client.get("/api/ledger/$space/$path") { header(HttpHeaders.Cookie, session) }.bodyAsText(), expected)
        }
        assertContains(
            client.get("/api/ledger/$space/forecast?today=2026-12-24&days=30") { header(HttpHeaders.Cookie, session) }.bodyAsText(),
            "\"balanceCents\":97500",
        )
        assertContains(
            client.get("/api/ledger/$space/search?today=2026-12-26&text=p%C3%A3o") { header(HttpHeaders.Cookie, session) }.bodyAsText(),
            "\"amountCents\":1990",
        )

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

    @Test
    fun aBackupMovesEverythingToANewServer() {
        lateinit var file: String
        onNewServer { session, spaces ->
            spaces.forEachIndexed { index, space ->
                val ids = get("/api/ledger/$space/options", session).ids()
                put(
                    "/api/ledger/$space/entries/7d444840-9dc0-11d1-b245-5ffdce74fad$index",
                    """{"kind":"EXPENSE","amountCents":${index + 1}990,"description":"","date":"2026-12-24","accountId":"${ids[0]}","categoryId":"${ids[2]}"}""",
                    session,
                )
            }
            val response = client.get("/api/backup?today=2026-12-25") { header(HttpHeaders.Cookie, session) }
            assertEquals("attachment; filename=\"gastos-2026-12-25.json\"", response.headers[HttpHeaders.ContentDisposition])
            file = response.bodyAsText()
            assertFalse("password" in file || "pbkdf2" in file)
            assertEquals(HttpStatusCode.Unauthorized, client.get("/api/backup?today=2026-12-25").status)
            assertEquals(HttpStatusCode.Unauthorized, post("/api/backup/restore?spaces=${spaces[0]}", file, null).status)
        }
        onNewServer { session, spaces ->
            val (personal, home) = spaces
            suspend fun expenses(space: String) = get("/api/ledger/$space/summary?month=2026-12&today=2026-12-24", session).substringAfter("\"expenseCents\":").substringBefore(',')
            val preview = post("/api/backup/preview", file, session).bodyAsText()
            assertContains(preview, "\"createdOn\":\"2026-12-25\"")
            assertContains(preview, "1 lançamento")
            assertEquals("0", expenses(personal))

            // Only the chosen space changes.
            assertEquals(HttpStatusCode.NoContent, post("/api/backup/restore?spaces=$personal", file, session).status)
            assertEquals(listOf("1990", "0"), listOf(expenses(personal), expenses(home)))
            assertEquals(HttpStatusCode.NoContent, post("/api/backup/restore?spaces=$personal,$home", file, session).status)
            assertEquals(listOf("1990", "2990"), listOf(expenses(personal), expenses(home)))

            for (path in listOf("restore?spaces=", "restore?spaces=$personal,other")) {
                assertEquals(HttpStatusCode.BadRequest, post("/api/backup/$path", file, session).status)
            }
            for (bad in listOf("", "oi", "[]", "{}", file.dropLast(5), file.replace("\"gastos\"", "\"other\""), file.replace("\"ledger\"", "\"goals\""))) {
                assertEquals(HttpStatusCode.BadRequest, post("/api/backup/preview", bad, session).status, bad.take(60))
                assertEquals(HttpStatusCode.BadRequest, post("/api/backup/restore?spaces=$personal", bad, session).status)
            }
            assertEquals(HttpStatusCode.PayloadTooLarge, post("/api/backup/preview", "x".repeat(20 * 1024 * 1024 + 1), session).status)
            assertEquals("1990", expenses(personal))
        }
    }

    @Test
    fun onlyASharedSpaceReceivesExpensesAndItNeverShowsTheAccount() = onNewServer { ana, (personal, home) ->
        val code = post("/api/identity/invitations", "", ana).bodyAsText().substringAfter("\"code\":\"").substringBefore('"')
        val bia = post("/api/identity/register", """{"code":"$code","username":"bia","name":"Bia","password":"another-long-password"}""", null)
            .headers[HttpHeaders.SetCookie].orEmpty().substringBefore(';')
        val hers = get("/api/spaces", bia).ids().first { it != home }
        val ids = get("/api/ledger/$personal/options", ana).ids()
        suspend fun save(target: String) = client.put("/api/ledger/$personal/entries/7d444840-9dc0-11d1-b245-5ffdce74fad2") {
            header(HttpHeaders.Cookie, ana)
            contentType(ContentType.Application.Json)
            setBody(
                """{"kind":"EXPENSE","amountCents":1990,"description":"Pão","date":"2026-12-24","accountId":"${ids[0]}","categoryId":"${ids[2]}","sharedWith":"$target"}""",
            )
        }
        listOf(hers, personal, "other").forEach { assertEquals(HttpStatusCode.BadRequest, save(it).status, it) }
        assertEquals(HttpStatusCode.NoContent, save(home).status)
        for (path in listOf("entries?month=2026-12", "search?today=2026-12-26&text=pao", "export.csv")) {
            val seen = get("/api/ledger/$home/$path", bia)
            assertContains(seen, "Pão")
            assertFalse(ids[0] in seen || "Conta corrente" in seen, path)
        }
        assertEquals(HttpStatusCode.NotFound, client.get("/api/ledger/$personal/entries?month=2026-12") { header(HttpHeaders.Cookie, bia) }.status)
    }

    @Test
    fun aCopyRestoresOnlyTheSpacesOfWhoAsks() = onNewServer(copies = true) { ana, (personal, home) ->
        val code = post("/api/identity/invitations", "", ana).bodyAsText().substringAfter("\"code\":\"").substringBefore('"')
        val bia = post("/api/identity/register", """{"code":"$code","username":"bia","name":"Bia","password":"another-long-password"}""", null)
            .headers[HttpHeaders.SetCookie].orEmpty().substringBefore(';')
        val hers = get("/api/spaces", bia).ids().first { it != home }
        suspend fun save(space: String, session: String, cents: Int) {
            val ids = get("/api/ledger/$space/options", session).ids()
            put(
                "/api/ledger/$space/entries/${java.util.UUID.nameUUIDFromBytes(space.toByteArray())}",
                """{"kind":"EXPENSE","amountCents":$cents,"description":"Pão","date":"2026-12-24","accountId":"${ids[0]}","categoryId":"${ids[2]}"}""",
                session,
            )
        }
        suspend fun cents(space: String, session: String) = Regex("\"amountCents\":(\\d+)")
            .find(get("/api/ledger/$space/entries?month=2026-12", session))?.groupValues?.get(1)
        save(personal, ana, 1000)
        save(hers, bia, 2000)

        assertEquals(HttpStatusCode.Unauthorized, client.get("/api/backup/copies").status)
        assertEquals(HttpStatusCode.Unauthorized, post("/api/backup/copies", "", null).status)
        val view = post("/api/backup/copies", "", ana).bodyAsText()
        val name = Regex("gastos-[\\w-]+-manual\\.db").find(view)?.value.orEmpty()
        assertContains(view, "\"extra\":null")
        save(personal, ana, 1111)
        save(hers, bia, 2222)

        val preview = get("/api/backup/copies/$name/preview", ana)
        assertContains(preview, "1 lançamento")
        assertFalse(hers in preview)
        assertEquals(HttpStatusCode.BadRequest, post("/api/backup/copies/$name/restore?spaces=$hers", "", ana).status)
        assertEquals(HttpStatusCode.Unauthorized, post("/api/backup/copies/$name/restore?spaces=$personal", "", null).status)
        assertEquals(HttpStatusCode.NotFound, post("/api/backup/copies/gastos-2020-01-01.db/restore?spaces=$personal", "", ana).status)
        assertEquals("1111" to "2222", cents(personal, ana) to cents(hers, bia))

        assertEquals(HttpStatusCode.NoContent, post("/api/backup/copies/$name/restore?spaces=$personal", "", ana).status)
        assertEquals("1000" to "2222", cents(personal, ana) to cents(hers, bia))
        assertContains(get("/api/backup/copies", bia), "BEFORE_RESTORE")
    }

    @Test
    fun theBrowserKeepsTheWebAppUntilItChanges() {
        val dir = Files.createTempDirectory("web").toFile()
        dir.resolve("index.html").writeText("""<script src="gastos.js"></script>""")
        dir.resolve("a1b2.wasm").writeText("wasm")
        suspend fun ApplicationTestBuilder.script() = client.get("/").run {
            assertEquals("no-cache", headers[HttpHeaders.CacheControl])
            Regex("gastos\\.js\\?v=\\w{16}").find(bodyAsText())?.value.orEmpty()
        }
        val scripts = listOf("one", "two", "two").map { content ->
            dir.resolve("gastos.js").writeText(content)
            lateinit var script: String
            onNewServer(dir) { _, _ ->
                script = script()
                for (path in listOf(script, "a1b2.wasm")) {
                    assertContains(client.get("/$path").headers[HttpHeaders.CacheControl].orEmpty(), "max-age=31536000")
                }
                assertEquals("application/wasm", client.get("/a1b2.wasm").headers[HttpHeaders.ContentType])
                assertEquals(content, client.get("/$script").bodyAsText())
                assertEquals(HttpStatusCode.NotFound, client.get("/missing.js").status)
            }
            script
        }
        assertTrue(scripts.all { it.isNotEmpty() } && scripts[0] != scripts[1] && scripts[1] == scripts[2], scripts.toString())
    }

    /** Runs with one signed in person, and the ids of the personal and the home space. */
    private fun onNewServer(
        web: File? = null,
        copies: Boolean = false,
        block: suspend ApplicationTestBuilder.(session: String, spaces: List<String>) -> Unit,
    ) = testApplication {
        val dir = Files.createTempDirectory("gastos")
        val database = Database.open(dir.resolve("test.db"), features.associate { it.id to it.migrations })
        val folders = CopyFolders(dir.resolve("backups"), null).takeIf { copies }
        application { gastos(database, Config("test", "abc", secureCookie = false, folders), features, web ?: dir.toFile()) }
        val setup = post("/api/identity/setup", """{"code":"abc","username":"ana","name":"Ana","password":"a-long-password"}""", null)
        val session = assertNotNull(setup.headers[HttpHeaders.SetCookie]).substringBefore(';')
        block(session, get("/api/spaces", session).ids())
        database.close()
    }

    private suspend fun ApplicationTestBuilder.get(path: String, session: String) =
        client.get(path) { header(HttpHeaders.Cookie, session) }.bodyAsText()

    private suspend fun ApplicationTestBuilder.post(path: String, body: String, session: String?) = client.post(path) {
        session?.let { header(HttpHeaders.Cookie, it) }
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun ApplicationTestBuilder.put(path: String, body: String, session: String) = assertEquals(
        HttpStatusCode.NoContent,
        client.put(path) {
            header(HttpHeaders.Cookie, session)
            contentType(ContentType.Application.Json)
            setBody(body)
        }.status,
    )

    private fun String.ids() = Regex("\"id\":\"([^\"]+)\"").findAll(this).map { it.groupValues[1] }.toList()
}
