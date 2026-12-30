package gastos.web

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gastos.contracts.Entry
import gastos.contracts.EntryKind
import gastos.contracts.LedgerOptions
import gastos.contracts.MonthView
import gastos.contracts.PendingEntry
import gastos.contracts.SearchView
import gastos.contracts.SharedCard
import gastos.contracts.StatementItem
import gastos.contracts.StatementSummary
import gastos.contracts.StatementView
import gastos.contracts.Transfer
import gastos.model.CalendarDate
import gastos.model.Money
import gastos.model.Month

data class EntriesFilter(
    val text: String = "",
    val day: Int? = null,
    val categoryId: String? = null,
    val accountId: String? = null,
) {
    val isSearching: Boolean get() = text.isNotBlank()

    fun accepts(entry: Entry): Boolean = accepts(entry.categoryId, entry.accountId)

    fun accepts(line: StatementLine): Boolean = accepts(line.categoryId, line.accountId)

    fun accepts(pending: PendingEntry): Boolean = accepts(pending.entry.categoryId, pending.entry.accountId)

    private fun accepts(category: String, account: String): Boolean =
        (categoryId == null || category == categoryId) && (accountId == null || account == accountId)

    fun accepts(transfer: Transfer): Boolean =
        categoryId == null && (accountId == null || transfer.fromAccountId == accountId || transfer.toAccountId == accountId)
}

/** One purchase or installment on a statement. It has a [pending] instead of an [entry] when it only repeats later. */
class StatementLine private constructor(
    val entry: Entry?,
    val pending: PendingEntry?,
    val categoryId: String,
    val categoryName: String,
    val accountId: String,
    val accountName: String,
    val spaceId: String,
    val sharedWith: String?,
    val kind: EntryKind,
    val description: String,
    val date: String,
    val cents: Long,
    val paidCents: Long,
    val installment: Int,
) {
    constructor(item: StatementItem) : this(
        item.entry, null, item.entry.categoryId, item.entry.categoryName, item.entry.accountId, item.entry.accountName,
        item.entry.spaceId, item.entry.sharedWith, item.entry.kind, item.entry.description, item.entry.date, item.amountCents,
        item.paidCents, item.installment,
    )

    constructor(pending: PendingEntry) : this(
        null, pending, pending.entry.categoryId, pending.categoryName, pending.entry.accountId, pending.accountName,
        pending.spaceId, pending.entry.sharedWith, pending.entry.kind, pending.entry.description, pending.entry.date,
        pending.entry.amountCents, pending.paidCents, 1,
    )
}

/** What is missing for these purchases. A refund lowers it. */
private val List<StatementLine>.unpaidCents: Long
    get() = sumOf { if (it.kind == EntryKind.EXPENSE) it.cents - it.paidCents else it.paidCents - it.cents }

private val StatementView.lines: List<StatementLine>
    get() = (expected.map(::StatementLine) + items.map(::StatementLine)).sortedByDescending { it.date }

private val SharedCard.lines: List<StatementLine>
    get() = (expected.map(::StatementLine) + items.map(::StatementLine)).sortedByDescending { it.date }

/** The purchases of each card that are due in the month, by the day they are due. */
private val MonthView.cardLines: List<Pair<String, List<StatementLine>>>
    get() = statements.map { it.summary.dueDate to it.lines } + sharedCards.map { it.dueDate to it.lines }

