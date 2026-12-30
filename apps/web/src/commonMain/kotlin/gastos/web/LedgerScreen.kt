package gastos.web

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import gastos.contracts.Account
import gastos.contracts.AccountBalance
import gastos.contracts.ConfirmInput
import gastos.contracts.Entry
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.ForecastView
import gastos.contracts.HouseholdUser
import gastos.contracts.LedgerOptions
import gastos.contracts.MonthView
import gastos.contracts.OutlookView
import gastos.contracts.PendingEntry
import gastos.contracts.SearchView
import gastos.contracts.Space
import gastos.contracts.SpaceKind
import gastos.contracts.SummaryView
import gastos.contracts.Transfer
import gastos.contracts.User
import gastos.model.CalendarDate
import gastos.model.CardCycle
import gastos.model.Money
import gastos.model.Month
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed interface Page {
    data object MonthPage : Page
    /** Without a [spaceId], it is about the personal space. */
    data class FormPage(val mode: FormMode, val back: Page = MonthPage, val spaceId: String? = null) : Page
    data class TransferPage(val transfer: Transfer?, val back: Page = MonthPage) : Page
    data object AccountsPage : Page
    data object RecurringPage : Page
    data object CardsPage : Page
    data class StatementPage(val cardId: String, val month: Month, val back: Page) : Page
    data class PaymentPage(val payment: StatementPayment, val back: Page) : Page
    data class BudgetPage(val month: Month) : Page
    data object SettingsPage : Page
}

/** Everything the screen shows for one space and month. Loaded together, so it never mixes spaces. */
private class Loaded(
    val spaceId: String,
    val month: Month,
    val options: LedgerOptions,
    val view: MonthView,
    val summary: SummaryView,
    val forecast: ForecastView,
    val forecastDays: Int,
    val outlook: OutlookView,
    val own: OwnSpace,
)

/** Where new entries go: the space of the person, even while the shared one is on the screen. */
private class OwnSpace(val id: String, val name: String, val options: LedgerOptions, val balances: List<AccountBalance>)

/** What the month shows. The leaving content keeps its own data while the next one comes in. */
private class MonthContent(val tab: MonthTab, val span: ForecastSpan, val data: Loaded, val viewer: Viewer) {
    private val part = if (tab == MonthTab.FORECAST) span.ordinal else 0

    /** The forecast is the same for every month. */
    val key: Any = listOf(tab, part, data.spaceId, data.month.takeIf { tab != MonthTab.FORECAST })
    val order: Int = tab.ordinal * 100_000 + if (tab == MonthTab.FORECAST) part else data.month.year * 12 + data.month.number
}

