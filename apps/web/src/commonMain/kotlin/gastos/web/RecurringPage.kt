package gastos.web

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gastos.contracts.EntryKind
import gastos.contracts.RecurringRule
import gastos.model.CalendarDate
import gastos.model.Money

/** Lists the active rules of a space. A new [version] loads them again. */
@Composable
fun RecurringPage(
    api: Api,
    spaceName: String,
    spaceId: String,
    version: Int,
    onOpen: (FormMode) -> Unit,
    onBack: () -> Unit,
    onSessionEnded: () -> Unit,
) {
    var rules by remember { mutableStateOf<List<RecurringRule>?>(null) }
    val runner = rememberActionRunner(onSessionEnded)
    LaunchedEffect(version) { runner.run { rules = api.recurringRules(spaceId) } }

    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Title("Recorrentes")
        TextButton(onClick = onBack) { Text("Voltar") }
    }
    Text(
        "Espaço: $spaceName. Cada item aparece em Previstos e só conta como gasto ou receita depois que você confirma. " +
            "No cartão não precisa confirmar: ele entra sozinho na fatura.",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Button(onClick = { onOpen(FormMode.NewRule) }) { Text("Nova recorrência") }
    ErrorText(runner.error)

    val loaded = rules
    when {
        loaded == null -> if (runner.error == null) CircularProgressIndicator()
        loaded.isEmpty() -> Text("Nenhuma recorrência ainda. Aluguel, internet e assinaturas são bons começos.")
        else -> Column(Modifier.fillMaxWidth()) {
            loaded.forEach { rule ->
                RuleRow(rule) { onOpen(FormMode.EditRule(rule)) }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun RuleRow(rule: RecurringRule, onClick: () -> Unit) {
    val first = CalendarDate.parse(rule.entry.date)
    val day = if (rule.intervalMonths == 12) first?.format()?.take(5) else first?.day?.toString()
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp),
        Arrangement.spacedBy(12.dp),
        Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            TaggedTitle(rule.entry.description.ifEmpty { rule.categoryName }, rule.entry.sharedWith)
            Text(
                "${intervalLabel(rule.intervalMonths)}, dia $day, ${rule.accountName}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val sign = if (rule.entry.kind == EntryKind.INCOME) "+" else ""
        Column(horizontalAlignment = Alignment.End) {
            Text(sign + Money(rule.entry.amountCents).format(), fontWeight = FontWeight.Medium)
            if (rule.varies && !rule.onCard) SmallText("previsto")
        }
    }
}