/** Where did the money go? The lighter the day, the more was spent on it. A statement counts on the day it is due, once it is paid. */
@Composable
fun EntriesPanel(
    view: MonthView,
    month: Month,
    today: CalendarDate,
    isWide: Boolean,
    filter: EntriesFilter,
    onFilter: (EntriesFilter) -> Unit,
) {
    val outside = view.entries.filter { it.kind == EntryKind.EXPENSE && filter.accepts(it) }
        .mapNotNull { entry -> CalendarDate.parse(entry.date)?.let { it.day to entry.amountCents } }
    val onCards = view.cardLines.mapNotNull { (dueDate, lines) ->
        val cents = lines.filter { it.kind == EntryKind.EXPENSE && filter.accepts(it) }.sumOf { it.paidCents }
        CalendarDate.parse(dueDate)?.let { it.day to cents }
    }
    val spending = (outside + onCards).groupBy({ it.first }, { it.second }).mapValues { it.value.sum() }.filterValues { it > 0 }
    val selected = filter.day
    val top = spending.maxByOrNull { it.value }
    val toPay = view.pending.filter {
        it.entry.kind == EntryKind.EXPENSE && filter.accepts(it) && (selected == null || it.entry.date == month.day(selected).iso)
    }.sumOf { it.entry.amountCents } +
        view.cardLines.filter { (dueDate, _) -> selected == null || dueDate == month.day(selected).iso }
            .sumOf { (_, lines) -> lines.filter(filter::accepts).unpaidCents.coerceAtLeast(0) }
    TwoColumns(
        isWide,
        first = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BigNumber(
                    when {
                        selected != null -> month.day(selected).dayAndMonth
                        top != null -> "Dia de maior gasto: ${month.day(top.key).dayAndMonth}"
                        else -> "Nenhum gasto em ${month.name}"
                    },
                    if (selected != null) spending[selected] ?: 0L else top?.value ?: 0L,
                )
                Text(
                    if (selected != null) {
                        "Toque de novo no dia para ver o mês inteiro"
                    } else if (onCards.any { it.second > 0 }) {
                        "Mais claro, mais gasto. A fatura paga conta no vencimento"
                    } else {
                        "Quanto mais claro o dia, mais você gastou"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                // With a day selected, the large number already is the spending.
                if (selected == null) Figure("Gastos no mês", spending.values.sum(), Modifier.weight(1f))
                Figure("Contas a pagar", toPay, Modifier.weight(1f))
            }
        },
        second = { SpendingCalendar(spending, month, today, selected) { onFilter(filter.copy(day = it)) } },
    )
}

/** A search looks at every month. */
@Composable
fun EntriesBody(
    view: MonthView,
    /** Null while the answer has not arrived. */
    found: SearchView?,
    options: LedgerOptions,
    month: Month,
    today: CalendarDate,
    isWide: Boolean,
    filter: EntriesFilter,
    onFilter: (EntriesFilter) -> Unit,
    onOpen: (Entry) -> Unit,
    onOpenTransfer: (Transfer) -> Unit,
    /** Changes each time the data is loaded, even when it comes back the same. */
    version: Any,
    canConfirm: Boolean,
    forecastActions: ForecastActions,
) {
    val onCards = view.statements.flatMap { it.items } + view.sharedCards.flatMap { it.items }
    val source = if (filter.isSearching) found?.entries.orEmpty() else view.entries + onCards.map { it.entry }
    val lines = if (filter.isSearching) emptyList() else view.cardLines.flatMap { it.second }
    val pending = if (filter.isSearching) found?.pending.orEmpty() else view.pending
    val transfers = view.transfers
    TwoColumns(
        isWide,
        first = {
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                SearchField(filter.text) { onFilter(filter.copy(text = it)) }
                Filters(source, lines + pending.map(::StatementLine), transfers.takeUnless { filter.isSearching }.orEmpty(), options, filter, onFilter)
            }
            if (!filter.isSearching && filter.day == null) WeekdaySection(source.filter(filter::accepts))
        },
        second = {
            val actions = EntryActions(onOpen, onOpenTransfer, forecastActions.onOpenPending, forecastActions.onOpenStatement)
            val date = filter.day?.takeUnless { filter.isSearching }?.let { month.day(it).iso }
            val shownPending = pending.filter { filter.accepts(it) && (date == null || it.entry.date == date) }
            // A statement with only a payment still shows up while nothing is filtered.
            val cards = if (filter.isSearching) emptyList() else view.shownCards(filter)
                .filter { it.lines.isNotEmpty() || (it.all.isEmpty() && filter.categoryId == null && filter.accountId == null) }
                .filter { date == null || it.dueDate == date }
            val (unpaid, paid) = cards.partition { it.unpaidCents > 0 }
            PendingSections(shownPending, unpaid, listOf(version, found), today, canConfirm, forecastActions, actions)
            if (filter.isSearching) {
                val accepted = source.filter(filter::accepts)
                when {
                    found == null -> Text("Buscando…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    accepted.isEmpty() -> if (shownPending.isEmpty()) Text("Nada encontrado para \"${filter.text.trim()}\".")
                    else -> EntryList(accepted, emptyList(), emptyList(), today, actions)
                }
            } else {
                val shown = view.entries.filter { filter.accepts(it) && (date == null || it.date == date) }
                val shownTransfers = transfers.filter { filter.accepts(it) && (date == null || it.date == date) }
                if (shown.isEmpty() && shownTransfers.isEmpty() && paid.isEmpty()) {
                    if (shownPending.isEmpty() && unpaid.isEmpty()) Text("Nenhum lançamento aqui.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    EntryList(shown, shownTransfers, paid, today, actions)
                }
            }
        },
    )
}

