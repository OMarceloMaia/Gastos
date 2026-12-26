package gastos.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import gastos.contracts.LoginRequest
import gastos.contracts.SetupRequest
import gastos.contracts.SystemStatus
import gastos.contracts.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

private sealed interface Screen {
    data object Loading : Screen
    data class Offline(val reason: String) : Screen
    data class LoggedOut(val status: SystemStatus) : Screen
    data class LoggedIn(val user: User) : Screen
}

@Composable
fun App(api: Api, platform: Platform, font: FontFamily) {
    var screen by remember { mutableStateOf<Screen>(Screen.Loading) }
    var attempt by remember { mutableStateOf(0) }

    LaunchedEffect(attempt) {
        screen = Screen.Loading
        screen = try {
            coroutineScope {
                val status = async { api.status() }
                val user = async { api.me() }
                user.await()?.let { Screen.LoggedIn(it) } ?: Screen.LoggedOut(status.await())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Screen.Offline(e.message ?: "Sem resposta")
        }
    }

    GastosTheme(font) {
        CompositionLocalProvider(LocalMotion provides !platform.reducesMotion) {
            Surface(Modifier.fillMaxSize()) {
                when (val current = screen) {
                    Screen.Loading -> CenteredColumn { CircularProgressIndicator() }
                    is Screen.Offline -> CenteredColumn {
                        Title("Não consegui falar com o servidor")
                        Text(current.reason)
                        Button(onClick = { attempt++ }) { Text("Tentar de novo") }
                    }
                    is Screen.LoggedOut -> CenteredColumn {
                        val onLoggedIn = { user: User -> screen = Screen.LoggedIn(user) }
                        if (current.status.needsSetup) {
                            NewAccountScreen(
                                title = "Criar a primeira conta",
                                help = "O código é a senha que o Umbrel mostra para este app. No computador, ele aparece no terminal.",
                                codeLabel = "Código de configuração",
                                create = api::setUp,
                                onLoggedIn = onLoggedIn,
                            )
                        } else {
                            LoginScreen(api, onLoggedIn)
                        }
                    }
                    is Screen.LoggedIn -> LedgerScreen(api, platform, current.user, onLoggedOut = { attempt++ })
                }
            }
        }
    }
}

@Composable
private fun CenteredColumn(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun NewAccountScreen(
    title: String,
    help: String,
    codeLabel: String,
    create: suspend (SetupRequest) -> User,
    onLoggedIn: (User) -> Unit,
) {
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val runner = rememberActionRunner()
    val ready = code.isNotBlank() && name.isNotBlank() && username.isNotBlank() && password.length >= 10
    val submit = { if (ready) runner.run { onLoggedIn(create(SetupRequest(code, username, name, password))) } }

    Title(title)
    Text(help)
    Field(codeLabel, code) { code = it }
    Field("Seu nome", name) { name = it }
    Field("Login", username) { username = it }
    Field("Senha, com pelo menos 10 caracteres", password, hidden = true, onSubmit = submit) { password = it }
    SubmitButton("Criar conta", runner, ready, submit)
}

@Composable
private fun LoginScreen(api: Api, onLoggedIn: (User) -> Unit) {
    var hasInvitation by remember { mutableStateOf(false) }
    if (hasInvitation) {
        NewAccountScreen(
            title = "Entrar com convite",
            help = "Peça um convite a quem já usa o sistema. Ele fica em Ajustes.",
            codeLabel = "Convite",
            create = api::register,
            onLoggedIn = onLoggedIn,
        )
        TextButton(onClick = { hasInvitation = false }) { Text("Já tenho conta") }
        return
    }

    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    val runner = rememberActionRunner()
    val ready = username.isNotBlank() && password.isNotBlank()
    val submit = { if (ready) runner.run { onLoggedIn(api.logIn(LoginRequest(username, password))) } }

    Title("Entrar")
    Field("Login", username) { username = it }
    Field("Senha", password, hidden = true, onSubmit = submit) { password = it }
    SubmitButton("Entrar", runner, ready, submit)
    TextButton(onClick = { hasInvitation = true }) { Text("Tenho um convite") }
}
