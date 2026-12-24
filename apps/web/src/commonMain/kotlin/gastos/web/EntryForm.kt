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
import gastos.contracts.ConfirmInput
import gastos.contracts.Entry
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.LedgerOptions
import gastos.contracts.PendingEntry
import gastos.contracts.RecurringInput
import gastos.contracts.RecurringRule
import gastos.model.CalendarDate
import gastos.model.Money
import gastos.model.Month

/** The same form serves everything that has an amount, a category, an account and a date. */
sealed interface FormMode {
    data class NewEntry(val kind: EntryKind = EntryKind.EXPENSE) : FormMode
    data class EditEntry(val entry: Entry) : FormMode
    data class ConfirmPending(val pending: PendingEntry, val month: Month) : FormMode
    data object NewRule : FormMode
    data class EditRule(val rule: RecurringRule) : FormMode
}

/** What the form starts with. The names keep archived accounts and categories visible. */
private class Initial(val input: EntryInput, val accountName: String, val categoryName: String)

private fun FormMode.initial(): Initial? = when (this) {
    is FormMode.NewEntry, FormMode.NewRule -> null
    is FormMode.EditEntry -> Initial(entry.toInput(), entry.accountName, entry.categoryName)
    is FormMode.ConfirmPending -> Initial(pending.entry, pending.accountName, pending.categoryName)
    is FormMode.EditRule -> Initial(rule.entry, rule.accountName, rule.categoryName)
}

/** The first choice of the form. A transfer has a form of its own. */
enum class EntryType(val label: String) {
    EXPENSE("Gasto"),
    INCOME("Receita"),
    TRANSFER("Transferência"),
}

private enum class Repeat(val label: String, val months: Int) {
    NEVER("Não repete", 0),
    MONTHLY("Todo mês", 1),
    YEARLY("Todo ano", 12),
}

fun intervalLabel(months: Int) = when (months) {
    1 -> "Todo mês"
    12 -> "Todo ano"
    else -> "A cada $months meses"
}

