package gastos.web

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gastos.contracts.EntryKind
import gastos.contracts.ForecastView
import gastos.contracts.PendingEntry
import gastos.contracts.SharedCard
import gastos.contracts.StatementSummary
import gastos.model.CalendarDate
import gastos.model.Money
import gastos.model.Month
import kotlin.math.abs
import kotlin.math.roundToInt

enum class ForecastSpan(val label: String, val days: Int?) {
    MONTH("30 dias", 30),
    QUARTER("90 dias", 90),
    YEAR("12 meses", null),
}

class ForecastActions(
    val onAccounts: () -> Unit,
    val onRecurring: () -> Unit,
    val onCards: () -> Unit,
    val onOpenPending: (PendingEntry) -> Unit,
    val onConfirm: (PendingEntry) -> Unit,
    val onOpenStatement: (StatementSummary) -> Unit,
    val onPayStatement: (StatementSummary) -> Unit,
)

/** Will the money be enough? It always starts today, whatever the chosen month is. */
@Composable
fun ForecastPanel(forecast: ForecastView, days: Int, today: CalendarDate, onAccounts: () -> Unit) {
    if (LocalViewer.current.isShared) {
        BigNumber(
            "A pagar nos próximos $days dias",
            forecast.pending.sumOf { it.entry.amountCents } + forecast.sharedCards.sumOf { it.unpaidCents },
        )
        Text(
            "Contas em aberto e o que vence nos cartões de cada um.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        return
    }
    val balance = forecast.balanceCents
    if (balance == null) {
        Text("Informe o saldo das contas para ver se o dinheiro vai dar.")
        LinkText("Informar saldo", onAccounts)
        return
    }
    val points = forecast.points.mapNotNull { point ->
        CalendarDate.parse(point.date)?.let { today.daysUntil(it) to point.balanceCents }
    }
    val lowest = points.minBy { it.second }
    val lowestDate = today + lowest.first
    var pointed by remember { mutableStateOf<Int?>(null) }
    val day = pointed?.coerceIn(0, days)
    val shown = if (day == null) lowest else day to points.last { it.first <= day }.second

    // Each change is a step, because the balance stays the same between them.
    val steps = buildList {
        points.forEachIndexed { index, (at, cents) ->
            if (index > 0) add(ChartPoint(at.toFloat() / days, points[index - 1].second))
            add(ChartPoint(at.toFloat() / days, cents))
        }
        add(ChartPoint(1f, points.last().second))
    }
    val end = today + days
    val middle = today + days / 2
    val low = Money(abs(lowest.second)).format()

    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        BigNumber("Nas contas hoje", balance, Modifier.weight(1f))
        LinkText("Ver contas", onAccounts)
    }
    Text(
        when {
            day != null -> "${(today + day).dayAndMonth}: ${Money(shown.second).format()}"
            lowest.second < 0 -> "Vai faltar $low em ${lowestDate.dayAndMonth}"
            lowest.first == 0 && lowest.second < balance -> "O menor saldo será $low hoje, contando o que está atrasado"
            lowest.first == 0 -> "Daqui em diante, o saldo não fica menor que o de hoje"
            else -> "O menor saldo será $low, em ${lowestDate.dayAndMonth}"
        },
        fontWeight = if (lowest.second < 0) FontWeight.SemiBold else null,
        style = MaterialTheme.typography.bodyMedium,
    )
    LineChart(
        lines = listOf(ChartLine(steps, chartColors.line, filled = true)),
        labels = listOf(
            0f to "hoje",
            (days / 2).toFloat() / days to "${middle.day} ${middle.month.shortName}",
            1f to "${end.day} ${end.month.shortName}",
        ),
        marker = ChartPoint(shown.first.toFloat() / days, shown.second),
        description = "Saldo previsto para $days dias. Menor saldo: ${Money(lowest.second).format()} em ${lowestDate.dayAndMonth}. " +
            "No fim: ${Money(points.last().second).format()}.",
    ) { position -> pointed = position?.let { (it * days).roundToInt() } }
}

@Composable
fun ForecastBody(
    forecast: ForecastView,
    /** Changes each time the data is loaded, even when it comes back the same. */
    version: Any,
    today: CalendarDate,
    isWide: Boolean,
    canConfirm: Boolean,
    actions: ForecastActions,
) {
    TwoColumns(
        isWide,
        first = { TimelineSection(forecast, version, today, canConfirm, actions) },
        second = { StatementsSection(forecast, actions.onCards) },
    )
}

