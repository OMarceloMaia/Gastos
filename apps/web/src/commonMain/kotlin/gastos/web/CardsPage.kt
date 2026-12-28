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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import gastos.contracts.Account
import gastos.contracts.AccountInput
import gastos.contracts.CardDays
import gastos.contracts.CardOverview
import gastos.contracts.StatementSummary
import gastos.model.CalendarDate
import gastos.model.Money
import gastos.model.Month

val StatementSummary.remainingCents: Long get() = totalCents - paidCents

/** The cards of a space, each with its next statements. A new [version] loads them again. */
@Composable
fun CardsPage(
    api: Api,
    platform: Platform,
    spaceName: String,
    spaceId: String,
    version: Int,
    onChanged: () -> Unit,
    onOpen: (cardId: String, month: Month) -> Unit,
    onBack: () -> Unit,
    onSessionEnded: () -> Unit,
) {
    var cards by remember { mutableStateOf<List<CardOverview>?>(null) }
    // The id of the card being edited. An id that is not in the list is a new card.
    var editing by remember { mutableStateOf<String?>(null) }
    val loader = rememberActionRunner(onSessionEnded)
    val runner = rememberActionRunner(onSessionEnded)
    val today = platform.today()
    LaunchedEffect(version) { loader.run { cards = api.cards(spaceId, today.month) } }

    val save = { id: String, input: AccountInput ->
        runner.run {
            api.saveAccount(spaceId, id, input)
            editing = null
            onChanged()
        }
    }

    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Title("Cartões")
        TextButton(onClick = onBack) { Text("Voltar") }
    }
    Text("Espaço: $spaceName", color = MaterialTheme.colorScheme.onSurfaceVariant)
    ErrorText(loader.error)

    val loaded = cards
    if (loaded == null) {
        if (loader.error == null) CircularProgressIndicator()
        return
    }
    if (editing != null && loaded.none { it.card.id == editing }) {
        CardEditor(null, runner, onSave = { input -> editing?.let { save(it, input) } }, onCancel = { editing = null })
    } else {
        Button(onClick = { runner.error = null; editing = newId() }) { Text("Novo cartão") }
    }
    if (loaded.isEmpty() && editing == null) {
        Text("Nenhum cartão ainda. Para começar, você precisa do dia em que a fatura fecha e do dia em que vence.")
    }

    loaded.forEach { (card, statements) ->
        HorizontalDivider(Modifier.padding(top = 12.dp))
        if (editing == card.id) {
            CardEditor(card, runner, onSave = { save(card.id, it) }, onCancel = { editing = null })
        } else {
            CardHeader(
                card = card,
                enabled = !runner.running,
                onEdit = { runner.error = null; editing = card.id },
                onArchive = {
                    runner.run {
                        api.archiveAccount(spaceId, card.id)
                        onChanged()
                    }
                },
            )
        }
        if (statements.isEmpty()) {
            Text("Nenhuma compra nas próximas faturas.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.fillMaxWidth()) {
            statements.forEach { statement ->
                val month = Month.parse(statement.month) ?: return@forEach
                StatementRow(month.label, statement, today, onOpen = { onOpen(card.id, month) }, onPay = null)
                HorizontalDivider()
            }
        }
    }
    if (editing == null) ErrorText(runner.error)
}

/** The cards of a space without their statements, to add, change or archive. */
@Composable
fun CardSettings(cards: List<Account>, runner: ActionRunner, save: suspend (id: String, AccountInput) -> Unit, archive: suspend (id: String) -> Unit) {
    // The id of the card being edited. An id that is not in the list is a new card.
    var editing by remember { mutableStateOf<String?>(null) }
    val submit = { id: String, input: AccountInput ->
        runner.run {
            save(id, input)
            editing = null
        }
    }
    val edit = { id: String? ->
        runner.error = null
        editing = id
    }

    cards.forEach { card ->
        if (card.id == editing) {
            CardEditor(card, runner, onSave = { submit(card.id, it) }, onCancel = { edit(null) })
        } else {
            CardHeader(card, !runner.running, onEdit = { edit(card.id) }, onArchive = { runner.run { archive(card.id) } }, isListed = true)
        }
    }
    val new = editing?.takeIf { id -> cards.none { it.id == id } }
    if (new != null) {
        CardEditor(null, runner, onSave = { submit(new, it) }, onCancel = { edit(null) })
    } else {
        TextButton(enabled = !runner.running, onClick = { edit(newId()) }) { Text("Novo cartão") }
    }
    if (editing == null) ErrorText(runner.error)
}