@Composable
fun EntryForm(
    api: Api,
    platform: Platform,
    spaceName: String,
    spaceId: String,
    options: LedgerOptions,
    mode: FormMode,
    onDone: () -> Unit,
    /** Leaves the form after an action that can be undone. */
    onUndoable: (message: String, undo: suspend () -> Unit) -> Unit,
    onTransfer: () -> Unit,
    onSessionEnded: () -> Unit,
) {
    val initial = remember { mode.initial() }
    val isRule = mode is FormMode.NewRule || mode is FormMode.EditRule
    // Kept across retries, so sending again after a lost connection does not create anything twice.
    val newEntryId = remember { newId() }
    val newRuleId = remember { newId() }

    var kind by remember { mutableStateOf(initial?.input?.kind ?: (mode as? FormMode.NewEntry)?.kind ?: EntryKind.EXPENSE) }
    var amount by remember {
        mutableStateOf(initial?.let { Money(it.input.amountCents).format().removePrefix("R$ ") }.orEmpty())
    }
    var description by remember { mutableStateOf(initial?.input?.description.orEmpty()) }
    var date by remember {
        mutableStateOf((initial?.let { CalendarDate.parse(it.input.date) } ?: platform.today()).format())
    }
    var categoryId by remember { mutableStateOf(initial?.input?.categoryId) }
    var accountId by remember { mutableStateOf(initial?.input?.accountId ?: options.accounts.firstOrNull()?.id) }
    var repeat by remember {
        mutableStateOf(
            when {
                mode is FormMode.EditRule && mode.rule.intervalMonths == 12 -> Repeat.YEARLY
                isRule -> Repeat.MONTHLY
                else -> Repeat.NEVER
            },
        )
    }
    val runner = rememberActionRunner(onSessionEnded)

    val accounts = options.accounts.withItem(initial?.let { Account(it.input.accountId, it.accountName) }) { it.id }
    val categories = options.categories
        .withItem(initial?.let { Category(it.input.categoryId, it.input.kind, it.categoryName) }) { it.id }
        .filter { it.kind == kind }

    suspend fun send(input: EntryInput, month: Month) = when (mode) {
        is FormMode.NewEntry -> if (repeat == Repeat.NEVER) {
            api.saveEntry(spaceId, newEntryId, input)
        } else {
            api.saveRecurring(spaceId, newRuleId, RecurringInput(input, repeat.months))
            api.confirmRecurring(spaceId, newRuleId, month, ConfirmInput(newEntryId, input))
        }
        is FormMode.EditEntry -> api.saveEntry(spaceId, mode.entry.id, input)
        is FormMode.ConfirmPending ->
            api.confirmRecurring(spaceId, mode.pending.ruleId, mode.month, ConfirmInput(newEntryId, input))
        FormMode.NewRule -> api.saveRecurring(spaceId, newRuleId, RecurringInput(input, repeat.months))
        is FormMode.EditRule -> api.saveRecurring(spaceId, mode.rule.id, RecurringInput(input, repeat.months))
    }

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
                send(EntryInput(kind, money.cents, description, day.iso, account, category), day.month)
                onDone()
            }
        }
    }

    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Title(
            when (mode) {
                is FormMode.NewEntry -> "Novo lançamento"
                is FormMode.EditEntry -> "Editar lançamento"
                is FormMode.ConfirmPending -> "Confirmar lançamento"
                FormMode.NewRule -> "Nova recorrência"
                is FormMode.EditRule -> "Editar recorrência"
            },
        )
        TextButton(onClick = onDone) { Text("Cancelar") }
    }
    Text("Espaço: $spaceName", color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (mode is FormMode.ConfirmPending) Text("Ajuste o que mudou neste mês. A recorrência continua como está.")
    if (mode is FormMode.EditRule) Text("A mudança vale para o que ainda não foi confirmado.")

    // The kind of a pending entry comes from its rule.
    if (mode !is FormMode.ConfirmPending) {
        val types = if (mode is FormMode.NewEntry) EntryType.entries else EntryType.entries - EntryType.TRANSFER
        Choices(types, if (kind == EntryKind.EXPENSE) EntryType.EXPENSE else EntryType.INCOME, { it.label }) {
            val chosen = when (it) {
                EntryType.EXPENSE -> EntryKind.EXPENSE
                EntryType.INCOME -> EntryKind.INCOME
                EntryType.TRANSFER -> null
            }
            if (chosen == null) onTransfer()
            if (chosen != null && chosen != kind) {
                categoryId = null
                kind = chosen
            }
        }
    }
    Field(if (isRule) "Valor previsto em reais" else "Valor em reais", amount, keyboard = KeyboardType.Decimal) { amount = it }
    Text("Categoria", style = MaterialTheme.typography.titleSmall)
    Choices(categories, categories.find { it.id == categoryId }, { it.name }) { categoryId = it.id }
    Field("Descrição (opcional)", description, onSubmit = save) { description = it.take(120) }
    Field(if (isRule) "Primeiro vencimento" else "Data", date, onSubmit = save) { date = it }
    if (!isRule) {
        RecentDays(platform.today(), date) { date = it }
    }
    if (isRule || mode is FormMode.NewEntry) {
        Text("Repetição", style = MaterialTheme.typography.titleSmall)
        Choices(if (isRule) Repeat.entries - Repeat.NEVER else Repeat.entries, repeat, { it.label }) { repeat = it }
    }
    Text("Conta", style = MaterialTheme.typography.titleSmall)
    Choices(accounts, accounts.find { it.id == accountId }, { it.name }) { accountId = it.id }

    SubmitButton(if (mode is FormMode.ConfirmPending) "Confirmar" else "Salvar", runner, onClick = save)

    when (mode) {
        is FormMode.EditEntry -> SecondaryAction("Apagar lançamento", runner) {
            api.deleteEntry(spaceId, mode.entry.id)
            onUndoable("Lançamento apagado") { api.saveEntry(spaceId, mode.entry.id, mode.entry.toInput()) }
        }
        is FormMode.ConfirmPending -> SecondaryAction("Pular este mês", runner) {
            api.skipRecurring(spaceId, mode.pending.ruleId, mode.month)
            onUndoable("Mês pulado") { api.unskipRecurring(spaceId, mode.pending.ruleId, mode.month) }
        }
        is FormMode.EditRule -> {
            val from = platform.today().month
            Text(
                "Encerrar tira da lista a partir de ${from.label}. O que já foi confirmado continua.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SecondaryAction("Encerrar recorrência", runner) {
                api.endRecurring(spaceId, mode.rule.id, from)
                onUndoable("Recorrência encerrada") {
                    api.saveRecurring(spaceId, mode.rule.id, RecurringInput(mode.rule.entry, mode.rule.intervalMonths))
                }
            }
        }
        is FormMode.NewEntry, FormMode.NewRule -> {}
    }
}

@Composable
fun RecentDays(today: CalendarDate, typed: String, onSelect: (String) -> Unit) {
    Choices(listOf(today, today.previousDay()), CalendarDate.parseTyped(typed), { if (it == today) "Hoje" else "Ontem" }) {
        onSelect(it.format())
    }
}

@Composable
fun SecondaryAction(text: String, runner: ActionRunner, action: suspend () -> Unit) {
    TextButton(enabled = !runner.running, onClick = { runner.run(action) }) {
        Text(text, color = MaterialTheme.colorScheme.error)
    }
}

/** Keeps an archived account or category visible while editing something that uses it. */
fun <T> List<T>.withItem(item: T?, id: (T) -> String): List<T> =
    if (item == null || any { id(it) == id(item) }) this else this + item
