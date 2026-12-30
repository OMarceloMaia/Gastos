package gastos.web

import gastos.contracts.AccountBalance
import gastos.contracts.AccountInput
import gastos.contracts.ApiError
import gastos.contracts.BackupPreview
import gastos.contracts.BalanceInput
import gastos.contracts.BudgetInput
import gastos.contracts.BudgetView
import gastos.contracts.CardOverview
import gastos.contracts.CategoryInput
import gastos.contracts.ConfirmInput
import gastos.contracts.CopiesView
import gastos.contracts.Entry
import gastos.contracts.EntryInput
import gastos.contracts.ForecastView
import gastos.contracts.HouseholdUser
import gastos.contracts.Invitation
import gastos.contracts.LedgerOptions
import gastos.contracts.LoginRequest
import gastos.contracts.MonthBillInput
import gastos.contracts.MonthView
import gastos.contracts.OutlookView
import gastos.contracts.RecurrenceAfterDelete
import gastos.contracts.RecurringInput
import gastos.contracts.RecurringRule
import gastos.contracts.SearchView
import gastos.contracts.SetupRequest
import gastos.contracts.Space
import gastos.contracts.StatementView
import gastos.contracts.SummaryView
import gastos.contracts.SystemStatus
import gastos.contracts.TransferInput
import gastos.contracts.User
import gastos.model.CalendarDate
import gastos.model.Month
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpResponseValidator
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.timeout
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.CancellationException

class ApiException(message: String, val sessionEnded: Boolean = false) : Exception(message)

class Api(private val baseUrl: String) {
    private val http = HttpClient {
        install(ContentNegotiation) { json() }
        // A phone that changes networks may never get an answer.
        install(HttpTimeout) { requestTimeoutMillis = 20_000 }
        HttpResponseValidator {
            handleResponseExceptionWithRequest { cause, _ ->
                if (cause is CancellationException || cause is ApiException) throw cause
                throw ApiException("Sem resposta do servidor. Confira a conexão e tente de novo.")
            }
        }
    }

    /** A file served next to the page, such as a font. */
    suspend fun file(path: String): ByteArray = http.get("$baseUrl$path").orThrow().body()

    suspend fun status(): SystemStatus = http.get("$baseUrl/api/status").orThrow().body()

    suspend fun me(): User? {
        val response = http.get("$baseUrl/api/identity/me")
        return if (response.status == HttpStatusCode.Unauthorized) null else response.orThrow().body()
    }

    suspend fun setUp(request: SetupRequest): User = postJson("/api/identity/setup", request).body()

    suspend fun register(request: SetupRequest): User = postJson("/api/identity/register", request).body()

    suspend fun logIn(request: LoginRequest): User = postJson("/api/identity/login", request).body()

    suspend fun logOut() {
        http.post("$baseUrl/api/identity/logout").orThrow()
    }

    suspend fun users(): List<HouseholdUser> = http.get("$baseUrl/api/identity/users").orThrow().body()

    suspend fun invite(): Invitation = http.post("$baseUrl/api/identity/invitations").orThrow().body()

    suspend fun spaces(): List<Space> = http.get("$baseUrl/api/spaces").orThrow().body()

    suspend fun options(spaceId: String): LedgerOptions = http.get("$baseUrl/api/ledger/$spaceId/options").orThrow().body()

    /** Only in the space it belongs to. */
    suspend fun entry(spaceId: String, id: String): Entry = http.get("$baseUrl/api/ledger/$spaceId/entries/$id").orThrow().body()

    suspend fun month(spaceId: String, month: Month): MonthView =
        http.get("$baseUrl/api/ledger/$spaceId/entries?month=${month.iso}").orThrow().body()

    suspend fun summary(spaceId: String, month: Month, today: CalendarDate): SummaryView =
        http.get("$baseUrl/api/ledger/$spaceId/summary?month=${month.iso}&today=${today.iso}").orThrow().body()

