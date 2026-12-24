@file:OptIn(ExperimentalLayoutApi::class)

package gastos.web

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gastos.contracts.InstallmentPlan
import gastos.contracts.OutlookMonth
import gastos.contracts.OutlookView
import gastos.model.Money
import gastos.model.Month
import kotlin.math.abs

// The next twelve months, inside the Forecast tab.

private val OutlookMonth.date: Month get() = checkNotNull(Month.parse(month))

private fun OutlookView.leftIn(month: OutlookMonth): Long =
    month.incomeCents - month.fixedCents - month.installmentsCents - estimateCents

@Composable
fun OutlookPanel(outlook: OutlookView, selected: Int, onSelect: (Int) -> Unit) {
    val left = outlook.months.sumOf(outlook::leftIn)
    val hasIncome = outlook.months.any { it.incomeCents > 0 }
    BigNumber(if (left >= 0) "Deve sobrar em 12 meses" else "Deve faltar em 12 meses", abs(left))
    Text(
        if (hasIncome) {
            "O espaço entre a coluna e o traço é o que sobra no mês"
        } else {
            "Cadastre o salário como recorrente para ver quanto sobra"
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
    StackedMonths(
        outlook.months.map { month ->
            StackedMonth(
                name = month.date.shortName,
                incomeCents = month.incomeCents,
                partsCents = listOf(month.fixedCents, month.installmentsCents, outlook.estimateCents),
                description = "${month.date.label}, ${leftText(outlook.leftIn(month))}",
            )
        },
        selected, onSelect,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        LegendItem("Entra", chartColors.line, isLine = true)
        LegendItem("Contas fixas", chartColors.line)
        LegendItem("Parcelas", chartColors.second)
        LegendItem("Estimativa do resto", chartColors.third)
    }
}

private fun leftText(cents: Long) = (if (cents >= 0) "sobram " else "faltam ") + Money(abs(cents)).format()

@Composable
fun OutlookBody(outlook: OutlookView, selected: Int, isWide: Boolean, onAccounts: () -> Unit, onRecurring: () -> Unit) {
    TwoColumns(
        isWide,
        first = {
            MonthDetails(outlook, outlook.months[selected], onRecurring)
            BalanceByMonth(outlook, selected, onAccounts)
        },
        second = { InstallmentsSection(outlook) },
    )
}

/** Each part starts where the previous one ends, down to what is left. */
@Composable
private fun MonthDetails(outlook: OutlookView, month: OutlookMonth, onRecurring: () -> Unit) {
    val left = outlook.leftIn(month)
    val out = month.incomeCents - left
    val scale = maxOf(month.incomeCents, out, 1L).toFloat()
    val colors = chartColors
    Section(
        month.date.label.replaceFirstChar(Char::uppercase), "Toque num mês do gráfico para trocar",
        action = { LinkText("Recorrentes", onRecurring) },
    ) {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
            StepRow("Entra", month.incomeCents, 0f, month.incomeCents / scale, colors.comparisonColumn)
            StepRow("Contas fixas", month.fixedCents, 0f, month.fixedCents / scale, colors.line)
            StepRow("Parcelas", month.installmentsCents, month.fixedCents / scale, month.installmentsCents / scale, colors.second)
            StepRow(
                "Estimativa", outlook.estimateCents, (month.fixedCents + month.installmentsCents) / scale,
                outlook.estimateCents / scale, colors.third,
            )
            if (left >= 0) {
                StepRow("Sobra", left, out / scale, left / scale, MaterialTheme.colorScheme.onSurface, isTotal = true)
            } else {
                StepRow("Falta", -left, month.incomeCents / scale, -left / scale, MaterialTheme.colorScheme.error, isTotal = true)
            }
        }
        val source = when (outlook.estimateMonths) {
            0 -> "A estimativa usa os gastos avulsos deste mês até agora."
            1 -> "A estimativa usa os gastos avulsos do mês passado."
            else -> "A estimativa é a média dos gastos avulsos dos últimos ${outlook.estimateMonths} meses."
        }
        Text(source, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun StepRow(name: String, cents: Long, start: Float, length: Float, color: Color, isTotal: Boolean = false) {
    val from by animateFloatAsState(start, tween(500))
    val size by animateFloatAsState(length, tween(500))
    val weight = if (isTotal) FontWeight.SemiBold else FontWeight.Normal
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Text(name, Modifier.width(100.dp), fontWeight = weight, maxLines = 1)
        Canvas(Modifier.weight(1f).height(10.dp)) {
            val width = this.size.width * size
            drawRoundRect(color, Offset(this.size.width * from, 0f), Size(width, this.size.height), CornerRadius(minOf(3.dp.toPx(), width / 2)))
        }
        Text(
            Money(rollingCents(cents)).formatWhole(), Modifier.width(72.dp),
            fontWeight = weight, maxLines = 1, textAlign = TextAlign.End,
        )
    }
}

@Composable
private fun BalanceByMonth(outlook: OutlookView, selected: Int, onAccounts: () -> Unit) {
    val start = outlook.startCents
    if (start == null) {
        Section("Saldo no fim de cada mês", "Informe o saldo das contas para ver esta linha", action = { LinkText("Informar", onAccounts) }) {}
        return
    }
    val balances = outlook.months.runningFold(start) { balance, month -> balance + outlook.leftIn(month) }.drop(1)
    val points = balances.mapIndexed { index, cents -> ChartPoint(index / (balances.size - 1f), cents) }
    val balance = balances[selected]
    val month = outlook.months[selected].date
    Section(
        "Saldo no fim de cada mês", "${Money(balance).format()} no fim de ${month.label}",
        isAlert = balance < 0,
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