@Composable
private fun TimelineSection(
    forecast: ForecastView,
    version: Any,
    today: CalendarDate,
    canConfirm: Boolean,
    actions: ForecastActions,
) {
    Section("O que vem pela frente", action = { LinkText("Recorrentes", actions.onRecurring) }) {
        if (forecast.pending.isEmpty() && forecast.statements.isEmpty() && forecast.sharedCards.isEmpty()) {
            Text("Nada previsto neste período.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Timeline(forecast.pending, forecast.statements, forecast.sharedCards, version, today, canConfirm, actions)
    }
}

/** What is still to be paid or received, the oldest first, with a button to confirm each one. */
@Composable
fun Timeline(
    pending: List<PendingEntry>,
    statements: List<StatementSummary>,
    sharedCards: List<SharedCard>,
    version: Any,
    today: CalendarDate,
    canConfirm: Boolean,
    actions: ForecastActions,
) {
    // Confirmed items close right away. New data takes them out, or brings them back when something failed.
    val closing = remember(version) { mutableStateListOf<PendingEntry>() }
    val shown = entrance(1100)
    val rows = (pending.map { it.entry.date to it } + statements.map { it.dueDate to it } + sharedCards.map { it.dueDate to it })
        .sortedBy { it.first }
    Column(Modifier.fillMaxWidth()) {
        rows.forEachIndexed { index, (_, item) ->
            key(if (item is PendingEntry) item.id + item.entry.date else item) {
                AnimatedVisibility(item !in closing, exit = shrinkVertically(tween(400, delayMillis = 120)) + fadeOut(tween(250))) {
                    Column(Modifier.risingItem(shown, index, rows.size)) {
                        when (item) {
                            is PendingEntry -> PendingRow(item, today, canConfirm, actions.onOpenPending) {
                                if (item.isEstimate) {
                                    // First, how much was it?
                                    actions.onOpenPending(item)
                                } else {
                                    closing += item
                                    actions.onConfirm(item)
                                }
                            }
                            is StatementSummary -> StatementTimelineRow(item, today, actions)
                            is SharedCard -> SharedCardRow(item, today)
                        }
                        HorizontalDivider(color = chartColors.grid)
                    }
                }
            }
        }
    }
}

@Composable
private fun PendingRow(
    pending: PendingEntry,
    today: CalendarDate,
    canConfirm: Boolean,
    onOpen: (PendingEntry) -> Unit,
    onConfirm: () -> Unit,
) {
    val due = CalendarDate.parse(pending.entry.date) ?: return
    val isIncome = pending.entry.kind == EntryKind.INCOME
    val viewer = LocalViewer.current
    val canOpen = viewer.canOpen(pending.spaceId)
    val place = pending.accountName.ifEmpty { viewer.name(pending.createdBy) }
    val isLate = due < today
    val details = listOf(
        "Atrasado".takeIf { isLate },
        if (pending.isEstimate) "valor previsto" else pending.categoryName.takeIf { pending.entry.description.isNotEmpty() && !isLate },
        place,
    ).filterNotNull().joinToString(", ").replaceFirstChar(Char::uppercase)
    TimelineRow(
        due = due,
        title = pending.entry.description.ifEmpty { pending.categoryName },
        details = details,
        isLate = isLate,
        isEstimate = pending.isEstimate,
        amount = (if (isIncome) "+" else "") + Money(pending.entry.amountCents).formatPlain(),
        // The shared space only shows the bills. Who pays them does it in the personal space, where the account is.
        action = if (viewer.isShared) null else if (isIncome) "Recebi" else "Paguei",
        canAct = canConfirm,
        sharedWith = pending.entry.sharedWith,
        onOpen = if (canOpen) ({ onOpen(pending) }) else null,
        onAct = onConfirm,
    )
}

@Composable
private fun SharedCardRow(card: SharedCard, today: CalendarDate) {
    val due = CalendarDate.parse(card.dueDate) ?: return
    val count = card.items.size + card.expected.size
    TimelineRow(
        due = due,
        title = card.title(LocalViewer.current),
        details = listOfNotNull("Atrasado".takeIf { due < today }, if (count == 1) "1 compra" else "$count compras").joinToString(", "),
        isLate = due < today,
        amount = Money(card.unpaidCents).formatPlain(),
        action = null,
        canAct = false,
        onOpen = null,
        onAct = {},
    )
}

fun SharedCard.title(viewer: Viewer): String = viewer.name(createdBy)?.let { "Cartão de $it" } ?: "No cartão"

@Composable
private fun StatementTimelineRow(statement: StatementSummary, today: CalendarDate, actions: ForecastActions) {
    val due = CalendarDate.parse(statement.dueDate) ?: return
    val (status, isLate) = statement.status(today)
    TimelineRow(
        due = due,
        title = "Fatura ${statement.cardName}",
        details = status,
        isLate = isLate,
        amount = Money(statement.remainingCents).formatPlain(),
        action = "Paguei",
        canAct = true,
        onOpen = { actions.onOpenStatement(statement) },
        onAct = { actions.onPayStatement(statement) },
    )
}

@Composable
private fun TimelineRow(
    due: CalendarDate,
    title: String,
    details: String,
    isLate: Boolean,
    amount: String,
    action: String?,
    canAct: Boolean,
    onOpen: (() -> Unit)?,
    onAct: () -> Unit,
    sharedWith: String? = null,
    isEstimate: Boolean = false,
) {
    val detailsColor = if (isLate) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).clickable(enabled = onOpen != null) { onOpen?.invoke() }.padding(vertical = 12.dp),
            Arrangement.spacedBy(12.dp),
            Alignment.CenterVertically,
        ) {
            Column(
                Modifier.width(48.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(due.day.toString(), style = MaterialTheme.typography.titleMedium)
                SmallText(due.month.shortName)
            }
            Column(Modifier.weight(1f)) {
                TaggedTitle(title, sharedWith)
                Text(
                    details,
                    color = detailsColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            // Lighter while it is only a plan.
            Text(
                amount,
                color = if (isEstimate) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                fontWeight = if (isEstimate) FontWeight.Normal else FontWeight.SemiBold,
            )
            if (action != null) LinkText(action, onAct, canAct)
        }
    }
}

@Composable
private fun StatementsSection(forecast: ForecastView, onCards: () -> Unit) {
    val months = forecast.upcomingStatements
    val total = months.sumOf { it.amountCents }
    val isShared = LocalViewer.current.isShared
    Section(
        title = if (isShared) "Próximos meses no cartão" else "Próximas faturas",
        subtitle = if (total > 0) "R$ ${Money(total).formatWhole()} já comprometidos no cartão" else "Nenhuma compra nas próximas faturas",
        action = { if (!isShared) LinkText("Cartões", onCards) },
    ) {
        if (total > 0) {
            ColumnChart(
                months.map { ChartColumn(Month.parse(it.month)?.shortName ?: it.month, it.amountCents, highlighted = it.amountCents > 0) },
            )
        }
    }
}