    suspend fun forecast(spaceId: String, today: CalendarDate, days: Int): ForecastView =
        http.get("$baseUrl/api/ledger/$spaceId/forecast?today=${today.iso}&days=$days").orThrow().body()

    suspend fun outlook(spaceId: String, today: CalendarDate): OutlookView =
        http.get("$baseUrl/api/ledger/$spaceId/outlook?today=${today.iso}").orThrow().body()

    suspend fun budget(spaceId: String, month: Month): BudgetView =
        http.get("$baseUrl/api/ledger/$spaceId/budget?month=${month.iso}").orThrow().body()

    /** Replaces the limits from the month on. */
    suspend fun saveBudget(spaceId: String, from: Month, budget: BudgetInput) =
        putJson("/api/ledger/$spaceId/budget?from=${from.iso}", budget)

    /** Looks at every month. */
    suspend fun search(spaceId: String, today: CalendarDate, text: String): SearchView =
        http.get("$baseUrl/api/ledger/$spaceId/search?today=${today.iso}") { parameter("text", text) }.orThrow().body()

    /** The cards with their statements from the given month on, plus older ones that were not fully paid. */
    suspend fun cards(spaceId: String, from: Month): List<CardOverview> =
        http.get("$baseUrl/api/ledger/$spaceId/cards?from=${from.iso}").orThrow().body()

    suspend fun statement(spaceId: String, cardId: String, month: Month): StatementView =
        http.get("$baseUrl/api/ledger/$spaceId/cards/$cardId/statements/${month.iso}").orThrow().body()

    suspend fun saveEntry(spaceId: String, id: String, entry: EntryInput) = putJson("/api/ledger/$spaceId/entries/$id", entry)

    suspend fun deleteEntry(spaceId: String, id: String, recurrence: RecurrenceAfterDelete = RecurrenceAfterDelete.PENDING) {
        val option = when (recurrence) {
            RecurrenceAfterDelete.PENDING -> ""
            RecurrenceAfterDelete.SKIP -> "?recurring=skip"
            RecurrenceAfterDelete.END -> "?recurring=end"
        }
        delete("/api/ledger/$spaceId/entries/$id$option")
    }

    suspend fun balances(spaceId: String, date: CalendarDate): List<AccountBalance> =
        http.get("$baseUrl/api/ledger/$spaceId/balances?date=${date.iso}").orThrow().body()

    suspend fun setBalance(spaceId: String, accountId: String, balance: BalanceInput) =
        putJson("/api/ledger/$spaceId/accounts/$accountId/balance", balance)

    suspend fun saveTransfer(spaceId: String, id: String, transfer: TransferInput) =
        putJson("/api/ledger/$spaceId/transfers/$id", transfer)

    suspend fun deleteTransfer(spaceId: String, id: String) = delete("/api/ledger/$spaceId/transfers/$id")

    suspend fun recurringRules(spaceId: String): List<RecurringRule> =
        http.get("$baseUrl/api/ledger/$spaceId/recurring").orThrow().body()

    suspend fun saveRecurring(spaceId: String, id: String, rule: RecurringInput) =
        putJson("/api/ledger/$spaceId/recurring/$id", rule)

    suspend fun endRecurring(spaceId: String, id: String, from: Month) =
        delete("/api/ledger/$spaceId/recurring/$id?from=${from.iso}")

    suspend fun confirmRecurring(spaceId: String, ruleId: String, month: Month, confirmation: ConfirmInput) =
        putJson("/api/ledger/$spaceId/recurring/$ruleId/${month.iso}", confirmation)

    /** The month keeps waiting, now with the real amount. */
    suspend fun saveMonthBill(spaceId: String, ruleId: String, month: Month, bill: MonthBillInput) =
        putJson("/api/ledger/$spaceId/recurring/$ruleId/${month.iso}/bill", bill)

    suspend fun deleteMonthBill(spaceId: String, ruleId: String, month: Month) =
        delete("/api/ledger/$spaceId/recurring/$ruleId/${month.iso}/bill")

