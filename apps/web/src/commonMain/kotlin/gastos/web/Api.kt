package gastos.web

import gastos.contracts.ApiError
import gastos.contracts.LoginRequest
import gastos.contracts.SetupRequest
import gastos.contracts.SystemStatus
import gastos.contracts.User
import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.serialization.kotlinx.json.json

class ApiException(message: String) : Exception(message)

class Api(private val baseUrl: String) {
    private val http = HttpClient {
        install(ContentNegotiation) { json() }
    }

    suspend fun status(): SystemStatus = http.get("$baseUrl/api/status").orThrow().body()

    suspend fun me(): User? {
        val response = http.get("$baseUrl/api/identity/me")
        return if (response.status == HttpStatusCode.Unauthorized) null else response.orThrow().body()
    }

    suspend fun setUp(request: SetupRequest): User = http.post("$baseUrl/api/identity/setup") {
        contentType(ContentType.Application.Json)
        setBody(request)
    }.orThrow().body()

    suspend fun logIn(request: LoginRequest): User = http.post("$baseUrl/api/identity/login") {
        contentType(ContentType.Application.Json)
        setBody(request)
    }.orThrow().body()

    suspend fun logOut() {
        http.post("$baseUrl/api/identity/logout").orThrow()
    }

    private suspend fun HttpResponse.orThrow(): HttpResponse {
        if (status.isSuccess()) return this
        if (status == HttpStatusCode.TooManyRequests) throw ApiException("Muitas tentativas. Espere um minuto.")
        throw ApiException(runCatching { body<ApiError>().message }.getOrDefault("O servidor respondeu ${status.value}"))
    }
}
