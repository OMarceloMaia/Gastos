package gastos.web

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gastos.contracts.AccountBalance
import gastos.contracts.CategorySummary
import gastos.contracts.EntryKind
import gastos.contracts.ForecastView
import gastos.contracts.SummaryView
import gastos.model.CalendarDate
import gastos.model.Money
import gastos.model.Month
import kotlin.math.abs
import kotlin.math.roundToInt

/** Compares the categories that have a limit with it. The others stay out, so they never look like overspending. */
private class BudgetStatus(summary: SummaryView, month: Month, today: CalendarDate) {
    private val limited = summary.categories.filter { it.limitCents != null }
    val limitCents = limited.sumOf { it.limitCents ?: 0L }
    val spentCents = limited.sumOf { it.amountCents }
    val outsideCents = summary.categories.filter { it.limitCents == null }.sumOf { it.amountCents }
    val hasUnpaidCard = limited.any { it.unpaidCardCents > 0 }
    val exists = limited.isNotEmpty()
    val leftCents = limitCents - spentCents

    /** How far the month is, from 0 to 1. Null when it is not the current one. */
    val monthPart: Float? = if (month == today.month) today.day.toFloat() / month.length else null

    /** What can still be spent on each day until the month ends, counting today. Null when the month is over. */
    val perDayCents: Long? = when {
        month < today.month -> null
        else -> {
            val days = if (month == today.month) month.length - today.day + 1 else month.length
            (leftCents - limited.sumOf { it.pendingCents }).coerceAtLeast(0) / days
        }
    }
}

@Composable
fun SummaryPanel(
    summary: SummaryView,
    /** Always from today on, whatever the month is. */
    forecast: ForecastView,
    balances: List<AccountBalance>,
    month: Month,
    today: CalendarDate,
    isWide: Boolean,
    onAccounts: () -> Unit,
    onBudget: () -> Unit,
) {
    val budget = BudgetStatus(summary, month, today)
    TwoColumns(
        isWide,
        first = {
            if (!LocalViewer.current.isShared) BalanceStrip(summary, forecast, balances, month, today, onAccounts)
            BigNumber("Gastos em ${month.name}", summary.expenseCents)
            if (budget.exists) {
                BudgetMeter(budget)
            } else {
                LinkText("Definir um limite por mês", onBudget)
            }
            Figures(summary, budget)
        },
        second = { SpendingChart(summary, month, today, budget.limitCents.takeIf { budget.exists && budget.outsideCents == 0L }) },
    )
}

/** What the accounts have when the month starts and when it ends, or today in the current one. */
@Composable
private fun BalanceStrip(
    summary: SummaryView,
    forecast: ForecastView,
    balances: List<AccountBalance>,
    month: Month,
    today: CalendarDate,
    onAccounts: () -> Unit,
) {
    val balance = summary.balance
    val isCurrent = month == today.month
    // Before the first entry there is nothing to say.
    if (balance == null && !isCurrent) return
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClickLabel = "Ver contas", role = Role.Button, onClick = onAccounts).padding(16.dp, 14.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        if (balance == null) {
            Text("Toque para informar o saldo das contas", style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        val (start, end) = when {
            isCurrent -> "Saldo atual" to "No fim do mês"
            month < today.month -> "Começou com" to "Terminou com"
            else -> "Começa com" to "Termina com"
        }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
            Figure(start, balance.startCents, Modifier.weight(1f))
            Figure(end, balance.endCents, Modifier.weight(1f))
        }
        val missing = balances.count { it.balanceCents == null && !it.archived }
        if (missing > 0) SmallText("Falta o saldo de $missing ${if (missing == 1) "conta" else "contas"}")
        if (summary.incomeCents > 0 && summary.pendingIncomeCents > 0) {
            SmallText("Inclui ${Money(summary.pendingIncomeCents).format()} que você ainda vai receber")
        }
        val late = if (isCurrent) forecast.lateCents(month) else 0L
        if (late > 0) SmallText("Com ${Money(late).format()} em atraso de outros meses")
    }
}

/** What is late since the months before, which the figures of the current one do not show. */
private fun ForecastView.lateCents(month: Month): Long {
    val first = month.day(1).iso
    return pending.filter { it.entry.date < first }
        .sumOf { if (it.entry.kind == EntryKind.INCOME) -it.entry.amountCents else it.entry.amountCents } +
        statements.filter { it.dueDate < first }.sumOf { it.totalCents - it.paidCents }
}