@Composable
fun LedgerScreen(api: Api, platform: Platform, user: User, onLoggedOut: () -> Unit) {
    var spaces by remember { mutableStateOf<List<Space>>(emptyList()) }
    var users by remember { mutableStateOf<List<HouseholdUser>>(emptyList()) }
    var spaceId by remember { mutableStateOf<String?>(null) }
    var month by remember { mutableStateOf(platform.today().month) }
    var loaded by remember { mutableStateOf<Loaded?>(null) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    var tab by remember { mutableStateOf(MonthTab.SUMMARY) }
    var span by remember { mutableStateOf(ForecastSpan.MONTH) }
    var forecastDays by remember { mutableStateOf(30) }
    var outlookMonth by remember { mutableStateOf(0) }
    var isEntering by remember { mutableStateOf(false) }
    var filter by remember { mutableStateOf(EntriesFilter()) }
    var restoreUndo by remember { mutableStateOf<RestoreUndo?>(null) }
    var found by remember { mutableStateOf<SearchView?>(null) }
    val scrolls = remember { MonthTab.entries.associateWith { ScrollState(0) } }
    var page by remember { mutableStateOf<Page>(Page.MonthPage) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(spaceId, month, forecastDays, refresh) {
        try {
            loadError = null
            if (spaces.isEmpty()) {
                coroutineScope {
                    val everyone = async { api.users() }
                    spaces = api.spaces()
                    users = everyone.await()
                }
            }
            val space = spaceId ?: spaces.first().id
            val personal = spaces.find { it.kind == SpaceKind.PERSONAL } ?: spaces.first()
            val today = platform.today()
            val days = forecastDays
            loaded = coroutineScope {
                val options = async { api.options(space) }
                val view = async { api.month(space, month) }
                val summary = async { api.summary(space, month, today) }
                val forecast = async { api.forecast(space, today, days) }
                val outlook = async { api.outlook(space, today) }
                val ownOptions = if (personal.id == space) options else async { api.options(personal.id) }
                val balances = async { api.balances(personal.id, today) }
                Loaded(
                    space, month, options.await(), view.await(), summary.await(), forecast.await(), days,
                    outlook.await(), OwnSpace(personal.id, personal.name, ownOptions.await(), balances.await()),
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is ApiException && e.sessionEnded) onLoggedOut() else loadError = e.message ?: "Sem resposta"
        }
    }

    val space = spaces.find { it.id == (spaceId ?: spaces.firstOrNull()?.id) }
    val home = spaces.find { it.kind == SpaceKind.SHARED }
    val ownViewer = Viewer(spaceIds = spaces.map { it.id }.toSet(), tags = listOfNotNull(home).associate { it.id to it.name })
    val sharedViewer = Viewer(isShared = true, names = users.associate { it.id to it.name }, spaceIds = spaces.map { it.id }.toSet())
    // While another month loads, the previous one stays on the screen. After an error it would be misleading.
    val current = loaded?.takeIf { it.spaceId == space?.id && (it.month == month || loadError == null) }

    LaunchedEffect(space?.id, filter.text.trim(), refresh) {
        found = null
        if (space == null || !filter.isSearching) return@LaunchedEffect
        delay(300)
        try {
            found = api.search(space.id, platform.today(), filter.text)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is ApiException && e.sessionEnded) onLoggedOut() else loadError = e.message ?: "Sem resposta"
        }
    }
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

    fun confirmAsPlanned(pending: PendingEntry) {
        val due = pending.dueMonth ?: return
        val id = confirmationIds.getOrPut("${pending.id}/${due.iso}") { newId() }
        runner.run {
            try {
                val target = pending.spaceId
                // The money moves now, but it counts in the month of the bill.
                val entry = api.complete(pending).entry.copy(paidOn = platform.today().iso)
                val message = pending.confirmedText(due, platform.today().month)
                if (pending.repeats) {
                    api.confirmRecurring(target, pending.id, due, ConfirmInput(id, entry))
                    offerUndo(message) { api.deleteEntry(target, id) }
                } else {
                    api.confirmBill(target, pending.id, entry)
                    offerUndo(message) { api.saveBill(target, pending.id, entry) }
                }
            } finally {
                // Also after an error, because someone else may have confirmed it first.
                refresh++
            }
        }
    }

    val forecastActions = ForecastActions(
        onAccounts = { page = Page.AccountsPage },
        onRecurring = { page = Page.RecurringPage },
        onCards = { page = Page.CardsPage },
        onOpenPending = { pending ->
            pending.dueMonth?.let { due ->
                runner.run { page = Page.FormPage(FormMode.ConfirmPending(api.complete(pending), due), spaceId = pending.spaceId) }
            }
        },
        onConfirm = { pending -> confirmAsPlanned(pending) },
        onOpenStatement = { statement ->
            Month.parse(statement.month)?.let { page = Page.StatementPage(statement.cardId, it, Page.MonthPage) }
        },
        onPayStatement = { page = Page.PaymentPage(StatementPayment.of(it), Page.MonthPage) },
    )

    val quickRunner = rememberActionRunner(onLoggedOut)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 960.dp
        Scaffold(
            snackbarHost = {
                SnackbarHost(snackbar, Modifier.padding(bottom = if (page == Page.MonthPage) 84.dp else 0.dp)) {
                    Snackbar(it, shape = RoundedCornerShape(20.dp))
                }
            },
        ) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), Alignment.TopCenter) {
                when (val shown = page) {
                    Page.MonthPage -> {
                        Column(Modifier.fillMaxSize().verticalScroll(scrolls.getValue(tab)), horizontalAlignment = Alignment.CenterHorizontally) {
                            val view = current?.let { MonthContent(tab, span, it, if (it.spaceId == home?.id) sharedViewer else ownViewer) }
                            Panel(
                                header = {
                                    MonthHeader(
                                        spaces, space,
                                        onSpace = {
                                            spaceId = it.id
                                            filter = EntriesFilter()
                                            outlookMonth = 0
                                        },
                                        // The forecast always starts today.
                                        month = month.takeIf { tab != MonthTab.FORECAST },
                                        currentMonth = platform.today().month,
                                        onMonth = {
                                            month = it
                                            filter = filter.copy(day = null)
                                        },
                                        onSettings = { page = Page.SettingsPage },
                                    )
                                },
                            ) {
                                if (tab == MonthTab.FORECAST && view != null) {
                                    Segments(
                                        ForecastSpan.entries, span, { it.label },
                                        onSelect = {
                                            span = it
                                            if (it.days != null) forecastDays = it.days
                                        },
                                        Modifier.widthIn(max = 420.dp).fillMaxWidth(),
                                    )
                                }
                                if (view != null) {
                                    SlidingContent(view, { it.key }, { it.order }) { shownView ->
                                        CompositionLocalProvider(LocalViewer provides shownView.viewer) {
                                            val data = shownView.data
                                            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp)) {
                                                when (shownView.tab) {
                                                    MonthTab.SUMMARY -> SummaryPanel(
                                                        data.summary, data.forecast, data.own.balances, data.month, platform.today(), isWide,
                                                        onAccounts = forecastActions.onAccounts,
                                                    ) { page = Page.BudgetPage(data.month) }
                                                    MonthTab.FORECAST -> if (shownView.span == ForecastSpan.YEAR) {
                                                        OutlookPanel(data.outlook, outlookMonth, isWide) { outlookMonth = it }
                                                    } else {
                                                        ForecastPanel(
                                                            data.forecast, data.forecastDays, platform.today(), forecastActions.onAccounts,
                                                        )
                                                    }
                                                    MonthTab.ENTRIES -> EntriesPanel(
                                                        data.view, data.month, platform.today(), isWide, filter,
                                                    ) { filter = it }
                                                }
                                            }
                                        }
                                    }
                                } else if (loadError == null) {
                                    CircularProgressIndicator()
                                }
                            }
                            Column(
                                // The bottom space keeps the floating bar away from the last item.
                                Modifier.widthIn(max = CONTENT_WIDTH.dp).fillMaxWidth().padding(20.dp, 28.dp, 20.dp, 120.dp),
                            ) {
                                if (loadError != null) {
                                    ErrorText(loadError)
                                    TextButton(onClick = { refresh++ }) { Text("Tentar de novo") }
                                }
                                ErrorText(runner.error)
                                if (view != null) {
                                    SlidingContent(view, { it.key }, { it.order }) { shownView ->
                                        CompositionLocalProvider(LocalViewer provides shownView.viewer) {
                                            val data = shownView.data
                                            when (shownView.tab) {
                                                MonthTab.SUMMARY -> SummaryBody(
                                                    data.summary, data.month, isWide,
                                                    onMonth = { month = it },
                                                    onCategory = {
                                                        filter = EntriesFilter(categoryId = it)
                                                        tab = MonthTab.ENTRIES
                                                    },
                                                    onBudget = { page = Page.BudgetPage(data.month) },
                                                )
                                                MonthTab.FORECAST -> if (shownView.span == ForecastSpan.YEAR) {
                                                    OutlookBody(
                                                        data.outlook, outlookMonth, isWide,
                                                        forecastActions.onAccounts, forecastActions.onRecurring,
                                                    )
                                                } else {
                                                    ForecastBody(data.forecast, data, platform.today(), isWide, !runner.running, forecastActions)
                                                }
                                                MonthTab.ENTRIES -> EntriesBody(
                                                    view = data.view,
                                                    found = found,
                                                    options = data.options,
                                                    month = data.month,
                                                    today = platform.today(),
                                                    isWide = isWide,
                                                    filter = filter,
                                                    onFilter = { filter = it },
                                                    onOpen = { entry ->
                                                        runner.run { page = Page.FormPage(FormMode.EditEntry(api.complete(entry)), spaceId = entry.spaceId) }
                                                    },
                                                    onOpenTransfer = { page = Page.TransferPage(it) },
                                                    version = data,
                                                    canConfirm = !runner.running,
                                                    forecastActions = forecastActions,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (current != null) {
                            BottomBar(
                                tab,
                                onTab = {
                                    tab = it
                                    runner.error = null
                                },
                                onNewEntry = { isEntering = true },
                                Modifier.align(Alignment.BottomCenter),
                            )
                            QuickEntry(
                                isEntering, current.own.options, current.own.balances, home, startsShared = current.spaceId == home?.id,
                                platform.today(), isWide, quickRunner,
                                onSave = { id, input ->
                                    quickRunner.run {
                                        api.saveEntry(current.own.id, id, input)
                                        isEntering = false
                                        refresh++
                                        val statement = current.own.options.accounts.find { it.id == input.accountId }?.let { statementFor(it, input.date) }
                                        val place = statement?.let { " na fatura de ${it.name}" }.orEmpty()
                                        offerUndo("Lançado$place: ${Money(input.amountCents).format()}") { api.deleteEntry(current.own.id, id) }
                                    }
                                },
                                onMore = {
                                    isEntering = false
                                    page = Page.FormPage(it)
                                },
                                onClose = { isEntering = false },
                            )
                        }
                    }
                    is Page.BudgetPage -> if (current != null) {
                        PageColumn {
                            BudgetPage(
                                api, space?.name.orEmpty(), current.spaceId, shown.month,
                                onDone = { goTo(Page.MonthPage) },
                                onSessionEnded = onLoggedOut,
                            )
                        }
                    }
                    is Page.FormPage -> if (current != null) {
                        PageColumn {
                            val isOwn = shown.spaceId == null || shown.spaceId == current.own.id
                            EntryForm(
                                api, platform,
                                spaceName = if (isOwn) current.own.name else space?.name.orEmpty(),
                                spaceId = if (isOwn) current.own.id else current.spaceId,
                                options = if (isOwn) current.own.options else current.options,
                                balances = if (isOwn) current.own.balances else emptyList(),
                                home = home.takeIf { isOwn },
                                mode = shown.mode,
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
                                api, platform, current.own.name, current.own.id, current.own.options, current.own.balances, shown.transfer,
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
                                api, platform, current.own.name, current.own.id, current.own.balances,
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
                                api, platform, current.own.name, current.own.id, refresh,
                                onChanged = { refresh++ },
                                onOpen = { cardId, statement -> page = Page.StatementPage(cardId, statement, Page.CardsPage) },
                                onBack = { goTo(Page.MonthPage) },
                                onSessionEnded = onLoggedOut,
                            )
                        }
                    }
                    is Page.StatementPage -> if (current != null) {
                        PageColumn(ownViewer) {
                            StatementPage(
                                api, platform.today(), current.own.id, shown.cardId, shown.month, refresh,
                                onMonth = { page = shown.copy(month = it) },
                                onOpenEntry = { page = Page.FormPage(FormMode.EditEntry(it), back = shown) },
                                onOpenExpected = { pending ->
                                    pending.dueMonth?.let { page = Page.FormPage(FormMode.ConfirmPending(pending, it), back = shown) }
                                },
                                onPayment = { page = Page.PaymentPage(it, back = shown) },
                                onBack = { goTo(shown.back) },
                                onSessionEnded = onLoggedOut,
                            )
                        }
                    }
                    is Page.PaymentPage -> if (current != null) {
                        PageColumn {
                            PaymentForm(
                                api, platform, current.own.id, current.own.options, current.own.balances, shown.payment,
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
                        PageColumn(ownViewer) {
                            RecurringPage(
                                api, current.own.name, current.own.id, refresh,
                                onOpen = { page = Page.FormPage(it, back = Page.RecurringPage) },
                                onBack = { goTo(Page.MonthPage) },
                                onSessionEnded = onLoggedOut,
                            )
                        }
                    }
                    Page.SettingsPage -> if (current != null && space != null) {
                        PageColumn {
                            SettingsPage(
                                api, platform, user, current.own.name, current.own.id, current.own.options, space, restoreUndo,
                                onRestored = {
                                    restoreUndo = it
                                    // It may point to accounts and categories that are gone.
                                    filter = EntriesFilter()
                                    refresh++
                                },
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
}

fun Entry.toInput() = EntryInput(
    kind, amountCents, description, date, accountId, categoryId, installments, paidInstallments, statementMonth, sharedWith, paidOn,
)

/** Where a purchase goes when nobody chooses the statement. Null when the account is not a card. */
fun statementFor(account: Account, date: String): Month? {
    val card = account.card ?: return null
    return CalendarDate.parse(date)?.let(CardCycle(card.closingDay, card.dueDay)::statementFor)
}

private fun PendingEntry.confirmedText(due: Month, current: Month): String {
    val isIncome = entry.kind == EntryKind.INCOME
    val done = if (isIncome) "Recebido hoje" else "Pago hoje"
    return if (due == current) done else "$done. Entra ${if (isIncome) "nas receitas" else "nos gastos"} de ${due.name}"
}

private val PendingEntry.dueMonth: Month? get() = CalendarDate.parse(entry.date)?.month

@Composable
private fun PageColumn(viewer: Viewer = Viewer(), content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CompositionLocalProvider(LocalViewer provides viewer) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxWidth(), Arrangement.spacedBy(12.dp), content = content)
        }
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
fun Total(label: String, cents: Long) {
    Column {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        Text(Money(cents).format(), style = MaterialTheme.typography.titleMedium)
    }
}
