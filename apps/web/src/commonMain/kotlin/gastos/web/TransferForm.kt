package gastos.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.text.input.KeyboardType
import gastos.contracts.Account
import gastos.contracts.AccountBalance
import gastos.contracts.EntryKind
import gastos.contracts.LedgerOptions
import gastos.contracts.Transfer
import gastos.contracts.TransferInput
import gastos.model.CalendarDate
import gastos.model.Money

/** Creates a transfer between two accounts of the space, or edits the given one. */
@Composable
fun TransferForm(
    api: Api,
    platform: Platform,
    spaceName: String,
    spaceId: String,
    options: LedgerOptions,
    balances: List<AccountBalance>,
    transfer: Transfer?,
    onDone: () -> Unit,
    onUndoable: (message: String, undo: suspend () -> Unit) -> Unit,
    /** Switches to the form for an expense or an income. */
    onEntry: (EntryKind) -> Unit,
    onSessionEnded: () -> Unit,
) {
    // Kept across retries, so sending again after a lost connection does not create a second transfer.
    val id = remember { transfer?.id ?: newId() }
    var amount by remember {
        mutableStateOf(transfer?.let { Money(it.amountCents).format().removePrefix("R$ ") }.orEmpty())
    }
    var description by remember { mutableStateOf(transfer?.description.orEmpty()) }
    var date by remember {
        mutableStateOf((transfer?.let { CalendarDate.parse(it.date) } ?: platform.today()).format())
    }
    var fromId by remember { mutableStateOf(transfer?.fromAccountId) }
    var toId by remember { mutableStateOf(transfer?.toAccountId) }
    val runner = rememberActionRunner(onSessionEnded)

    val accounts = options.accounts.filter { it.card == null }
        .withItem(transfer?.let { Account(it.fromAccountId, it.fromAccountName) }) { it.id }
        .withItem(transfer?.let { Account(it.toAccountId, it.toAccountName) }) { it.id }

    val save: () -> Unit = {
        val money = Money.parse(amount)
        val day = CalendarDate.parseTyped(date)
        val from = fromId
        val to = toId
        when {
            money == null || money <= Money.ZERO -> runner.error = "Informe um valor, como 25,90"
            from == null || to == null -> runner.error = "Escolha de qual conta sai e em qual entra"
            from == to -> runner.error = "Escolha duas contas diferentes"
            day == null -> runner.error = "Informe a data no formato dia/mês/ano"
            else -> runner.run {
                api.saveTransfer(spaceId, id, TransferInput(money.cents, description, day.iso, from, to))
                onDone()
            }
        }
    }

    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Title(if (transfer == null) "Novo lançamento" else "Editar transferência")
        TextButton(onClick = onDone) { Text("Cancelar") }
    }
    Text("Espaço: $spaceName", color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (transfer == null) {
        Choices(EntryType.entries, EntryType.TRANSFER, { it.label }) {
            when (it) {
                EntryType.EXPENSE -> onEntry(EntryKind.EXPENSE)
                EntryType.INCOME -> onEntry(EntryKind.INCOME)
                EntryType.TRANSFER -> {}
            }
        }
    }
    if (accounts.size < 2) {
        Text("Para transferir, este espaço precisa de duas contas. Crie outra em Ajustes.")
        return
    }

    Field("Valor em reais", amount, keyboard = KeyboardType.Decimal) { amount = it }
    Text("Sai de", style = MaterialTheme.typography.titleSmall)
    AccountChoices(accounts, fromId, balances) {
        fromId = it.id
        // With only two accounts, the other one is the obvious destination.
        if (accounts.size == 2) toId = accounts.first { other -> other.id != it.id }.id
    }
    Text("Entra em", style = MaterialTheme.typography.titleSmall)
    AccountChoices(accounts, toId, balances) {
        toId = it.id
        if (accounts.size == 2) fromId = accounts.first { other -> other.id != it.id }.id
    }
    Field("Descrição (opcional)", description, onSubmit = save) { description = it.take(120) }
    Field("Data", date, onSubmit = save) { date = it }
    RecentDays(platform.today(), date) { date = it }

    SubmitButton("Salvar", runner, onClick = save)
    if (transfer != null) {
        SecondaryAction("Apagar transferência", runner) {
            api.deleteTransfer(spaceId, transfer.id)
            onUndoable("Transferência apagada") { api.saveTransfer(spaceId, transfer.id, transfer.toInput()) }
        }
    }
}

fun Transfer.toInput() = TransferInput(amountCents, description, date, fromAccountId, toAccountId, statementMonth)
