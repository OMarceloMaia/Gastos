package gastos.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import gastos.contracts.AccountBalance
import gastos.contracts.BalanceInput
import gastos.model.Money

/** Shows how much each account has today and lets people correct it. */
@Composable
fun AccountsPage(
    api: Api,
    platform: Platform,
    spaceName: String,
    spaceId: String,
    balances: List<AccountBalance>,
    onChanged: () -> Unit,
    onTransfer: () -> Unit,
    onBack: () -> Unit,
    onSessionEnded: () -> Unit,
) {
    var editing by remember { mutableStateOf<String?>(null) }
    var typed by remember { mutableStateOf("") }
    val runner = rememberActionRunner(onSessionEnded)
    val known = balances.mapNotNull { it.balanceCents }

    fun save(accountId: String) {
        val balance = Money.parse(typed)
        if (balance == null) {
            runner.error = "Informe o saldo, como 1.250,00 ou -80,00"
            return
        }
        runner.run {
            api.setBalance(spaceId, accountId, BalanceInput(balance.cents, platform.today().iso))
            editing = null
            onChanged()
        }
    }

    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Title("Contas")
        TextButton(onClick = onBack) { Text("Voltar") }
    }
    Text("Espaço: $spaceName", color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (known.isNotEmpty()) {
        Text(Money(known.sum()).format(), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
    }
    Text(
        "Informe o saldo que o banco mostra hoje. Daí em diante, ele muda com cada lançamento e transferência até a data de hoje.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(onClick = onTransfer) { Text("Transferir entre contas") }

    Column(Modifier.fillMaxWidth()) {
        balances.forEach { account ->
            val balance = account.balanceCents
            Row(
                Modifier.fillMaxWidth().padding(vertical = 8.dp),
                Arrangement.spacedBy(8.dp),
                Alignment.CenterVertically,
            ) {
                Text(if (account.archived) "${account.name} (arquivada)" else account.name, Modifier.weight(1f))
                if (balance != null) Text(Money(balance).format(), fontWeight = FontWeight.Medium)
                TextButton(
                    enabled = !runner.running,
                    onClick = {
                        editing = account.id
                        typed = balance?.let { Money(it).format().replace("R$ ", "") }.orEmpty()
                        runner.error = null
                    },
                ) { Text(if (balance == null) "Informar saldo" else "Corrigir") }
            }
            if (editing == account.id) {
                Field("Saldo de hoje em reais", typed, onSubmit = { save(account.id) }) { typed = it }
                ErrorText(runner.error)
                Row {
                    TextButton(enabled = !runner.running, onClick = { save(account.id) }) { Text("Salvar") }
                    TextButton(onClick = { editing = null }) { Text("Cancelar") }
                }
            }
            HorizontalDivider()
        }
    }
}
