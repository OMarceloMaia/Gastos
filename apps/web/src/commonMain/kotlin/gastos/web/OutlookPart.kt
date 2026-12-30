package gastos.web

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import gastos.contracts.InstallmentPlan
import gastos.contracts.OutlookMonth
import gastos.contracts.OutlookView
import gastos.model.Money
import gastos.model.Month

// The next twelve months, inside the Forecast tab.

private val OutlookMonth.date: Month get() = checkNotNull(Month.parse(month))

private val OutlookMonth.leftCents: Long get() = incomeCents - fixedCents - purchasesCents - estimateCents

/** The bills and what was already bought, with no estimate. */
private val OutlookMonth.knownCents: Long get() = fixedCents + purchasesCents

private val OutlookMonth.outCents: Long get() = knownCents + estimateCents

@Composable
fun OutlookPanel(outlook: OutlookView, selected: Int, isWide: Boolean, onSelect: (Int) -> Unit) {
    val month = outlook.months[selected]
    if (outlook.months.all { it.incomeCents == 0L && it.outCents == 0L }) {
        MonthNumber(outlook, month)
        Text("Contas recorrentes, parcelas e a média dos seus gastos aparecem aqui, mês a mês.")
    } else if (isWide) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(56.dp), Alignment.Bottom) {
            Column(Modifier.width(320.dp), Arrangement.spacedBy(20.dp)) {
                MonthNumber(outlook, month)
                MonthAmounts(outlook, month, columns = 1)
            }
            Box(Modifier.weight(1f)) { MonthsChart(outlook, selected, 300.dp, onSelect) }
        }
    } else {
        MonthNumber(outlook, month)
        MonthsChart(outlook, selected, 236.dp, onSelect)
        MonthAmounts(outlook, month, columns = 2)
    }
}

/** What is already known, and then what the month should reach. */
@Composable
private fun MonthNumber(outlook: OutlookView, month: OutlookMonth) {
    val name = if (month.date.year == outlook.months.first().date.year) month.date.name else month.date.label
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
        BigNumber("Gastos reais em $name", month.knownCents)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp)) {
            Figure("Com a estimativa", month.outCents, Modifier.weight(1f))
            Figure("12 meses com estimativa", outlook.months.sumOf { it.outCents }, Modifier.weight(1f))
        }
    }
}

@Composable
private fun MonthsChart(outlook: OutlookView, selected: Int, height: Dp, onSelect: (Int) -> Unit) = StackedMonths(
    outlook.months.map { month ->
        StackedMonth(
            name = month.date.shortName,
            incomeCents = month.incomeCents,
            partsCents = listOf(month.fixedCents, month.purchasesCents, month.estimateCents),
            description = "${month.date.label}, gastos reais de ${Money(month.knownCents).format()} e " +
                "${Money(month.outCents).format()} com a estimativa",
        )
    },
    selected, height, onSelect,
)

/** The legend of the chart, with the amounts of the chosen month. */
@Composable
private fun MonthAmounts(outlook: OutlookView, month: OutlookMonth, columns: Int) {
    val colors = chartColors
    val rows: List<@Composable RowScope.() -> Unit> = listOfNotNull(
        if (LocalViewer.current.isShared) null else ({ AmountRow("Entra", month.incomeCents, colors.line, isLine = true) }),
        { AmountRow("Contas fixas", month.fixedCents, colors.line) },
        { AmountRow("Já no cartão", month.purchasesCents, colors.second) },
        { AmountRow("Estimativa", month.estimateCents, colors.third) },
    )
    Column(Modifier.fillMaxWidth()) {
        rows.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp)) { row.forEach { it() } }
        }
    }
    Text(
        when (outlook.estimateMonths) {
            0 -> "A estimativa é o que falta para repetir os gastos avulsos deste mês."
            1 -> "A estimativa é o que falta para repetir os gastos avulsos do mês passado."
            else -> "A estimativa é o que falta para chegar à média de gastos avulsos dos últimos ${outlook.estimateMonths} meses."
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun RowScope.AmountRow(name: String, cents: Long, color: Color, isLine: Boolean = false) {
    Column(Modifier.weight(1f)) {
        HorizontalDivider(color = chartColors.track)
        Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            LegendItem(name, color, Modifier.weight(1f), isLine)
            Text(Money(rollingCents(cents)).formatWhole(), fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

@Composable
fun OutlookBody(outlook: OutlookView, selected: Int, isWide: Boolean, onAccounts: () -> Unit, onRecurring: () -> Unit) {
    if (LocalViewer.current.isShared) {
        InstallmentsSection(outlook)
        return
    }
    TwoColumns(
        isWide,
        first = { BalanceByMonth(outlook, selected, onAccounts, onRecurring) },
        second = { InstallmentsSection(outlook) },
    )
}

@Composable
private fun BalanceByMonth(outlook: OutlookView, selected: Int, onAccounts: () -> Unit, onRecurring: () -> Unit) {
    val start = outlook.startCents
    if (start == null) {
        Section(
            "Saldo no fim de cada mês, com a estimativa", "Informe o saldo das contas para ver esta linha",
            action = { LinkText("Recorrentes", onRecurring) },
        ) { LinkText("Informar saldo", onAccounts) }
        return
    }
    val balances = outlook.months.runningFold(start) { balance, month -> balance + month.leftCents }.drop(1)
    val points = balances.mapIndexed { index, cents -> ChartPoint(index / (balances.size - 1f), cents) }
    val balance = balances[selected]
    val month = outlook.months[selected].date
    Section(
        "Saldo no fim de cada mês, com a estimativa", "${Money(balance).format()} no fim de ${month.label}",
        isAlert = balance < 0,
        action = { LinkText("Recorrentes", onRecurring) },
    ) {
        LineChart(
            lines = listOf(ChartLine(points, chartColors.line, filled = true)),
            labels = listOf(0, 4, 8, 11).map { points[it].x to outlook.months[it].date.shortName },
            marker = points[selected],
            description = "Saldo previsto. ${Money(balances.first()).format()} no primeiro mês e ${Money(balances.last()).format()} no último.",
            showsAmounts = true,
        )
    }
}

@Composable
private fun InstallmentsSection(outlook: OutlookView) {
    val plans = outlook.installments
    if (plans.isEmpty()) {
        Section("Parcelas", "Nenhuma compra parcelada nas próximas faturas") {}
        return
    }
    val monthly = plans.sumOf { it.installmentCents }
    Section(
        "Quando cada parcela termina",
        if (plans.size == 1) {
            "Depois dela, sobram R$ ${Money(monthly).formatWhole()} a mais por mês"
        } else {
            "Depois de todas, sobram R$ ${Money(monthly).formatWhole()} a mais por mês"
        },
    ) {
        val shown = entrance(1100)
        val first = outlook.months.first().date
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) {
            plans.forEachIndexed { index, plan ->
                PlanRow(plan, first, outlook.months.size, Modifier.risingItem(shown, index, plans.size))
            }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
                listOf(0, 4, 8, 11).forEach { SmallText(outlook.months[it].date.shortName) }
            }
        }
    }
}

@Composable
private fun PlanRow(plan: InstallmentPlan, first: Month, months: Int, modifier: Modifier) {
    val last = checkNotNull(Month.parse(plan.lastMonth))
    val lastName = if (last.year == first.year) last.shortName else "${last.shortName} ${last.year}"
    Column(modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Text(
                plan.description, Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
            )
            SmallText("${plan.remaining}x de ${Money(plan.installmentCents).formatPlain()}, até $lastName")
        }
        Meter((first.monthsUntil(last) + 1f) / months, height = 12.dp)
    }
}
