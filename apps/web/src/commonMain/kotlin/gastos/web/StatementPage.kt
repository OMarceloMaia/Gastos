package gastos.web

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
import androidx.compose.ui.unit.dp
import gastos.contracts.Account
import gastos.contracts.AccountBalance
import gastos.contracts.Entry
import gastos.contracts.EntryKind
import gastos.contracts.LedgerOptions
import gastos.contracts.PendingEntry
import gastos.contracts.StatementSummary
import gastos.contracts.StatementView
import gastos.contracts.Transfer
import gastos.contracts.TransferInput
import gastos.model.CalendarDate
import gastos.model.Money
import gastos.model.Month
import kotlinx.coroutines.CancellationException

/** One statement: what is on it and what was paid. A new [version] loads it again. */
@Composable
fun StatementPage(
    api: Api,
    today: CalendarDate,
    spaceId: String,
    cardId: String,
    month: Month,
    version: Int,
    onMonth: (Month) -> Unit,
    onOpenEntry: (Entry) -> Unit,
    onOpenExpected: (PendingEntry) -> Unit,
    onPayment: (StatementPayment) -> Unit,
    onBack: () -> Unit,
    onSessionEnded: () -> Unit,
) {
    var loaded by remember { mutableStateOf<StatementView?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(listOf(month, version)) {
        try {
            error = null
            loaded = api.statement(spaceId, cardId, month)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (e is ApiException && e.sessionEnded) onSessionEnded() else error = e.message ?: "Sem resposta"
        }
    }
    val view = loaded?.takeIf { it.summary.month == month.iso }

    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Title("Fatura ${loaded?.summary?.cardName.orEmpty()}")
        TextButton(onClick = onBack) { Text("Voltar") }
    }
    MonthPicker(month, onMonth)
    ErrorText(error)
    if (view == null) {
        if (error == null) CircularProgressIndicator()
        return
    }

    val summary = view.summary
    val (status, isLate) = summary.status(today)
    Text(Money(summary.totalCents).format(), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.SemiBold)
    Text(status, color = if (isLate) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
    if (summary.paidCents > 0L) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(32.dp)) {
            Total("Já pago", summary.paidCents)
            Total("Falta", summary.remainingCents.coerceAtLeast(0))
        }
    }
    if (summary.remainingCents > 0L) {
        Button(onClick = { onPayment(StatementPayment.of(summary)) }) { Text("Paguei a fatura") }
    }

    Text("Compras", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
    if (view.items.isEmpty()) Text("Nenhuma compra lançada nesta fatura.")
    Column(Modifier.fillMaxWidth()) {
        view.items.forEach { item ->
            val entry = item.entry
            LedgerRow(
                title = entry.description.ifEmpty { entry.categoryName },
                details = listOfNotNull(
                    CalendarDate.parse(entry.date)?.format(),
                    "parcela ${item.installment} de ${entry.installments}".takeIf { entry.installments > 1 },
                    entry.categoryName.takeIf { entry.description.isNotEmpty() },
                ),
                sharedWith = entry.sharedWith,
                amount = (if (entry.kind == EntryKind.INCOME) "-" else "") + Money(item.amountCents).format(),
                onClick = { onOpenEntry(entry) },
            )
            HorizontalDivider()
        }
    }

    if (view.expected.isNotEmpty()) {
        Text("Vai entrar sozinho", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
        Text(
            "Compras que se repetem neste cartão. O valor já está no total acima.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        Column(Modifier.fillMaxWidth()) {
            view.expected.forEach { pending ->
                LedgerRow(
                    title = pending.entry.description.ifEmpty { pending.categoryName },
                    details = listOfNotNull(
                        CalendarDate.parse(pending.entry.date)?.format(),
                        pending.categoryName.takeIf { pending.entry.description.isNotEmpty() },
                    ),
                    sharedWith = pending.entry.sharedWith,
                    amount = (if (pending.entry.kind == EntryKind.INCOME) "-" else "") + Money(pending.entry.amountCents).format(),
                    onClick = { onOpenExpected(pending) },
                )
                HorizontalDivider()
            }
        }
    }

    if (view.payments.isNotEmpty()) {
        Text("Pagamentos", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleMedium)
        Column(Modifier.fillMaxWidth()) {
            view.payments.forEach { payment ->
                LedgerRow(
                    title = "De ${payment.fromAccountName}",
                    details = listOfNotNull(CalendarDate.parse(payment.date)?.format()),
                    amount = Money(payment.amountCents).format(),
                    onClick = { StatementPayment.of(payment)?.let(onPayment) },
                )
                HorizontalDivider()
            }
        }
    }
}

/** A payment to make, or one already made when [transfer] is present. */
class StatementPayment private constructor(
    val cardId: String,
    val cardName: String,
    val month: Month,
    val amountCents: Long,
    val transfer: Transfer?,
) {
    companion object {
        fun of(statement: StatementSummary) = StatementPayment(
            statement.cardId, statement.cardName, checkNotNull(Month.parse(statement.month)),
            // Someone paying ahead only owes what was already bought.
            (statement.remainingCents - statement.expectedCents).takeIf { it > 0 } ?: statement.remainingCents, null,
        )

        /** Null when the transfer does not pay a statement. */
        fun of(transfer: Transfer): StatementPayment? = transfer.statementMonth?.let(Month::parse)?.let {
            StatementPayment(transfer.toAccountId, transfer.toAccountName, it, transfer.amountCents, transfer)
        }
    }
}

/** Pays a statement in full or in part, or edits a payment. */
@Composable
fun PaymentForm(
    api: Api,
    platform: Platform,
    spaceId: String,
    options: LedgerOptions,
    balances: List<AccountBalance>,
    payment: StatementPayment,
    onDone: () -> Unit,
    onUndoable: (message: String, undo: suspend () -> Unit) -> Unit,
    onSessionEnded: () -> Unit,
) {
    val transfer = payment.transfer
    // Kept across retries, so sending again after a lost connection does not pay twice.
    val id = remember { transfer?.id ?: newId() }
    val accounts = options.accounts.filter { it.card == null }
        .withItem(transfer?.let { Account(it.fromAccountId, it.fromAccountName) }) { it.id }
    var amount by remember { mutableStateOf(Money(payment.amountCents).format().removePrefix("R$ ")) }
    var date by remember {
        mutableStateOf((transfer?.let { CalendarDate.parse(it.date) } ?: platform.today()).format())
    }
    var fromId by remember { mutableStateOf(transfer?.fromAccountId ?: accounts.firstOrNull()?.id) }
    val runner = rememberActionRunner(onSessionEnded)

    val save: () -> Unit = {
        val money = Money.parse(amount)
        val day = CalendarDate.parseTyped(date)
        val from = fromId
        when {
            money == null || money <= Money.ZERO -> runner.error = "Informe um valor, como 25,90"
            from == null -> runner.error = "Escolha a conta de onde sai o dinheiro"
            day == null -> runner.error = "Informe a data no formato dia/mês/ano"
            else -> runner.run {
                val input = TransferInput(
                    money.cents, transfer?.description.orEmpty(), day.iso, from, payment.cardId, payment.month.iso,
                )
                api.saveTransfer(spaceId, id, input)
                if (transfer == null) {
                    onUndoable("Pagamento registrado") { api.deleteTransfer(spaceId, id) }
                } else {
                    onDone()
                }
            }
        }
    }

    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Title(if (transfer == null) "Paguei a fatura" else "Editar pagamento")
        TextButton(onClick = onDone) { Text("Cancelar") }
    }
    Text("${payment.cardName}, fatura de ${payment.month.label}", color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("O valor sai da conta escolhida, e as compras da fatura passam de Contas a pagar para Gastos.")
    Field("Valor em reais", amount, keyboard = KeyboardType.Decimal, onSubmit = save) { amount = it }
    Text("Sai de", style = MaterialTheme.typography.titleSmall)
    AccountChoices(accounts, fromId, balances) { fromId = it.id }
    Field("Data do pagamento", date, onSubmit = save) { date = it }
    RecentDays(platform.today(), date) { date = it }

    SubmitButton(if (transfer == null) "Paguei" else "Salvar", runner, onClick = save)
    if (transfer != null) {
        SecondaryAction("Apagar pagamento", runner) {
            api.deleteTransfer(spaceId, transfer.id)
            onUndoable("Pagamento apagado") { api.saveTransfer(spaceId, transfer.id, transfer.toInput()) }
        }
    }
}
