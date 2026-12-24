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

    fun accepts(entry: Entry): Boolean =
        (categoryId == null || entry.categoryId == categoryId) && (accountId == null || entry.accountId == accountId)

    fun accepts(transfer: Transfer): Boolean =
        categoryId == null && (accountId == null || transfer.fromAccountId == accountId || transfer.toAccountId == accountId)
}

/** Where did the money go? The lighter the day, the more was spent on it. */
@Composable
fun EntriesPanel(
    entries: List<Entry>,
    month: Month,
    today: CalendarDate,
    isWide: Boolean,
    filter: EntriesFilter,
    onFilter: (EntriesFilter) -> Unit,
) {
    val spending = entries.filter { it.kind == EntryKind.EXPENSE && filter.accepts(it) }.groupBy { it.date }
        .mapNotNull { (date, items) -> CalendarDate.parse(date)?.let { it.day to items.sumOf { entry -> entry.amountCents } } }
        .toMap()
    val selected = filter.day
    val top = spending.maxByOrNull { it.value }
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
                    if (selected != null) "Toque de novo no dia para ver o mês inteiro" else "Quanto mais claro o dia, mais você gastou",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        second = { SpendingCalendar(spending, month, today, selected) { onFilter(filter.copy(day = it)) } },
    )
}

/** A search looks at every month. */
@Composable
fun EntriesBody(
    entries: List<Entry>,
    transfers: List<Transfer>,
    /** Null while the answer has not arrived. */
    found: List<Entry>?,
    options: LedgerOptions,
    /** Names by user id. Empty when only one person uses the space. */
    names: Map<String, String>,
    month: Month,
    today: CalendarDate,
    isWide: Boolean,
    filter: EntriesFilter,
    onFilter: (EntriesFilter) -> Unit,
    onOpen: (Entry) -> Unit,
    onOpenTransfer: (Transfer) -> Unit,
) {
    val source = if (filter.isSearching) found.orEmpty() else entries
    val accepted = source.filter(filter::accepts)
    TwoColumns(
        isWide,
        first = {
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
                SearchField(filter.text) { onFilter(filter.copy(text = it)) }
                Filters(source, transfers.takeUnless { filter.isSearching }.orEmpty(), options, filter, onFilter)
            }
            if (!filter.isSearching && filter.day == null) WeekdaySection(entries.filter(filter::accepts))
        },
        second = {
            if (filter.isSearching) {
                when {
                    found == null -> Text("Buscando…", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    accepted.isEmpty() -> Text("Nada encontrado para \"${filter.text.trim()}\".")
                    else -> EntryList(accepted, emptyList(), names, today, onOpen, onOpenTransfer)
                }
            } else {
                val date = filter.day?.let { month.day(it).iso }
                val shown = accepted.filter { date == null || it.date == date }
                val shownTransfers = transfers.filter { filter.accepts(it) && (date == null || it.date == date) }
                if (shown.isEmpty() && shownTransfers.isEmpty()) {
                    Text("Nenhum lançamento aqui.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    EntryList(shown, shownTransfers, names, today, onOpen, onOpenTransfer)
                }
            }
        },
    )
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
    Section("${WEEKDAYS[top].second} é quando você mais gasta", "Total por dia da semana, sem contas recorrentes nem parceladas") {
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
    fun level(cents: Long) = 1 + ranking.indexOf(cents) * 4 / ranking.size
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
    transfers: List<Transfer>,
    options: LedgerOptions,
    filter: EntriesFilter,
    onFilter: (EntriesFilter) -> Unit,
) {
    var open by remember { mutableStateOf<OpenFilter?>(null) }
    // The entries keep the names of archived accounts and categories.
    val categoryNames = options.categories.associate { it.id to it.name } + entries.associate { it.categoryId to it.categoryName }
    val accountNames = options.accounts.associate { it.id to it.name } + entries.associate { it.accountId to it.accountName }
    val usedCategories = entries.map { it.categoryId } + listOfNotNull(filter.categoryId)
    val usedAccounts = entries.map { it.accountId } + transfers.flatMap { listOf(it.fromAccountId, it.toAccountId) } +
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
            FilterChip(
                selected = filter.accountId != null,
                onClick = { toggle(OpenFilter.ACCOUNT) },
                label = { Text(filter.accountId?.let { accountNames[it] } ?: "Conta ou cartão", maxLines = 1) },
            )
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

@Composable
private fun EntryList(
    entries: List<Entry>,
    transfers: List<Transfer>,
    names: Map<String, String>,
    today: CalendarDate,
    onOpen: (Entry) -> Unit,
    onOpenTransfer: (Transfer) -> Unit,
) {
    val shown = entrance(1200)
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(18.dp)) {
        val spent = entries.filter { it.kind == EntryKind.EXPENSE }.sumOf { it.amountCents }
        val count = entries.size + transfers.size
        val note = if (entries.any { it.installments > 1 }) ". Compras parceladas aparecem pelo valor cheio" else ""
        Text(
            (if (count == 1) "1 lançamento" else "$count lançamentos") + ", ${Money(spent).format()} em gastos" + note,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        val entriesByDate = entries.groupBy { it.date }
        val transfersByDate = transfers.groupBy { it.date }
        (entriesByDate.keys + transfersByDate.keys).sortedDescending().forEachIndexed { index, date ->
            val dayEntries = entriesByDate[date].orEmpty()
            val daySpent = dayEntries.filter { it.kind == EntryKind.EXPENSE }.sumOf { it.amountCents }
            // Only the first groups are on the screen when the list opens.
            Column(Modifier.fillMaxWidth().risingItem(shown, minOf(index, 6), 7)) {
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), Arrangement.SpaceBetween) {
                    SmallText(dayTitle(date, today))
                    if (daySpent > 0) SmallText(Money(daySpent).format())
                }
                HorizontalDivider(color = chartColors.grid)
                dayEntries.forEach { entry -> EntryRow(entry, names[entry.createdBy]) { onOpen(entry) } }
                transfersByDate[date].orEmpty().forEach { transfer ->
                    TransferRow(transfer, names[transfer.createdBy]) { onOpenTransfer(transfer) }
                }
            }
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
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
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