@Composable
private fun BudgetMeter(budget: BudgetStatus) {
    val part = budget.spentCents.toFloat() / budget.limitCents
    val limit = "R$ ${Money(budget.limitCents).formatWhole()}"
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        Meter(part, height = 10.dp, mark = budget.monthPart)
        val usage = if (budget.leftCents < 0) {
            "Passou R$ ${Money(-budget.leftCents).formatWhole()} do limite de $limit."
        } else {
            "${if (budget.hasUnpaidCard) "Com a fatura, você" else "Você"} usou ${(part * 100).roundToInt()}% do limite de $limit."
        }
        val pace = budget.monthPart?.let { " O mês está em ${(it * 100).roundToInt()}%." }.orEmpty()
        val outside = if (budget.outsideCents > 0) " Mais R$ ${Money(budget.outsideCents).formatWhole()} sem limite." else ""
        Text(usage + pace + outside, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Figures(summary: SummaryView, budget: BudgetStatus) {
    val isShared = LocalViewer.current.isShared
    val figures = buildList {
        if (budget.exists) {
            add(budget.perDayCents?.let { "Livre por dia" to it } ?: ((if (budget.leftCents < 0) "Passou" else "Sobrou") to abs(budget.leftCents)))
        }
        if (!isShared) {
            // The balance strip already counts what did not come in yet, so it has to show up here too.
            val onlyExpected = summary.incomeCents == 0L && summary.pendingIncomeCents > 0
            add(if (onlyExpected) "A receber" to summary.pendingIncomeCents else "Receitas" to summary.incomeCents)
        }
        add("Contas a pagar" to summary.pendingExpenseCents)
        if (isShared) add("Total do mês" to summary.expenseCents + summary.pendingExpenseCents)
    }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
        figures.forEach { (label, cents) -> Figure(label, cents, Modifier.weight(1f)) }
    }
}

@Composable
private fun SpendingChart(summary: SummaryView, month: Month, today: CalendarDate, limitCents: Long?) {
    val current = summary.dailyCents.accumulated()
    val previous = summary.previousDailyCents.accumulated()
    if (summary.expenseCents == 0L && previous.last() == 0L) {
        Text("Nenhum gasto neste mês ainda.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val lastSpending = summary.dailyCents.indexOfLast { it != 0L } + 1
    // The line stops where the month is, unless something was already recorded with a later date.
    val lastDay = when {
        month < today.month -> month.length
        month == today.month -> maxOf(today.day, lastSpending)
        else -> maxOf(1, lastSpending)
    }
    val days = maxOf(current.size, previous.size)
    fun List<Long>.points() = mapIndexed { index, cents -> ChartPoint(index / (days - 1f), cents) }

    var pointed by remember { mutableStateOf<Int?>(null) }
    val previousName = month.previous().name
    val day = pointed?.coerceIn(1, lastDay)
    val shown = day ?: lastDay
    val before = previous[minOf(shown, previous.size) - 1]
    val difference = current[lastDay - 1] - previous[minOf(lastDay, previous.size) - 1]
    val amount = "R$ ${Money(abs(difference)).formatWhole()}"

    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
        LineChart(
            lines = listOf(
                ChartLine(previous.points(), chartColors.comparison),
                ChartLine(current.take(lastDay).points(), chartColors.line, filled = true),
            ),
            labels = listOf(1, 10, 20, days).map { (it - 1) / (days - 1f) to it.toString() },
            marker = ChartPoint((shown - 1) / (days - 1f), current[shown - 1]),
            description = "Gasto acumulado por dia. ${month.name}: ${Money(current[lastDay - 1]).format()} até o dia $lastDay. " +
                "$previousName: ${Money(previous.last()).format()} no mês inteiro.",
            limitCents = limitCents,
        ) { position -> pointed = position?.let { (it * (days - 1)).roundToInt() + 1 } }
        Text(
            when {
                day != null -> "Dia $day: R$ ${Money(current[day - 1]).formatWhole()}. Em $previousName, R$ ${Money(before).formatWhole()}"
                previous.last() == 0L -> "Gasto acumulado até o dia $lastDay"
                difference == 0L -> "Igual a $previousName, a linha mais clara"
                else -> "$amount ${if (difference < 0) "abaixo" else "acima"} de $previousName, a linha mais clara"
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
fun SummaryBody(
    summary: SummaryView,
    month: Month,
    isWide: Boolean,
    onMonth: (Month) -> Unit,
    onCategory: (categoryId: String) -> Unit,
    onBudget: () -> Unit,
) {
    if (LocalViewer.current.isShared && summary.categories.isEmpty()) {
        Text("Aqui aparece todo gasto do espaço Pessoal que tiver a tag Casa, o seu e o de quem mora com você.")
        return
    }
    TwoColumns(
        isWide,
        first = { CategoriesSection(summary, month, onCategory, onBudget) },
        second = {
            FlowSection(summary)
            MonthsSection(summary, onMonth)
        },
    )
}

@Composable
private fun CategoriesSection(summary: SummaryView, month: Month, onCategory: (String) -> Unit, onBudget: () -> Unit) {
    if (summary.categories.isEmpty()) return
    val (limited, others) = summary.categories.partition { it.limitCents != null }
    val sorted = limited.sortedByDescending { it.amountCents.toDouble() / (it.limitCents ?: 1L) } + others
    val totalCents = summary.categories.sumOf { it.amountCents }
    val shown = entrance(1200)
    Section(
        if (limited.isEmpty()) "Por categoria" else "Quanto resta por categoria",
        action = { LinkText(if (limited.isEmpty()) "Definir limites" else "Ajustar", onBudget) },
    ) {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
            sorted.forEachIndexed { index, category ->
                CategoryRow(category, totalCents, Modifier.risingItem(shown, index, sorted.size)) {
                    onCategory(category.categoryId)
                }
            }
        }
        val unpaid = sorted.sumOf { it.unpaidCardCents }
        if (unpaid > 0 || summary.cardCents > 0) {
            Text(
                if (unpaid > 0) {
                    "Inclui ${Money(unpaid).format()} da fatura de ${month.name}, ainda em Contas a pagar."
                } else {
                    "Inclui ${Money(summary.cardCents).format()} da fatura de ${month.name}, já paga."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun CategoryRow(category: CategorySummary, totalCents: Long, modifier: Modifier, onClick: () -> Unit) {
    val limit = category.limitCents
    val left = if (limit == null) 0L else limit - category.amountCents
    val isOver = left < 0
    val part = category.amountCents.toFloat() / (limit ?: totalCents.coerceAtLeast(1))
    Column(modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 7.dp), Arrangement.spacedBy(7.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(category.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                SmallText(
                    if (limit != null) {
                        "${Money(category.amountCents).formatPlain()} de ${Money(limit).formatWhole()}"
                    } else {
                        "${(part * 100).roundToInt()}% do mês"
                    },
                )
            }
            Sparkline(category.monthsCents, isOver)
            Text(
                when {
                    limit == null -> Money(category.amountCents).formatPlain()
                    isOver -> "Passou ${Money(-left).formatWhole()}"
                    left < 50 -> "No limite"
                    else -> "Resta ${Money(left).formatWhole()}"
                },
                Modifier.width(108.dp),
                color = if (isOver) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                style = MaterialTheme.typography.titleSmall,
                textAlign = TextAlign.End,
            )
        }
        Meter(part, isOver = isOver)
    }
}

/** Where the income of the month went, or the spending when there was no income. */
@Composable
private fun FlowSection(summary: SummaryView) {
    val income = summary.incomeCents + summary.pendingIncomeCents
    val out = summary.expenseCents + summary.pendingExpenseCents
    // What waits for the payment of a statement is already in the bills to pay.
    val spent = summary.categories.map { Flow(it.name, it.amountCents - it.unpaidCardCents) }.filter { it.cents > 0 }.sortedByDescending { it.cents }
    if (spent.isEmpty()) return
    // Too many thin bands would be hard to read, so the smallest ones go together.
    val named = if (spent.size > MAX_FLOWS) spent.take(MAX_FLOWS - 1) else spent
    val rest = spent.drop(named.size).sumOf { it.cents }
    val flows = buildList {
        addAll(named)
        if (rest > 0) add(Flow("Outras", rest))
        if (summary.pendingExpenseCents > 0) add(Flow("Contas a pagar", summary.pendingExpenseCents))
        if (income > out) add(Flow("Sobra da renda", income - out, isMain = true))
    }
    Section(
        if (income >= out) "Para onde vai a renda" else "Para onde foi o dinheiro",
        when {
            income >= out -> "Cada faixa é uma parte dos R$ ${Money(income).formatWhole()} do mês"
            income > 0 -> "Os gastos passam R$ ${Money(out - income).formatWhole()} do que entra no mês"
            else -> "Cada faixa é uma parte dos gastos do mês"
        },
    ) {
        FlowChart(flows, flows.joinToString { "${it.name}, ${Money(it.cents).format()}" })
    }
}

private const val MAX_FLOWS = 6

@Composable
private fun MonthsSection(summary: SummaryView, onMonth: (Month) -> Unit) {
    val before = summary.months.dropLast(1).filter { it.amountCents > 0 }
    if (before.isEmpty()) return
    val average = before.sumOf { it.amountCents } / before.size
    Section("Últimos seis meses", "A linha é a média dos meses anteriores: R$ ${Money(average).formatWhole()}") {
        ColumnChart(
            summary.months.mapNotNull { total ->
                val month = Month.parse(total.month) ?: return@mapNotNull null
                val isShown = total.month == summary.month
                ChartColumn(month.shortName, total.amountCents, isShown, if (isShown) null else ({ onMonth(month) }))
            },
            averageCents = average,
        )
    }
}

private fun List<Long>.accumulated(): List<Long> {
    var total = 0L
    return map { cents ->
        total += cents
        total
    }
}