/** Not part of the spending yet, so it stays apart from what already happened. */
@Composable
private fun PendingSections(
    pending: List<PendingEntry>,
    cards: List<ShownCard>,
    version: Any,
    today: CalendarDate,
    canConfirm: Boolean,
    actions: ForecastActions,
    entryActions: EntryActions,
) {
    listOf(
        Triple(EntryKind.EXPENSE, "Contas a pagar", "ainda não conta nos gastos"),
        Triple(EntryKind.INCOME, "A receber", "ainda não conta nas receitas"),
    ).forEach { (kind, title, note) ->
        val items = pending.filter { it.entry.kind == kind }
        val statements = if (kind == EntryKind.EXPENSE) cards else emptyList()
        if (items.isEmpty() && statements.isEmpty()) return@forEach
        val total = items.sumOf { it.entry.amountCents } + statements.sumOf { it.unpaidCents }
        Section(title, "${Money(total).format()}, $note") {
            Timeline(items, emptyList(), emptyList(), version, today, canConfirm, actions)
            statements.forEach { StatementGroup(it, today, entryActions, actions.onPayStatement) }
        }
    }
}

/** Bills that repeat and large purchases in installments would hide the habit of every week. */
@Composable
private fun WeekdaySection(entries: List<Entry>) {
    val totals = LongArray(WEEKDAYS.size)
    entries.filter { it.kind == EntryKind.EXPENSE && !it.isRecurring && it.installments == 1 }.forEach { entry ->
        CalendarDate.parse(entry.date)?.let { totals[it.weekday] += entry.amountCents }
    }
    if (totals.count { it > 0 } < 2) return
    val top = totals.indexOf(totals.max())
    val who = if (LocalViewer.current.isShared) "a casa" else "você"
    Section("${WEEKDAYS[top].second} é quando $who mais gasta", "Total por dia da semana, sem contas recorrentes nem parceladas") {
        ColumnChart(totals.mapIndexed { index, cents -> ChartColumn(WEEKDAYS[index].first, cents, index == top) })
    }
}

private val WEEKDAYS = listOf(
    "dom" to "Domingo", "seg" to "Segunda", "ter" to "Terça", "qua" to "Quarta", "qui" to "Quinta", "sex" to "Sexta", "sáb" to "Sábado",
)