@Composable
private fun CardHeader(card: Account, enabled: Boolean, onEdit: () -> Unit, onArchive: () -> Unit, isListed: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(card.name, style = if (isListed) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium)
            card.card?.let {
                Text(
                    "Fecha dia ${it.closingDay}, vence dia ${it.dueDay}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        TextButton(enabled = enabled, onClick = onEdit) { Text("Editar") }
        TextButton(enabled = enabled, onClick = onArchive) { Text("Arquivar") }
    }
}

@Composable
private fun CardEditor(card: Account?, runner: ActionRunner, onSave: (AccountInput) -> Unit, onCancel: () -> Unit) {
    var name by remember { mutableStateOf(card?.name.orEmpty()) }
    var closing by remember { mutableStateOf(card?.card?.closingDay?.toString().orEmpty()) }
    var due by remember { mutableStateOf(card?.card?.dueDay?.toString().orEmpty()) }
    val submit: () -> Unit = {
        val closingDay = closing.toIntOrNull()
        val dueDay = due.toIntOrNull()
        when {
            name.isBlank() -> runner.error = "Dê um nome ao cartão"
            closingDay == null || dueDay == null -> runner.error = "Informe os dias de fechamento e de vencimento"
            else -> onSave(AccountInput(name, CardDays(closingDay, dueDay)))
        }
    }

    Text(if (card == null) "Novo cartão" else "Editar cartão", style = MaterialTheme.typography.titleMedium)
    Field("Nome, como Nubank", name) { name = it.take(40) }
    Field("Dia em que a fatura fecha", closing, keyboard = KeyboardType.Number) { closing = it.filter(Char::isDigit).take(2) }
    Field("Dia em que a fatura vence", due, keyboard = KeyboardType.Number, onSubmit = submit) {
        due = it.filter(Char::isDigit).take(2)
    }
    if (card != null) {
        Text(
            "Mudar os dias vale para as próximas compras. As que já estão lançadas continuam na mesma fatura.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    ErrorText(runner.error)
    Row {
        TextButton(enabled = !runner.running, onClick = submit) { Text("Salvar") }
        TextButton(onClick = onCancel) { Text("Cancelar") }
    }
}

/** What a person needs to know about a statement today, and whether it deserves attention. */
fun StatementSummary.status(today: CalendarDate): Pair<String, Boolean> {
    val closing = CalendarDate.parse(closingDate) ?: return "" to false
    val due = CalendarDate.parse(dueDate) ?: return "" to false
    return when {
        remainingCents <= 0L && paidCents > 0L -> "Paga" to false
        remainingCents <= 0L -> "Nada a pagar" to false
        due < today -> "Venceu em ${due.format()}" to true
        closing > today -> "Aberta, fecha em ${closing.format()}" to false
        else -> "Fechada, vence em ${due.format()}" to false
    }
}

@Composable
fun StatementRow(
    title: String,
    statement: StatementSummary,
    today: CalendarDate,
    onOpen: () -> Unit,
    onPay: (() -> Unit)?,
) {
    val (status, isLate) = statement.status(today)
    val hasRemaining = statement.remainingCents > 0L
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable(onClick = onOpen).padding(vertical = 12.dp)) {
            Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (hasRemaining && statement.paidCents > 0L) "$status. Total ${Money(statement.totalCents).format()}" else status,
                color = if (isLate) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            Money(if (hasRemaining) statement.remainingCents else statement.totalCents).format(),
            fontWeight = FontWeight.Medium,
        )
        if (onPay != null && hasRemaining) TextButton(onClick = onPay) { Text("Paguei") }
    }
}
