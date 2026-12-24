package gastos.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import gastos.contracts.LoginRequest
import gastos.contracts.SetupRequest
import gastos.contracts.SystemStatus
import gastos.contracts.User
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface Screen {
    data object Loading : Screen
    data class Offline(val reason: String) : Screen
    data class LoggedOut(val status: SystemStatus) : Screen
    data class LoggedIn(val status: SystemStatus, val user: User) : Screen
}

@Composable
fun App(api: Api) {
    var screen by remember { mutableStateOf<Screen>(Screen.Loading) }
    var attempt by remember { mutableStateOf(0) }

    LaunchedEffect(attempt) {
        screen = Screen.Loading
        screen = try {
            val status = api.status()
            val user = api.me()
            if (user == null) Screen.LoggedOut(status) else Screen.LoggedIn(status, user)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Screen.Offline(e.message ?: "Sem resposta")
        }
    }

    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), Alignment.Center) {
                Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                    when (val current = screen) {
                        Screen.Loading -> CircularProgressIndicator()
                        is Screen.Offline -> {
                            Title("Não consegui falar com o servidor")
                            Text(current.reason)
                            Button(onClick = { attempt++ }) { Text("Tentar de novo") }
                        }
                        is Screen.LoggedOut -> {
                            val onLoggedIn = { user: User ->
                                screen = Screen.LoggedIn(current.status.copy(needsSetup = false), user)
                            }
                            if (current.status.needsSetup) SetupScreen(api, onLoggedIn) else LoginScreen(api, onLoggedIn)
                        }
                        is Screen.LoggedIn -> HomeScreen(api, current.status, current.user) { attempt++ }
                    }
                }
            }
        }
    }
}

@Composable
private fun SetupScreen(api: Api, onLoggedIn: (User) -> Unit) {
    var code by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Title("Criar a primeira conta")
    Text("O código aparece no Umbrel, nos detalhes do app, ou no log do servidor.")
    Field("Código de configuração", code) { code = it }
    Field("Seu nome", name) { name = it }
    Field("Login", username) { username = it }
    Field("Senha, com pelo menos 10 caracteres", password, hidden = true) { password = it }
    SubmitButton("Criar conta", code.isNotBlank() && name.isNotBlank() && username.isNotBlank() && password.length >= 10) {
        onLoggedIn(api.setUp(SetupRequest(code, username, name, password)))
    }
}

@Composable
private fun LoginScreen(api: Api, onLoggedIn: (User) -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    Title("Entrar")
    Field("Login", username) { username = it }
    Field("Senha", password, hidden = true) { password = it }
    SubmitButton("Entrar", username.isNotBlank() && password.isNotBlank()) {
        onLoggedIn(api.logIn(LoginRequest(username, password)))
    }
}

@Composable
private fun HomeScreen(api: Api, status: SystemStatus, user: User, onLoggedOut: () -> Unit) {
    Title("Olá, ${user.name}")
    Text("O servidor está no ar, na versão ${status.version}. Os lançamentos chegam na fase 1.")
    SubmitButton("Sair", true) {
        api.logOut()
        onLoggedOut()
    }
}

@Composable
private fun Title(text: String) = Text(text, style = MaterialTheme.typography.headlineSmall)

@Composable
private fun Field(label: String, value: String, hidden: Boolean = false, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Disables itself while submitting and shows any error right below. */
@Composable
private fun SubmitButton(text: String, enabled: Boolean, action: suspend () -> Unit) {
    val scope = rememberCoroutineScope()
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Button(
        enabled = enabled && !submitting,
        onClick = {
            submitting = true
            error = null
            scope.launch {
                try {
                    action()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    error = e.message ?: "Algo deu errado"
                } finally {
                    submitting = false
                }
            }
        },
    ) { Text(text) }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}
