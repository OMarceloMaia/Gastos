package gastos.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import gastos.contracts.Account
import gastos.contracts.AccountBalance
import gastos.contracts.Category
import gastos.contracts.ConfirmInput
import gastos.contracts.Entry
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.LedgerOptions
import gastos.contracts.MonthBillInput
import gastos.contracts.PendingEntry
import gastos.contracts.RecurrenceAfterDelete
import gastos.contracts.RecurringInput
import gastos.contracts.RecurringRule
import gastos.contracts.Space
import gastos.model.CalendarDate
import gastos.model.CardCycle
import gastos.model.Money
import gastos.model.Month

/** The same form serves everything that has an amount, a category, an account and a date. */
sealed interface FormMode {
    /** It may start with what was already typed in the quick entry. */
    data class NewEntry(
        val kind: EntryKind = EntryKind.EXPENSE,
        val amount: String = "",
        val description: String = "",
        val categoryId: String? = null,
        val accountId: String? = null,
        val isShared: Boolean = false,
    ) : FormMode
    data class EditEntry(val entry: Entry) : FormMode
    data class ConfirmPending(val pending: PendingEntry, val month: Month) : FormMode
    data object NewRule : FormMode
    data class EditRule(val rule: RecurringRule) : FormMode
}

/** What the form starts with. The names keep archived accounts and categories visible. */
private class Initial(val input: EntryInput, val accountName: String, val categoryName: String, val onCard: Boolean)

private fun FormMode.initial(): Initial? = when (this) {
    is FormMode.NewEntry, FormMode.NewRule -> null
    is FormMode.EditEntry -> Initial(entry.toInput(), entry.accountName, entry.categoryName, entry.onCard)
    is FormMode.ConfirmPending -> Initial(pending.entry, pending.accountName, pending.categoryName, pending.onCard)
    is FormMode.EditRule -> Initial(rule.entry, rule.accountName, rule.categoryName, rule.onCard)
}

/** The first choice of the form. A transfer has a form of its own. */
enum class EntryType(val label: String) {
    EXPENSE("Gasto"),
    INCOME("Receita"),
    TRANSFER("Transferência"),
}

