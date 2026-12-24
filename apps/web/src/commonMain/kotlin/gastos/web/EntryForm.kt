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
import gastos.contracts.Category
import gastos.contracts.Entry
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.LedgerOptions
import gastos.model.CalendarDate
import gastos.model.Money

/** Creates an entry, or edits the given one. */
@Composable
fun EntryForm(
    api: Api,
    platform: Platform,
    spaceName: String,
    spaceId: String,
    options: LedgerOptions,
    entry: Entry?,
    onDone: () -> Unit,
    onDeleted: (Entry) -> Unit,
    onSessionEnded: () -> Unit,
) {
    // Kept across retries, so sending again after a lost connection does not create a second entry.
    val id = remember { entry?.id ?: newId() }
    var kind by remember { mutableStateOf(entry?.kind ?: EntryKind.EXPENSE) }
    var amount by remember { mutableStateOf(entry?.let { Money(it.amountCents).format().removePrefix("R$ ") }.orEmpty()) }
    var description by remember { mutableStateOf(entry?.description.orEmpty()) }
    var date by remember { mutableStateOf((entry?.let { CalendarDate.parse(it.date) } ?: platform.today()).format()) }
    var categoryId by remember { mutableStateOf(entry?.categoryId) }
    var accountId by remember { mutableStateOf(entry?.accountId ?: options.accounts.firstOrNull()?.id) }
    val runner = rememberActionRunner(onSessionEnded)

    // An archived account or category still shows up when the entry being edited uses it.
    val accounts = options.accounts.withItem(entry?.let { Account(it.accountId, it.accountName) }) { it.id }
    val categories = options.categories.withItem(entry?.let { Category(it.categoryId, it.kind, it.categoryName) }) { it.id }
        .filter { it.kind == kind }

    val save: () -> Unit = {
        val money = Money.parse(amount)
        val day = CalendarDate.parseTyped(date)
        val account = accountId
        val category = categoryId
        when {
            money == null || money <= Money.ZERO -> runner.error = "Informe um valor, como 25,90"
            day == null -> runner.error = "Informe a data no formato dia/mês/ano"
            category == null -> runner.error = "Escolha uma categoria"
            account == null -> runner.error = "Escolha uma conta"
            else -> runner.run {
                api.saveEntry(spaceId, id, EntryInput(kind, money.cents, description, day.iso, account, category))
                onDone()
            }
        }
    }

    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Title(if (entry == null) "Novo lançamento" else "Editar lançamento")
        TextButton(onClick = onDone) { Text("Cancelar") }
    }
    Text("Espaço: $spaceName", color = MaterialTheme.colorScheme.onSurfaceVariant)

    Choices(EntryKind.entries, kind, { if (it == EntryKind.EXPENSE) "Gasto" else "Receita" }) {
        if (it != kind) categoryId = null
        kind = it
    }
    Field("Valor em reais", amount, keyboard = KeyboardType.Decimal) { amount = it }
    Text("Categoria", style = MaterialTheme.typography.titleSmall)
    Choices(categories, categories.find { it.id == categoryId }, { it.name }) { categoryId = it.id }
    Field("Descrição (opcional)", description, onSubmit = save) { description = it.take(120) }
    Field("Data", date, onSubmit = save) { date = it }
    val today = platform.today()
    Choices(listOf(today, today.previousDay()), CalendarDate.parseTyped(date), { if (it == today) "Hoje" else "Ontem" }) {
        date = it.format()
    }
    Text("Conta", style = MaterialTheme.typography.titleSmall)
    Choices(accounts, accounts.find { it.id == accountId }, { it.name }) { accountId = it.id }

    SubmitButton("Salvar", runner, onClick = save)
    if (entry != null) {
        TextButton(
            enabled = !runner.running,
            onClick = {
                runner.run {
                    api.deleteEntry(spaceId, entry.id)
                    onDeleted(entry)
                }
            },
        ) { Text("Apagar lançamento", color = MaterialTheme.colorScheme.error) }
    }
}

private fun <T> List<T>.withItem(item: T?, id: (T) -> String): List<T> =
    if (item == null || any { id(it) == id(item) }) this else this + item
