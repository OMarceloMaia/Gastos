package gastos.web

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gastos.contracts.BudgetCategory
import gastos.contracts.BudgetInput
import gastos.contracts.BudgetView
import gastos.contracts.CategoryLimit
import gastos.model.Money
import gastos.model.Month
import kotlin.math.roundToInt

/** Sets how much each category may take per month, from [month] on. */
@Composable
fun BudgetPage(
    api: Api,
    spaceName: String,
    spaceId: String,
    month: Month,
    onDone: () -> Unit,
    onSessionEnded: () -> Unit,
) {
    var budget by remember { mutableStateOf<BudgetView?>(null) }
    // What was typed for each category. Empty means no limit.
    val typed = remember { mutableStateMapOf<String, String>() }
    val loader = rememberActionRunner(onSessionEnded)
    val runner = rememberActionRunner(onSessionEnded)
    LaunchedEffect(Unit) {
        loader.run {
            val loaded = api.budget(spaceId, month)
            loaded.categories.forEach { typed[it.categoryId] = it.limitCents?.let(::typedAmount).orEmpty() }
            budget = loaded
        }
    }

    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Title("Orçamento")
        TextButton(onClick = onDone) { Text("Voltar") }
    }
    Text("Espaço: $spaceName", color = MaterialTheme.colorScheme.onSurfaceVariant)
    ErrorText(loader.error)
    val loaded = budget
    if (loaded == null) {
        if (loader.error == null) CircularProgressIndicator()
        return
    }

    val limits = loaded.categories.associate { it.categoryId to Money.parse(typed[it.categoryId].orEmpty()) }
    val total = limits.values.filterNotNull().sumOf { it.cents }
    val save: () -> Unit = {
        val wrong = loaded.categories.find { category ->
            typed[category.categoryId].orEmpty().isNotBlank() && (limits[category.categoryId]?.cents ?: -1) < 0
        }
        if (wrong != null) {
            runner.error = "Confira o limite de ${wrong.name}. Use um valor como 350 ou 350,00"
        } else {
            runner.run {
                val input = limits.mapNotNull { (id, limit) -> limit?.takeIf { it > Money.ZERO }?.let { CategoryLimit(id, it.cents) } }
                api.saveBudget(spaceId, month, BudgetInput(input))
                onDone()
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(10.dp)) {
        BigNumber("Limite por mês, somando as categorias", total)
        if (loaded.incomeCents > 0) {
            val part = total.toFloat() / loaded.incomeCents
            Meter(part, height = 8.dp, isOver = part > 1f)
            val left = loaded.incomeCents - total
            Text(
                "${(part * 100).roundToInt()}% da receita de R$ ${Money(loaded.incomeCents).formatWhole()}. " +
                    if (left >= 0) "Sobram R$ ${Money(left).formatWhole()} para guardar." else "Faltam R$ ${Money(-left).formatWhole()}.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }

    val hasHistory = loaded.categories.any { category -> category.previousCents.any { it > 0 } }
    Section(
        "Categorias",
        if (hasHistory) "As colunas são os três meses anteriores e a linha é o limite" else "Deixe em branco o que não tiver limite",
        action = {
            if (hasHistory) {
                LinkText("Usar as médias", onClick = {
                    loaded.categories.forEach { typed[it.categoryId] = it.average().takeIf { cents -> cents > 0 }?.let(::typedAmount).orEmpty() }
                })
            }
        },
    ) {
        Column(Modifier.fillMaxWidth()) {
            loaded.categories.forEach { category ->
                LimitRow(category, limits[category.categoryId]?.cents, typed[category.categoryId].orEmpty(), hasHistory) {
                    typed[category.categoryId] = it
                }
                HorizontalDivider(color = chartColors.grid)
            }
        }
    }
    Text(
        "Vale para ${month.label} e para os meses seguintes. Os meses anteriores guardam o limite que tinham.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium,
    )
    SubmitButton("Salvar orçamento", runner, onClick = save)
}

@Composable
private fun LimitRow(category: BudgetCategory, limitCents: Long?, typed: String, showsHistory: Boolean, onChange: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(category.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            if (showsHistory) {
                val average = category.average()
                SmallText(if (average > 0) "média ${Money(average).formatWhole()}" else "sem gastos")
            }
        }
        if (showsHistory) HistoryColumns(category.previousCents, limitCents)
        OutlinedTextField(
            value = typed,
            onValueChange = { onChange(it.take(12)) },
            placeholder = { Text("sem limite", maxLines = 1, style = MaterialTheme.typography.bodyMedium) },
            textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = TextAlign.End),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Next),
            modifier = Modifier.width(116.dp).semantics { contentDescription = "Limite de ${category.name}" },
        )
    }
}

@Composable
private fun HistoryColumns(months: List<Long>, limitCents: Long?) {
    val colors = chartColors
    val highest = maxOf(months.max(), limitCents ?: 0L, 1L).toFloat()
    Canvas(Modifier.size(52.dp, 32.dp)) {
        val width = 12.dp.toPx()
        val space = size.height - 4.dp.toPx()
        months.forEachIndexed { index, cents ->
            val height = space * cents / highest
            val start = Offset(index * (width + 6.dp.toPx()), size.height - height)
            drawRoundRect(colors.comparisonColumn, start, Size(width, height), CornerRadius(2.dp.toPx()))
        }
        if (limitCents != null && limitCents > 0) {
            val y = size.height - space * limitCents / highest
            drawLine(colors.line, Offset(0f, y), Offset(size.width, y), 1.5.dp.toPx())
        }
    }
}

/** Rounded to the nearest real, because nobody plans in cents. Months before the first record would only lower it. */
private fun BudgetCategory.average(): Long {
    val used = previousCents.dropWhile { it == 0L }
    return if (used.isEmpty()) 0L else (used.sum() / used.size + 50) / 100 * 100
}

private fun typedAmount(cents: Long): String =
    if (cents % 100 == 0L) Money(cents).formatWhole() else Money(cents).formatPlain()