/** A purchase in installments never repeats, so it is a single choice. */
private enum class Frequency(val label: String, val months: Int) {
    ONCE("Uma vez", 0),
    INSTALLMENTS("Parcelado", 0),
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
    balances: List<AccountBalance>,
    /** The shared space in which an expense can also show up. Null when this is that space. */
    home: Space?,
    mode: FormMode,
    onDone: () -> Unit,
    /** Leaves the form after an action that can be undone. */
    onUndoable: (message: String, undo: suspend () -> Unit) -> Unit,
    onTransfer: () -> Unit,
    onSessionEnded: () -> Unit,
) {
    val initial = remember { mode.initial() }
    val started = mode as? FormMode.NewEntry
    val isRule = mode is FormMode.NewRule || mode is FormMode.EditRule
    // Kept across retries, so sending again after a lost connection does not create anything twice.
    val newEntryId = remember { newId() }
    val newRuleId = remember { newId() }

    var kind by remember { mutableStateOf(initial?.input?.kind ?: started?.kind ?: EntryKind.EXPENSE) }
    var amount by remember {
        mutableStateOf(initial?.let { Money(it.input.amountCents).formatPlain() } ?: started?.amount.orEmpty())
    }
    var description by remember { mutableStateOf(initial?.input?.description ?: started?.description.orEmpty()) }
    var date by remember {
        mutableStateOf((initial?.let { CalendarDate.parse(it.input.date) } ?: platform.today()).format())
    }
    var paidOn by remember {
        val paid = if (mode is FormMode.ConfirmPending) platform.today().iso else initial?.input?.let { it.paidOn ?: it.date }
        mutableStateOf(paid?.let(CalendarDate::parse)?.format().orEmpty())
    }
    var categoryId by remember { mutableStateOf(initial?.input?.categoryId ?: started?.categoryId) }
    var accountId by remember { mutableStateOf(initial?.input?.accountId ?: started?.accountId ?: options.accounts.firstOrNull()?.id) }
    var isShared by remember { mutableStateOf(if (initial != null) initial.input.sharedWith != null else started?.isShared == true) }
    var installments by remember { mutableStateOf(initial?.input?.installments?.takeIf { it > 1 }?.toString().orEmpty()) }
    var paidInstallments by remember { mutableStateOf((initial?.input?.paidInstallments ?: 0).toString()) }
    // Null follows the card days. Banks sometimes put a purchase on another statement, so it can be changed.
    var chosenStatement by remember { mutableStateOf(initial?.input?.statementMonth?.let(Month::parse)) }
    var chosenFrequency by remember {
        mutableStateOf(
            when {
                mode is FormMode.EditRule && mode.rule.intervalMonths == 12 -> Frequency.YEARLY
                isRule -> Frequency.MONTHLY
                (initial?.input?.installments ?: 1) > 1 -> Frequency.INSTALLMENTS
                else -> Frequency.ONCE
            },
        )
    }
    // Whether the amount of a bill that repeats is only a plan.
    var varies by remember { mutableStateOf((mode as? FormMode.EditRule)?.rule?.varies == true) }
    val runner = rememberActionRunner(onSessionEnded)

    val accounts = options.accounts.withItem(initial?.let { Account(it.input.accountId, it.accountName) }) { it.id }
    val categories = options.categories
        .withItem(initial?.let { Category(it.input.categoryId, it.input.kind, it.categoryName) }) { it.id }
        .filter { it.kind == kind }

    val cycle = accounts.find { it.id == accountId }?.card?.let { CardCycle(it.closingDay, it.dueDay) }
    // The days of an archived card are unknown here, but its purchases can still be edited.
    val onCard = cycle != null || (initial?.onCard == true && accountId == initial.input.accountId)
    val frequencies = when {
        isRule -> listOf(Frequency.MONTHLY, Frequency.YEARLY)
        mode is FormMode.NewEntry -> if (onCard) Frequency.entries else Frequency.entries - Frequency.INSTALLMENTS
        mode is FormMode.EditEntry && onCard && !mode.entry.isRecurring -> listOf(Frequency.ONCE, Frequency.INSTALLMENTS)
        else -> emptyList()
    }
    // The account may have changed after the choice.
    val frequency = chosenFrequency.takeIf { it in frequencies } ?: frequencies.firstOrNull() ?: Frequency.ONCE
    val isSplit = frequency == Frequency.INSTALLMENTS
    val count = if (isSplit) installments.toIntOrNull() ?: 0 else 1

    // A bill has the day it is due and the day it was paid. Anything else happens on a single day.
    val isBill = !onCard && when (mode) {
        is FormMode.ConfirmPending -> true
        is FormMode.EditEntry -> with(mode.entry) { this.paidOn != null || isRecurring || this.date > platform.today().iso }
        else -> false
    }

    // What has a future date waits for the confirmation. A card charges alone, so nothing waits there.
    fun waits(day: CalendarDate) = !onCard && day > platform.today()

    suspend fun send(input: EntryInput, day: CalendarDate) = when (mode) {
        is FormMode.NewEntry -> if (frequency.months == 0) {
            if (waits(day)) api.saveBill(spaceId, newEntryId, input) else api.saveEntry(spaceId, newEntryId, input)
        } else {
            api.saveRecurring(spaceId, newRuleId, RecurringInput(input.copy(statementMonth = null), frequency.months, varies && !onCard))
            if (waits(day)) Unit else api.confirmRecurring(spaceId, newRuleId, day.month, ConfirmInput(newEntryId, input))
        }
        is FormMode.EditEntry -> api.saveEntry(spaceId, mode.entry.id, input)
        is FormMode.ConfirmPending -> if (mode.pending.repeats) {
            api.confirmRecurring(spaceId, mode.pending.id, mode.month, ConfirmInput(newEntryId, input))
        } else {
            api.confirmBill(spaceId, mode.pending.id, input)
        }
        FormMode.NewRule -> api.saveRecurring(spaceId, newRuleId, RecurringInput(input, frequency.months, varies && !onCard))
        is FormMode.EditRule -> api.saveRecurring(spaceId, mode.rule.id, RecurringInput(input, frequency.months, varies && !onCard))
    }

    /** Checks what was typed before sending it. */
    fun submit(send: suspend (EntryInput, CalendarDate) -> Unit) {
        val money = Money.parse(amount)
        val day = CalendarDate.parseTyped(date)
        val paid = if (isBill) CalendarDate.parseTyped(paidOn) else day
        val account = accountId
        val category = categoryId
        when {
            money == null || money <= Money.ZERO -> runner.error = "Informe um valor, como 25,90"
            day == null || paid == null -> runner.error = "Informe a data no formato dia/mês/ano"
            isBill && paid > platform.today() && paid != day -> {
                runner.error = "O dia em que você ${if (kind == EntryKind.EXPENSE) "pagou" else "recebeu"} não pode ser no futuro"
            }
            category == null -> runner.error = "Escolha uma categoria"
            account == null -> runner.error = "Escolha uma conta"
            isSplit && count !in 2..48 -> runner.error = "Informe em quantas parcelas foi a compra, de 2 a 48"
            else -> runner.run {
                val input = EntryInput(
                    kind, money.cents, description, day.iso, account, category,
                    installments = count,
                    paidInstallments = if (isSplit) paidInstallments.toIntOrNull() ?: 0 else 0,
                    statementMonth = chosenStatement?.iso.takeIf { onCard && !isRule },
                    sharedWith = home?.id.takeIf { isShared && kind == EntryKind.EXPENSE },
                    paidOn = paid.iso.takeIf { isBill },
                )
                send(input, day)
                onDone()
            }
        }
    }

    val save = { submit(::send) }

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
    if (mode is FormMode.ConfirmPending) {
        Text(
            when {
                mode.pending.isEstimate -> "O valor é uma previsão. Informe o da conta que chegou. Os outros meses não mudam."
                mode.pending.repeats -> "Ajuste o que mudou neste mês. A recorrência continua como está."
                kind == EntryKind.EXPENSE -> "Confirme quando pagar. Até lá, não conta como gasto."
                else -> "Confirme quando receber. Até lá, não conta como receita."
            },
        )
    }
    if (mode is FormMode.EditRule) Text("A mudança vale para o que ainda não foi confirmado.")

    // The kind of a pending entry was already chosen.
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
    if (mode is FormMode.EditRule && varies && !onCard) RecentAverage(mode.rule, amount) { amount = it }
    Text("Categoria", style = MaterialTheme.typography.titleSmall)
    Choices(categories, categories.find { it.id == categoryId }, { it.name }) { categoryId = it.id }
    Field("Descrição (opcional)", description, onSubmit = save) { description = it.take(120) }
    Field(
        when {
            isRule -> "Primeiro vencimento"
            isBill -> if (kind == EntryKind.EXPENSE) "Vencimento" else "Data prevista"
            else -> "Data"
        },
        date, onSubmit = save,
    ) { date = it }
    if (isBill) {
        Field(if (kind == EntryKind.EXPENSE) "Pago em" else "Recebido em", paidOn, onSubmit = save) { paidOn = it }
        RecentDays(platform.today(), paidOn) { paidOn = it }
        PaidApart(CalendarDate.parseTyped(date), CalendarDate.parseTyped(paidOn), kind)
    } else if (!isRule) {
        RecentDays(platform.today(), date) { date = it }
    }
    Text("Conta ou cartão", style = MaterialTheme.typography.titleSmall)
    AccountChoices(accounts, accountId, balances) {
        if (it.id != accountId) chosenStatement = null
        accountId = it.id
    }
    if (home != null && kind == EntryKind.EXPENSE) TagChoice(home, isShared) { isShared = it }
    if (frequencies.isNotEmpty()) {
        Text(if (onCard && !isRule) "Como foi a compra" else "Repetição", style = MaterialTheme.typography.titleSmall)
        Choices(frequencies, frequency, { it.label }) { chosenFrequency = it }
    }
    if (frequency.months > 0 && !onCard) VariesChoice(varies, isYearly = frequency == Frequency.YEARLY) { varies = it }
    if (isSplit) {
        Field("Número de parcelas", installments, keyboard = KeyboardType.Number) { installments = it.filter(Char::isDigit).take(2) }
        val money = Money.parse(amount)
        if (money != null && count in 2..48 && money.cents >= count) {
            Text("${count}x de ${money.split(count).first().format()}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Field("Parcelas pagas antes de usar este app", paidInstallments, keyboard = KeyboardType.Number) {
            paidInstallments = it.filter(Char::isDigit).take(2)
        }
    }
    if (onCard && frequency.months > 0) {
        Text(
            "Entra sozinho na fatura ${if (frequency == Frequency.MONTHLY) "de cada mês" else "uma vez por ano"}, sem precisar confirmar.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    val purchaseDate = CalendarDate.parseTyped(date)
    if (mode is FormMode.NewEntry && purchaseDate != null && (waits(purchaseDate) || (!onCard && frequency.months > 0))) {
        val isExpense = kind == EntryKind.EXPENSE
        Text(
            when {
                !waits(purchaseDate) -> "Este já conta como ${if (isExpense) "pago" else "recebido"}. Os próximos ficam em Previstos até você confirmar."
                isExpense -> "Fica em Contas a pagar e em Previstos até você confirmar que pagou."
                else -> "Fica em Previstos até você confirmar que recebeu."
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (cycle != null && !isRule && purchaseDate != null) {
        val expected = cycle.statementFor(purchaseDate)
        val selected = chosenStatement ?: expected
        Text(
            if (isSplit) "Primeira parcela na fatura de" else "Entra na fatura de",
            style = MaterialTheme.typography.titleSmall,
        )
        Choices(listOf(expected.previous(), expected, expected.next()).withItem(selected) { it.iso }, selected, { it.label }) {
            chosenStatement = it.takeIf { month -> month != expected }
        }
    }
    val submitText = when {
        mode !is FormMode.ConfirmPending -> "Salvar"
        mode.pending.onCard -> "Confirmar"
        kind == EntryKind.EXPENSE -> "Paguei"
        else -> "Recebi"
    }
    SubmitButton(submitText, runner, onClick = save)

    when (mode) {
        is FormMode.EditEntry -> DeleteActions(api, spaceId, mode.entry, platform.today(), runner, onUndoable)
        is FormMode.ConfirmPending -> if (!mode.pending.repeats) Column {
            TextButton(enabled = !runner.running, onClick = { submit { input, _ -> api.saveBill(spaceId, mode.pending.id, input) } }) {
                Text("Salvar sem confirmar")
            }
            SecondaryAction("Apagar", runner) {
                api.deleteBill(spaceId, mode.pending.id)
                onUndoable("Conta apagada") { api.saveBill(spaceId, mode.pending.id, mode.pending.entry) }
            }
        } else Column {
            if (!mode.pending.onCard) MonthBillActions(api, spaceId, mode, amount, date, runner, onUndoable)
            SecondaryAction("Pular este mês", runner) {
                api.skipRecurring(spaceId, mode.pending.id, mode.month)
                onUndoable("Mês pulado") { api.unskipRecurring(spaceId, mode.pending.id, mode.month) }
            }
            SecondaryAction("Parar de repetir", runner) {
                val rule = api.recurringRules(spaceId).find { it.id == mode.pending.id }
                api.endRecurring(spaceId, mode.pending.id, mode.month)
                onUndoable("Recorrência encerrada") { rule?.let { api.restoreRecurring(spaceId, it) } }
            }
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
                    api.restoreRecurring(spaceId, mode.rule)
                }
            }
        }
        is FormMode.NewEntry, FormMode.NewRule -> {}
    }
}

/** A rent is always the same, and a power bill is not. */
@Composable
private fun VariesChoice(varies: Boolean, isYearly: Boolean, onChange: (Boolean) -> Unit) {
    Text(if (isYearly) "Valor de cada ano" else "Valor de cada mês", style = MaterialTheme.typography.titleSmall)
    Choices(listOf(false, true), varies, { if (it) "Pode mudar" else "Sempre igual" }) { onChange(it) }
    if (varies) Text(
        "O valor informado é só a previsão. Quando a conta chegar, abra ela em Previstos e informe o valor certo.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Helps to choose the plan. It is a suggestion, so one unusual month never changes the plan by itself. */
@Composable
private fun RecentAverage(rule: RecurringRule, typed: String, onUse: (String) -> Unit) {
    val recent = rule.recentCents
    if (recent.isEmpty()) return
    // Nobody plans in cents.
    val average = Money((recent.sum() / recent.size).let { if (it < 100) it else (it + 50) / 100 * 100 })
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(
            when {
                recent.size == 1 -> "Último valor: ${average.format()}"
                rule.intervalMonths == 1 -> "Média dos últimos ${recent.size} meses: ${average.format()}"
                else -> "Média das últimas ${recent.size} vezes: ${average.format()}"
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        LinkText("Usar", { onUse(average.formatPlain()) }, Money.parse(typed) != average)
    }
}

/** The bill arrived, but it will only be paid later. */
@Composable
private fun MonthBillActions(
    api: Api,
    spaceId: String,
    mode: FormMode.ConfirmPending,
    amount: String,
    date: String,
    runner: ActionRunner,
    onUndoable: (message: String, undo: suspend () -> Unit) -> Unit,
) {
    val pending = mode.pending
    val planned = pending.plannedCents

    /** Back to how it was when the form opened. */
    suspend fun restore() = if (planned == null) {
        api.deleteMonthBill(spaceId, pending.id, mode.month)
    } else {
        api.saveMonthBill(spaceId, pending.id, mode.month, MonthBillInput(pending.entry.amountCents, pending.entry.date))
    }
    OutlinedButton(enabled = !runner.running, onClick = {
        val money = Money.parse(amount)
        val day = CalendarDate.parseTyped(date)
        when {
            money == null || money <= Money.ZERO -> runner.error = "Informe um valor, como 25,90"
            day == null -> runner.error = "Informe a data no formato dia/mês/ano"
            else -> runner.run {
                api.saveMonthBill(spaceId, pending.id, mode.month, MonthBillInput(money.cents, day.iso))
                onUndoable("Valor de ${mode.month.name}: ${money.format()}") { restore() }
            }
        }
    }) { Text("Salvar valor deste mês") }
    Text(
        "Guarda só o valor e a data de ${mode.month.name}, e continua ${if (pending.entry.kind == EntryKind.EXPENSE) "a pagar" else "a receber"}.",
        Modifier.padding(bottom = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
    if (planned != null) SecondaryAction("Voltar para o previsto, ${Money(planned).format()}", runner) {
        api.deleteMonthBill(spaceId, pending.id, mode.month)
        onUndoable("Voltou para o valor previsto") { restore() }
    }
}

/** An entry that came from a recurring rule needs to say what happens to the rule. */
@Composable
private fun DeleteActions(
    api: Api,
    spaceId: String,
    entry: Entry,
    today: CalendarDate,
    runner: ActionRunner,
    onUndoable: (message: String, undo: suspend () -> Unit) -> Unit,
) {
    val recurrence = entry.recurrence
    val month = recurrence?.let { Month.parse(it.month) }
    if (recurrence == null || month == null) {
        SecondaryAction("Apagar lançamento", runner) {
            api.deleteEntry(spaceId, entry.id)
            onUndoable("Lançamento apagado") { api.saveEntry(spaceId, entry.id, entry.toInput()) }
        }
        // Only what is ahead can still be unpaid. The rest was really spent.
        val isAhead = CalendarDate.parse(entry.date)?.let { it > today } == true
        if (isAhead && !entry.onCard) SecondaryAction(entry.notYetText, runner) {
            api.saveBill(spaceId, entry.id, entry.toInput())
            onUndoable("Voltou para Previstos") { api.confirmBill(spaceId, entry.id, entry.toInput()) }
        }
        return
    }

    // Confirming again is what links the entry back to its month.
    suspend fun restore() = api.confirmRecurring(spaceId, recurrence.ruleId, month, ConfirmInput(entry.id, entry.toInput()))
    Text(
        "Este lançamento se repete. Escolha o que fazer ao apagar.",
        Modifier.padding(top = 8.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Column {
        SecondaryAction("Apagar só o de ${month.name}", runner) {
            api.deleteEntry(spaceId, entry.id, RecurrenceAfterDelete.SKIP)
            onUndoable("Lançamento apagado") { restore() }
        }
        SecondaryAction("Apagar e parar de repetir", runner) {
            val rule = api.recurringRules(spaceId).find { it.id == recurrence.ruleId }
            api.deleteEntry(spaceId, entry.id, RecurrenceAfterDelete.END)
            onUndoable("Lançamento apagado e recorrência encerrada") {
                rule?.let { api.restoreRecurring(spaceId, it) }
                restore()
            }
        }
        // On a card there is nothing to confirm, so it would not have where to go back to.
        if (!entry.onCard) SecondaryAction(entry.notYetText, runner) {
            api.deleteEntry(spaceId, entry.id)
            onUndoable("Voltou para Previstos") { restore() }
        }
    }
}

private val Entry.notYetText: String
    get() = if (kind == EntryKind.EXPENSE) "Ainda não paguei, voltar para Previstos" else "Ainda não recebi, voltar para Previstos"

private suspend fun Api.restoreRecurring(spaceId: String, rule: RecurringRule) =
    saveRecurring(spaceId, rule.id, RecurringInput(rule.entry, rule.intervalMonths, rule.varies))

/** Explains which month gets the entry when the money moves in another one. */
@Composable
private fun PaidApart(due: CalendarDate?, paid: CalendarDate?, kind: EntryKind) {
    if (due == null || paid == null || due.month == paid.month) return
    val isExpense = kind == EntryKind.EXPENSE
    Text(
        "Conta ${if (isExpense) "nos gastos" else "nas receitas"} de ${due.month.name}. " +
            "O dinheiro ${if (isExpense) "sai da" else "entra na"} conta em ${paid.dayAndMonth}.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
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
