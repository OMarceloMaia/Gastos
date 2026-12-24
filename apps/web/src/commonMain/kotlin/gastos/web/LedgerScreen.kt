package gastos.web

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gastos.contracts.AccountBalance
import gastos.contracts.CardView
import gastos.contracts.ConfirmInput
import gastos.contracts.Entry
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.HouseholdUser
import gastos.contracts.LedgerOptions
import gastos.contracts.MonthView
import gastos.contracts.PendingEntry
import gastos.contracts.Space
import gastos.contracts.SpaceKind
import gastos.contracts.StatementSummary
import gastos.contracts.Transfer
import gastos.contracts.User
import gastos.model.CalendarDate
import gastos.model.Money
import gastos.model.Month
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface Page {
    data object MonthPage : Page
    data class FormPage(val mode: FormMode, val back: Page = MonthPage) : Page
    data class TransferPage(val transfer: Transfer?, val back: Page = MonthPage) : Page
    data object AccountsPage : Page
    data object RecurringPage : Page
    data object CardsPage : Page
    data class StatementPage(val cardId: String, val month: Month, val back: Page) : Page
    data class PaymentPage(val payment: StatementPayment, val back: Page) : Page
    data object SettingsPage : Page
}

/** Everything the screen shows for one space and month. Loaded together, so it never mixes spaces. */
private class Loaded(
    val spaceId: String,
    val month: Month,
    val options: LedgerOptions,
    val view: MonthView,
    val balances: List<AccountBalance>,
    val cardView: CardView,
)