    suspend fun skipRecurring(spaceId: String, ruleId: String, month: Month) {
        http.put("$baseUrl/api/ledger/$spaceId/recurring/$ruleId/${month.iso}/skip").orThrow()
    }

    suspend fun unskipRecurring(spaceId: String, ruleId: String, month: Month) =
        delete("/api/ledger/$spaceId/recurring/$ruleId/${month.iso}/skip")

    /** Also turns an entry with the same id back into a bill. */
    suspend fun saveBill(spaceId: String, id: String, bill: EntryInput) = putJson("/api/ledger/$spaceId/bills/$id", bill)

    suspend fun deleteBill(spaceId: String, id: String) = delete("/api/ledger/$spaceId/bills/$id")

    suspend fun confirmBill(spaceId: String, id: String, entry: EntryInput) = putJson("/api/ledger/$spaceId/bills/$id/confirm", entry)

    suspend fun saveAccount(spaceId: String, id: String, account: AccountInput) =
        putJson("/api/ledger/$spaceId/accounts/$id", account)

    suspend fun archiveAccount(spaceId: String, id: String) = delete("/api/ledger/$spaceId/accounts/$id")

    suspend fun saveCategory(spaceId: String, id: String, category: CategoryInput) =
        putJson("/api/ledger/$spaceId/categories/$id", category)

    suspend fun archiveCategory(spaceId: String, id: String) = delete("/api/ledger/$spaceId/categories/$id")

    /** The whole file, as it would be downloaded. */
    suspend fun backup(today: CalendarDate): String = http.get("$baseUrl${backupPath(today)}").orThrow().bodyAsText()

    fun backupPath(today: CalendarDate): String = "/api/backup?today=${today.iso}"

    suspend fun previewBackup(file: String): BackupPreview = postFile("/api/backup/preview", file).body()

    /** Replaces the spaces with what the file has for them. */
    suspend fun restoreBackup(file: String, spaceIds: Collection<String>) {
        postFile("/api/backup/restore?spaces=${spaceIds.joinToString(",")}", file)
    }

    suspend fun copies(): CopiesView = http.get("$baseUrl/api/backup/copies").orThrow().body()

    suspend fun copyNow(): CopiesView = http.post("$baseUrl/api/backup/copies") {
        timeout { requestTimeoutMillis = 120_000 }
    }.orThrow().body()

    suspend fun previewCopy(name: String): BackupPreview = http.get("$baseUrl/api/backup/copies/$name/preview") {
        timeout { requestTimeoutMillis = 120_000 }
    }.orThrow().body()

    suspend fun restoreCopy(name: String, spaceIds: Collection<String>) {
        http.post("$baseUrl/api/backup/copies/$name/restore?spaces=${spaceIds.joinToString(",")}") {
            timeout { requestTimeoutMillis = 120_000 }
        }.orThrow()
    }

    private suspend fun postFile(path: String, file: String): HttpResponse = http.post("$baseUrl$path") {
        timeout { requestTimeoutMillis = 120_000 }
        setBody(TextContent(file, ContentType.Application.Json))
    }.orThrow()

    private suspend inline fun <reified T> postJson(path: String, body: T): HttpResponse = http.post("$baseUrl$path") {
        contentType(ContentType.Application.Json)
        setBody(body)
    }.orThrow()

    private suspend inline fun <reified T> putJson(path: String, body: T) {
        http.put("$baseUrl$path") {
            contentType(ContentType.Application.Json)
            setBody(body)
        }.orThrow()
    }

    private suspend fun delete(path: String) {
        http.delete("$baseUrl$path").orThrow()
    }

    private suspend fun HttpResponse.orThrow(): HttpResponse {
        if (status.isSuccess()) return this
        if (status == HttpStatusCode.TooManyRequests) throw ApiException("Muitas tentativas. Espere um minuto.")
        val message = runCatching { body<ApiError>().message }.getOrDefault("O servidor respondeu ${status.value}")
        throw ApiException(message, sessionEnded = status == HttpStatusCode.Unauthorized)
    }
}