@Composable
private fun SpendingCalendar(
    spending: Map<Int, Long>,
    month: Month,
    today: CalendarDate,
    selected: Int?,
    onSelect: (Int?) -> Unit,
) {
    val ranking = spending.values.distinct().sorted()
    // By position and not by amount, so one large bill does not make every other day look the same.
    fun level(cents: Long) = 1 + ((ranking.indexOf(cents) + 1) * 4 - 1) / ranking.size
    val shown = entrance(1100)
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(5.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(5.dp)) {
            WEEKDAYS.forEach { (name, _) -> Box(Modifier.weight(1f), Alignment.Center) { SmallText(name) } }
        }
        val cells = List<Int?>(month.day(1).weekday) { null } + (1..month.length)
        cells.chunked(7).forEachIndexed { week, days ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(5.dp)) {
                days.forEachIndexed { weekday, day ->
                    if (day == null) {
                        Box(Modifier.weight(1f))
                    } else {
                        val date = month.day(day)
                        DayCell(
                            date = date,
                            cents = spending[day] ?: 0L,
                            level = spending[day]?.let(::level) ?: 0,
                            isFuture = date > today,
                            isMarked = selected == day || (selected == null && date == today),
                            // The days show up in diagonal waves.
                            modifier = Modifier.weight(1f).poppingItem(shown, week + weekday, 11),
                        ) { onSelect(if (selected == day) null else day) }
                    }
                }
                repeat(7 - days.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

private fun Modifier.poppingItem(progress: State<Float>, index: Int, count: Int): Modifier = graphicsLayer {
    val part = progress.value.forItem(index, count)
    alpha = part
    scaleX = 0.5f + part / 2
    scaleY = scaleX
}

@Composable
private fun DayCell(
    date: CalendarDate,
    cents: Long,
    level: Int,
    isFuture: Boolean,
    isMarked: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = chartColors
    val shape = RoundedCornerShape(12.dp)
    val isEmptyFuture = isFuture && level == 0
    val ring by animateDpAsState(if (isMarked) 2.dp else 0.dp)
    // The gap between the ring and the day keeps it visible on the lightest ones.
    Box(modifier.border(ring, if (isMarked) colors.line else Color.Transparent, RoundedCornerShape(14.dp)).padding(ring * 1.5f)) {
        Box(
            Modifier.fillMaxWidth().height(44.dp - ring * 3f).clip(shape)
                .background(if (isEmptyFuture) Color.Transparent else colors.heat[level])
                .clickable(onClick = onClick)
                .semantics { contentDescription = "${date.dayAndMonth}, ${Money(cents).format()}" },
            Alignment.Center,
        ) {
            Text(
                date.day.toString(),
                color = if (isEmptyFuture) MaterialTheme.colorScheme.onSurfaceVariant else colors.onHeat[level],
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun SearchField(text: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = text,
        onValueChange = { onChange(it.take(60)) },
        modifier = Modifier.fillMaxWidth(),
        placeholder = { Text("Buscar em todos os meses") },
        trailingIcon = if (text.isEmpty()) null else ({ TextButton(onClick = { onChange("") }) { Text("Limpar") } }),
        singleLine = true,
        shape = CircleShape,
    )
}

private enum class OpenFilter { CATEGORY, ACCOUNT }

@Composable
private fun Filters(
    entries: List<Entry>,
    lines: List<StatementLine>,
    transfers: List<Transfer>,
    options: LedgerOptions,
    filter: EntriesFilter,
    onFilter: (EntriesFilter) -> Unit,
) {
    var open by remember { mutableStateOf<OpenFilter?>(null) }
    // The entries keep the names of archived accounts and categories.
    val categoryNames = options.categories.associate { it.id to it.name } + entries.associate { it.categoryId to it.categoryName } +
        lines.associate { it.categoryId to it.categoryName }
    val accountNames = options.accounts.associate { it.id to it.name } + entries.associate { it.accountId to it.accountName } +
        lines.associate { it.accountId to it.accountName }
    val usedCategories = entries.map { it.categoryId } + lines.map { it.categoryId } + listOfNotNull(filter.categoryId)
    val usedAccounts = entries.map { it.accountId } + lines.map { it.accountId } + transfers.flatMap { listOf(it.fromAccountId, it.toAccountId) } +
        listOfNotNull(filter.accountId)
    fun toggle(which: OpenFilter) {
        open = if (open == which) null else which
    }

    Column(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = filter.categoryId == null && filter.accountId == null,
                onClick = {
                    open = null
                    onFilter(filter.copy(categoryId = null, accountId = null))
                },
                label = { Text("Todos") },
            )
            FilterChip(
                selected = filter.categoryId != null,
                onClick = { toggle(OpenFilter.CATEGORY) },
                label = { Text(filter.categoryId?.let { categoryNames[it] } ?: "Categoria", maxLines = 1) },
            )
            if (!LocalViewer.current.isShared) {
                FilterChip(
                    selected = filter.accountId != null,
                    onClick = { toggle(OpenFilter.ACCOUNT) },
                    label = { Text(filter.accountId?.let { accountNames[it] } ?: "Conta ou cartão", maxLines = 1) },
                )
            }
        }
        when (open) {
            OpenFilter.CATEGORY -> FilterOptions(usedCategories, categoryNames, filter.categoryId) {
                open = null
                onFilter(filter.copy(categoryId = it))
            }
            OpenFilter.ACCOUNT -> FilterOptions(usedAccounts, accountNames, filter.accountId) {
                open = null
                onFilter(filter.copy(accountId = it))
            }
            null -> Unit
        }
    }
}

/** Choosing the selected option again removes the filter. */
@Composable
private fun FilterOptions(ids: List<String>, names: Map<String, String>, selected: String?, onSelect: (String?) -> Unit) {
    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = chartColors.grid)
    if (ids.isEmpty()) {
        Text("Nada para filtrar aqui.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val sorted = ids.distinct().sortedBy { names[it].orEmpty().lowercase() }
    Choices(sorted, selected, { names[it] ?: "Arquivada" }) { onSelect(if (it == selected) null else it) }
}

private class EntryActions(
    val onOpen: (Entry) -> Unit,
    val onOpenTransfer: (Transfer) -> Unit,
    val onOpenExpected: (PendingEntry) -> Unit,
    val onOpenStatement: (StatementSummary) -> Unit,
)

/** A statement, or what someone shares from one, with the [lines] that passed the filter, out of [all] of them. */
private class ShownCard(
    val summary: StatementSummary?,
    val shared: SharedCard?,
    val dueDate: String,
    val all: List<StatementLine>,
    val lines: List<StatementLine>,
) {
    val isPart: Boolean = lines.size < all.size
    val cents: Long = lines.sumOf { if (it.kind == EntryKind.EXPENSE) it.cents else -it.cents }

    /** What is missing from the [lines]. */
    val unpaidCents: Long = lines.unpaidCents
}

private fun MonthView.shownCards(filter: EntriesFilter): List<ShownCard> =
    statements.map { ShownCard(it.summary, null, it.summary.dueDate, it.lines, it.lines.filter(filter::accepts)) } +
        sharedCards.map { ShownCard(null, it, it.dueDate, it.lines, it.lines.filter(filter::accepts)) }

/** What happened on a day, or one statement on the day it is due. */
private class EntryGroup(val date: String, val statement: ShownCard?)

@Composable
private fun EntryList(
    entries: List<Entry>,
    transfers: List<Transfer>,
    statements: List<ShownCard>,
    today: CalendarDate,
    actions: EntryActions,
) {
    val shown = entrance(1200)
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(18.dp)) {
        val lines = statements.flatMap { it.lines }
        val spent = entries.filter { it.kind == EntryKind.EXPENSE }.sumOf { it.amountCents } +
            lines.filter { it.kind == EntryKind.EXPENSE }.sumOf { it.cents }
        val count = entries.size + transfers.size + lines.size
        val note = if (entries.any { it.installments > 1 }) ". Compras parceladas aparecem pelo valor cheio" else ""
        Text(
            (if (count == 1) "1 lançamento" else "$count lançamentos") + ", ${Money(spent).format()} em gastos" + note,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        val entriesByDate = entries.groupBy { it.date }
        val transfersByDate = transfers.groupBy { it.date }
        val groups = (entriesByDate.keys + transfersByDate.keys).map { EntryGroup(it, null) } +
            statements.map { EntryGroup(it.dueDate, it) }
        groups.sortedByDescending { it.date }.forEachIndexed { index, group ->
            // Only the first groups are on the screen when the list opens.
            Column(Modifier.fillMaxWidth().risingItem(shown, minOf(index, 6), 7)) {
                if (group.statement != null) {
                    StatementGroup(group.statement, today, actions, onPay = null)
                } else {
                    val dayEntries = entriesByDate[group.date].orEmpty()
                    val daySpent = dayEntries.filter { it.kind == EntryKind.EXPENSE }.sumOf { it.amountCents }
                    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), Arrangement.SpaceBetween) {
                        SmallText(dayTitle(group.date, today))
                        if (daySpent > 0) SmallText(Money(daySpent).format())
                    }
                    HorizontalDivider(color = chartColors.grid)
                    dayEntries.forEach { entry -> EntryRow(entry, today) { actions.onOpen(entry) } }
                    transfersByDate[group.date].orEmpty().forEach { transfer ->
                        TransferRow(transfer) { actions.onOpenTransfer(transfer) }
                    }
                }
            }
        }
    }
}

/** The purchases stay together, because it is the statement that weighs on the month. */
@Composable
private fun StatementGroup(statement: ShownCard, today: CalendarDate, actions: EntryActions, onPay: ((StatementSummary) -> Unit)?) {
    val summary = statement.summary
    val viewer = LocalViewer.current
    val dueDay = CalendarDate.parse(statement.dueDate)?.dayAndMonth
    val (status, isLate) = summary?.status(today) ?: when {
        statement.unpaidCents <= 0 -> "Paga, venceu em $dueDay" to false
        statement.dueDate < today.iso -> "Venceu em $dueDay" to true
        else -> "Vence em $dueDay" to false
    }
    val isPartlyPaid = statement.unpaidCents in 1..<statement.cents
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = summary != null) { summary?.let(actions.onOpenStatement) }.padding(vertical = 10.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    statement.shared?.title(viewer) ?: "Fatura ${summary?.cardName}", maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    if (statement.isPart && summary != null) "Parte da fatura de ${Money(summary.totalCents).format()}" else status,
                    color = if (isLate) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    Money(if (isPartlyPaid) statement.unpaidCents else statement.cents).format(),
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (isPartlyPaid) SmallText("de ${Money(statement.cents).format()}")
                // The payment is for the whole statement, even when only a part of it is on the screen.
                if (onPay != null && summary != null) LinkText("Paguei", { onPay(summary) })
            }
        }
        statement.lines.forEach { line ->
            HorizontalDivider(color = MaterialTheme.colorScheme.surface)
            val entry = line.entry
            LedgerRow(
                title = line.description.ifEmpty { line.categoryName },
                details = listOfNotNull(
                    CalendarDate.parse(line.date)?.dayAndMonth,
                    if (entry == null) "vai entrar sozinho" else "parcela ${line.installment} de ${entry.installments}".takeIf { entry.installments > 1 },
                    line.categoryName.takeIf { line.description.isNotEmpty() },
                ),
                sharedWith = line.sharedWith,
                amount = (if (line.kind == EntryKind.INCOME) "-" else "") + Money(line.cents).format(),
                onClick = { if (entry != null) actions.onOpen(entry) else line.pending?.let(actions.onOpenExpected) },
                enabled = viewer.canOpen(line.spaceId),
            )
        }
    }
}

