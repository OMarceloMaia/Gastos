package gastos.app

import gastos.server.Config
import gastos.server.Database
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.io.File
import java.nio.file.Path
import java.security.SecureRandom

fun main() {
    val env = System.getenv()
    val setupCode = env["SETUP_CODE"]?.takeIf { it.isNotBlank() } ?: randomSetupCode()
    val config = Config(
        version = env["APP_VERSION"] ?: "dev",
        setupCode = setupCode,
        secureCookie = env["SECURE_COOKIE"] == "true",
    )
    val database = Database.open(
        Path.of(env["DB_PATH"] ?: "data/gastos.db"),
        features.associate { it.id to it.migrations },
    )
    Runtime.getRuntime().addShutdownHook(Thread { database.close() })

    embeddedServer(Netty, port = env["PORT"]?.toInt() ?: 8080, host = "0.0.0.0") {
        gastos(database, config, features, File(env["WEB_DIR"] ?: "web"))
    }.start(wait = true)
}

private fun randomSetupCode(): String {
    val code = (1..8).map { "ABCDEFGHJKMNPQRSTUVWXYZ23456789"[SecureRandom().nextInt(31)] }.joinToString("")
    println("Setup code for the first account: $code")
    return code
}