@Composable
fun LedgerScreen(api: Api, platform: Platform, user: User, onLoggedOut: () -> Unit) {
    var spaces by remember { mutableStateOf<List<Space>>(emptyList()) }
    var users by remember { mutableStateOf<List<HouseholdUser>>(emptyList()) }
    var spaceId by remember { mutableStateOf<String?>(null) }
    var month by remember { mutableStateOf(platform.today().month) }
    var loaded by remember { mutableStateOf<Loaded?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    var cardView by remember { mutableStateOf(CardView.STATEMENT) }
    var page by remember { mutableStateOf<Page>(Page.MonthPage) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(spaceId, month, refresh) {
        try {
            loadError = null
            if (spaces.isEmpty()) {
                users = api.users()
                spaces = api.spaces()
            }
            val space = spaceId ?: spaces.first().id
            val chosenView = cardView
            loaded = Loaded(
                space, month, api.options(space), api.month(space, month, chosenView),
                api.balances(space, platform.today()), chosenView,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is ApiException && e.sessionEnded) onLoggedOut() else loadError = e.message ?: "Sem resposta"
        }
    }

    val space = spaces.find { it.id == (spaceId ?: spaces.firstOrNull()?.id) }
    val current = loaded?.takeIf { it.spaceId == space?.id && it.month == month }
    val goTo: (Page) -> Unit = { target ->
        page = target
        refresh++
    }
    val runner = rememberActionRunner(onLoggedOut)
    // One entry id per rule and month, so a double click confirms only once.
    val confirmationIds = remember { mutableMapOf<String, String>() }

    fun offerUndo(message: String, undo: suspend () -> Unit) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            val result = snackbar.showSnackbar(message, "Desfazer", duration = SnackbarDuration.Long)
            if (result != SnackbarResult.ActionPerformed) return@launch
            try {
                undo()
                refresh++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                snackbar.showSnackbar("Não consegui desfazer: ${e.message}")
            }
        }
    }

    fun confirmAsPlanned(pending: PendingEntry, shown: Loaded) {
        val id = confirmationIds.getOrPut("${pending.ruleId}/${shown.month.iso}") { newId() }
        runner.run {
            try {
                api.confirmRecurring(shown.spaceId, pending.ruleId, shown.month, ConfirmInput(id, pending.entry))
                offerUndo("Lançamento confirmado") { api.deleteEntry(shown.spaceId, id) }
            } finally {
                // Also after an error, because someone else may have confirmed it first.
                refresh++
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            if (page == Page.MonthPage && current != null) {
                ExtendedFloatingActionButton(
                    onClick = { page = Page.FormPage(FormMode.NewEntry()) },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ) { Text("Novo lançamento") }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), Alignment.TopCenter) {
            when (val shown = page) {
                Page.MonthPage -> PageColumn {
                    Header(spaces, space, onSelect = { spaceId = it.id }, onSettings = { page = Page.SettingsPage })
                    MonthPicker(month) { month = it }
                    if (loadError != null) {
                        ErrorText(loadError)
                        TextButton(onClick = { refresh++ }) { Text("Tentar de novo") }
                    }
                    if (current != null) {
                        ErrorText(runner.error)
                        MonthContent(
                            view = current.view,
                            balances = current.balances,
                            hasCards = current.options.accounts.any { it.card != null } || current.view.statements.isNotEmpty(),
                            cardView = current.cardView,
                            onCardView = {
                                cardView = it
                                refresh++
                            },
                            users = if (space?.kind == SpaceKind.SHARED) users else emptyList(),
                            today = platform.today(),
                            canConfirm = !runner.running,
                            onOpen = { page = Page.FormPage(FormMode.EditEntry(it)) },
                            onOpenPending = { page = Page.FormPage(FormMode.ConfirmPending(it, month)) },
                            onConfirm = { confirmAsPlanned(it, current) },
                            onRecurring = { page = Page.RecurringPage },
                            onOpenTransfer = {
                                val payment = StatementPayment.of(it)
                                page = if (payment != null) Page.PaymentPage(payment, Page.MonthPage) else Page.TransferPage(it)
                            },
                            onCards = { page = Page.CardsPage },
                            onOpenStatement = { page = Page.StatementPage(it.cardId, month, Page.MonthPage) },
                            onPayStatement = { page = Page.PaymentPage(StatementPayment.of(it), Page.MonthPage) },
                            onAccounts = { page = Page.AccountsPage },
                        )
                    } else if (loadError == null) {
                        CircularProgressIndicator()
                    }
                }
                is Page.FormPage -> if (current != null) {
                    PageColumn {
                        EntryForm(
                            api, platform, space?.name.orEmpty(), current.spaceId, current.options, shown.mode,
                            onDone = { goTo(shown.back) },
                            onUndoable = { message, undo ->
                                goTo(shown.back)
                                offerUndo(message, undo)
                            },
                            onTransfer = { page = Page.TransferPage(null) },
                            onSessionEnded = onLoggedOut,
                        )
                    }
                }
                is Page.TransferPage -> if (current != null) {
                    PageColumn {
                        TransferForm(
                            api, platform, space?.name.orEmpty(), current.spaceId, current.options, shown.transfer,
                            onDone = { goTo(shown.back) },
                            onUndoable = { message, undo ->
                                goTo(shown.back)
                                offerUndo(message, undo)
                            },
                            onEntry = { page = Page.FormPage(FormMode.NewEntry(it)) },
                            onSessionEnded = onLoggedOut,
                        )
                    }
                }
                Page.AccountsPage -> if (current != null) {
                    PageColumn {
                        AccountsPage(
                            api, platform, space?.name.orEmpty(), current.spaceId, current.balances,
                            onChanged = { refresh++ },
                            onTransfer = { page = Page.TransferPage(null, back = Page.AccountsPage) },
                            onBack = { goTo(Page.MonthPage) },
                            onSessionEnded = onLoggedOut,
                        )
                    }
                }
                Page.CardsPage -> if (current != null) {
                    PageColumn {
                        CardsPage(
                            api, platform, space?.name.orEmpty(), current.spaceId, refresh,
                            onChanged = { refresh++ },
                            onOpen = { cardId, statement -> page = Page.StatementPage(cardId, statement, Page.CardsPage) },
                            onBack = { goTo(Page.MonthPage) },
                            onSessionEnded = onLoggedOut,
                        )
                    }
                }
                is Page.StatementPage -> if (current != null) {
                    PageColumn {
                        StatementPage(
                            api, platform.today(), current.spaceId, shown.cardId, shown.month, refresh,
                            onMonth = { page = shown.copy(month = it) },
                            onOpenEntry = { page = Page.FormPage(FormMode.EditEntry(it), back = shown) },
                            onPayment = { page = Page.PaymentPage(it, back = shown) },
                            onBack = { goTo(shown.back) },
                            onSessionEnded = onLoggedOut,
                        )
                    }
                }
                is Page.PaymentPage -> if (current != null) {
                    PageColumn {
                        PaymentForm(
                            api, platform, current.spaceId, current.options, shown.payment,
                            onDone = { goTo(shown.back) },
                            onUndoable = { message, undo ->
                                goTo(shown.back)
                                offerUndo(message, undo)
                            },
                            onSessionEnded = onLoggedOut,
                        )
                    }
                }
                Page.RecurringPage -> if (current != null) {
                    PageColumn {
                        RecurringPage(
                            api, space?.name.orEmpty(), current.spaceId, refresh,
                            onOpen = { page = Page.FormPage(it, back = Page.RecurringPage) },
                            onBack = { goTo(Page.MonthPage) },
                            onSessionEnded = onLoggedOut,
                        )
                    }
                }
                Page.SettingsPage -> if (current != null) {
                    PageColumn {
                        SettingsPage(
                            api, platform, user, space?.name.orEmpty(), current.spaceId, current.options,
                            onChanged = { refresh++ },
                            onBack = { goTo(Page.MonthPage) },
                            onLoggedOut = onLoggedOut,
                        )
                    }
                }
            }
        }
    }
}

fun Entry.toInput() = EntryInput(
    kind, amountCents, description, date, accountId, categoryId, installments, paidInstallments, statementMonth,
)

@Composable
private fun PageColumn(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), Arrangement.spacedBy(12.dp), content = content)
    }
}