private fun dayTitle(iso: String, today: CalendarDate): String {
    val date = CalendarDate.parse(iso) ?: return iso
    return when {
        date == today -> "Hoje, ${date.dayAndMonth}"
        date == today.previousDay() -> "Ontem, ${date.dayAndMonth}"
        date.month.year != today.month.year -> "${date.dayAndMonth} de ${date.month.year}"
        else -> date.dayAndMonth
    }
}

@Composable
private fun EntryRow(entry: Entry, today: CalendarDate, onClick: () -> Unit) {
    val viewer = LocalViewer.current
    val account = entry.accountName.ifEmpty { if (entry.onCard) "no cartão" else "" }
    val sign = if (entry.kind == EntryKind.INCOME) "+" else ""
    LedgerRow(
        title = entry.description.ifEmpty { entry.categoryName },
        details = listOfNotNull(
            entry.categoryName.takeIf { entry.description.isNotEmpty() },
            (if (entry.installments > 1) "$account em ${entry.installments}x" else account).takeIf { it.isNotEmpty() },
            entry.statementMonth?.let(Month::parse)?.let { month ->
                "fatura ${month.shortName}" + if (month.year == today.month.year) "" else " ${month.year}"
            },
            entry.paidOn?.let(CalendarDate::parse)?.let {
                "${if (entry.kind == EntryKind.INCOME) "recebido" else "pago"} em ${it.day} ${it.month.shortName}"
            },
            viewer.name(entry.createdBy),
        ),
        sharedWith = entry.sharedWith,
        amount = sign + Money(entry.amountCents).format(),
        onClick = onClick,
        enabled = viewer.canOpen(entry.spaceId),
    )
}

@Composable
private fun TransferRow(transfer: Transfer, onClick: () -> Unit) {
    LedgerRow(
        title = transfer.description.ifEmpty { "Transferência" },
        details = listOfNotNull("De ${transfer.fromAccountName} para ${transfer.toAccountName}", LocalViewer.current.name(transfer.createdBy)),
        amount = Money(transfer.amountCents).format(),
        onClick = onClick,
    )
}

@Composable
fun LedgerRow(
    title: String,
    details: List<String>,
    amount: String,
    onClick: () -> Unit,
    sharedWith: String? = null,
    enabled: Boolean = true,
) {
    Row(
        Modifier.fillMaxWidth().clickable(enabled, onClick = onClick).padding(vertical = 10.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            TaggedTitle(title, sharedWith)
            Text(
                details.joinToString(", "),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(amount, fontWeight = FontWeight.SemiBold)
    }
}