@Composable
private fun Header(spaces: List<Space>, selected: Space?, onSelect: (Space) -> Unit, onSettings: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Choices(spaces, selected, { it.name }, onSelect)
        TextButton(onClick = onSettings) { Text("Ajustes") }
    }
}

@Composable
fun MonthPicker(month: Month, onChange: (Month) -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        TextButton(onClick = { onChange(month.previous()) }) { Text("Anterior") }
        Text(month.label, style = MaterialTheme.typography.titleMedium)
        TextButton(onClick = { onChange(month.next()) }) { Text("Próximo") }
    }
}

@Composable
private fun MonthContent(
    view: MonthView,
    balances: List<AccountBalance>,
    hasCards: Boolean,
    cardView: CardView,
    onCardView: (CardView) -> Unit,
    users: List<HouseholdUser>,
    today: CalendarDate,
    canConfirm: Boolean,
    onOpen: (Entry) -> Unit,
    onOpenPending: (PendingEntry) -> Unit,
    onConfirm: (PendingEntry) -> Unit,
    onRecurring: () -> Unit,
    onOpenTransfer: (Transfer) -> Unit,
    onAccounts: () -> Unit,
    onCards: () -> Unit,
    onOpenStatement: (StatementSummary) -> Unit,
    onPayStatement: (StatementSummary) -> Unit,
) {
    Column {
        Text("Gastos no mês", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(Money(view.expenseCents).format(), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(32.dp)) {
        Total("Receitas", view.incomeCents)
        Total("Saldo do mês", view.incomeCents - view.expenseCents)
    }

    if (hasCards) {
        Choices(CardView.entries, cardView, { if (it == CardView.STATEMENT) "Por fatura" else "Por compra" }, onCardView)
        Text(
            if (cardView == CardView.STATEMENT) {
                "No cartão, conta as parcelas das faturas que vencem neste mês."
            } else {
                "No cartão, conta o valor cheio das compras feitas neste mês."
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
    }

    BalanceLine(balances, onAccounts)
    PendingSection(
        view, cardView, today, canConfirm, onOpenPending, onConfirm, onRecurring, onCards, onOpenStatement, onPayStatement,
    )

    if (view.entries.isEmpty() && view.transfers.isEmpty()) {
        Text("Nenhum lançamento confirmado neste mês.", Modifier.padding(top = 12.dp, bottom = 88.dp))
        return
    }

    if (view.expensesByCategory.isNotEmpty()) {
        Text("Por categoria", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
        view.expensesByCategory.forEach { category ->
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                    Text(category.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Money(category.amountCents).format())
                }
                LinearProgressIndicator(
                    progress = { category.amountCents.toFloat() / view.expenseCents },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    Text("Lançamentos", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
    val names = users.associate { it.id to it.name }
    Column(Modifier.fillMaxWidth().padding(bottom = 88.dp)) {
        val entriesByDate = view.entries.groupBy { it.date }
        val transfersByDate = view.transfers.groupBy { it.date }
        (entriesByDate.keys + transfersByDate.keys).sortedDescending().forEach { date ->
            Text(
                CalendarDate.parse(date)?.format() ?: date,
                Modifier.padding(top = 12.dp, bottom = 4.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            entriesByDate[date].orEmpty().forEach { entry ->
                EntryRow(entry, names[entry.createdBy]) { onOpen(entry) }
                HorizontalDivider()
            }
            transfersByDate[date].orEmpty().forEach { transfer ->
                TransferRow(transfer, names[transfer.createdBy]) { onOpenTransfer(transfer) }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun BalanceLine(balances: List<AccountBalance>, onAccounts: () -> Unit) {
    val known = balances.mapNotNull { it.balanceCents }
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        if (known.isEmpty()) {
            Text("Saldo das contas ainda não informado", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Total("Nas contas hoje", known.sum())
        }
        TextButton(onClick = onAccounts) { Text(if (known.isEmpty()) "Informar" else "Ver contas") }
    }
}

@Composable
private fun PendingSection(
    view: MonthView,
    cardView: CardView,
    today: CalendarDate,
    canConfirm: Boolean,
    onOpen: (PendingEntry) -> Unit,
    onConfirm: (PendingEntry) -> Unit,
    onRecurring: () -> Unit,
    onCards: () -> Unit,
    onOpenStatement: (StatementSummary) -> Unit,
    onPayStatement: (StatementSummary) -> Unit,
) {
    Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text("Previstos", style = MaterialTheme.typography.titleMedium)
        Row {
            TextButton(onClick = onRecurring) { Text("Recorrentes") }
            TextButton(onClick = onCards) { Text("Cartões") }
        }
    }
    val statements = view.statements.filter { it.totalCents != 0L || it.paidCents != 0L }
    if (view.pending.isEmpty() && statements.isEmpty()) {
        Text("Nada pendente neste mês.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }

    // What is still pending on a card is paid through a statement, so it does not leave the bank by itself.
    val (pendingOnCards, pendingOnAccounts) = view.pending.partition { it.onCard }
    fun List<PendingEntry>.total(kind: EntryKind) = filter { it.entry.kind == kind }.sumOf { it.entry.amountCents }
    val toPay = pendingOnAccounts.total(EntryKind.EXPENSE) + statements.sumOf { it.remainingCents.coerceAtLeast(0) }
    val counted = if (cardView == CardView.STATEMENT) pendingOnAccounts else pendingOnAccounts + pendingOnCards
    val expectedBalance =
        view.incomeCents + counted.total(EntryKind.INCOME) - view.expenseCents - counted.total(EntryKind.EXPENSE)
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(32.dp)) {
        Total("Ainda a pagar", toPay)
        Total("Saldo previsto", expectedBalance)
    }
    Column(Modifier.fillMaxWidth()) {
        statements.forEach { statement ->
            StatementRow(
                title = "Fatura ${statement.cardName}",
                statement = statement,
                today = today,
                onOpen = { onOpenStatement(statement) },
                onPay = { onPayStatement(statement) },
            )
            HorizontalDivider()
        }
        view.pending.forEach { pending ->
            PendingRow(pending, today, canConfirm, onOpen = { onOpen(pending) }, onConfirm = { onConfirm(pending) })
            HorizontalDivider()
        }
    }
}

@Composable
private fun PendingRow(
    pending: PendingEntry,
    today: CalendarDate,
    canConfirm: Boolean,
    onOpen: () -> Unit,
    onConfirm: () -> Unit,
) {
    val due = CalendarDate.parse(pending.entry.date)
    val isLate = due != null && due < today
    val isIncome = pending.entry.kind == EntryKind.INCOME
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable(onClick = onOpen).padding(vertical = 12.dp)) {
            Text(
                pending.entry.description.ifEmpty { pending.categoryName },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                (if (isLate) "Venceu em " else "Vence em ") + (due?.format() ?: pending.entry.date),
                color = if (isLate) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text((if (isIncome) "+" else "") + Money(pending.entry.amountCents).format(), fontWeight = FontWeight.Medium)
        TextButton(enabled = canConfirm, onClick = onConfirm) { Text(if (isIncome) "Recebi" else "Paguei") }
    }
}

@Composable
fun Total(label: String, cents: Long) {
    Column {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Text(Money(cents).format(), style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun EntryRow(entry: Entry, author: String?, onClick: () -> Unit) {
    val sign = if (entry.kind == EntryKind.INCOME) "+" else ""
    LedgerRow(
        title = entry.description.ifEmpty { entry.categoryName },
        details = listOfNotNull(
            entry.categoryName.takeIf { entry.description.isNotEmpty() },
            if (entry.installments > 1) "${entry.accountName} em ${entry.installments}x" else entry.accountName,
            author,
        ),
        amount = sign + Money(entry.amountCents).format(),
        onClick = onClick,
    )
}

@Composable
private fun TransferRow(transfer: Transfer, author: String?, onClick: () -> Unit) {
    LedgerRow(
        title = transfer.description.ifEmpty { if (transfer.statementMonth != null) "Pagamento de fatura" else "Transferência" },
        details = listOfNotNull("De ${transfer.fromAccountName} para ${transfer.toAccountName}", author),
        amount = Money(transfer.amountCents).format(),
        onClick = onClick,
    )
}

@Composable
fun LedgerRow(title: String, details: List<String>, amount: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                details.joinToString(" · "),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(amount, fontWeight = FontWeight.Medium)
    }
}
