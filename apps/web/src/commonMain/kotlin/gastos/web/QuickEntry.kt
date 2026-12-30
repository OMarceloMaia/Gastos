package gastos.web

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.EaseOutQuart
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import gastos.contracts.AccountBalance
import gastos.contracts.EntryInput
import gastos.contracts.EntryKind
import gastos.contracts.LedgerOptions
import gastos.contracts.Space
import gastos.model.CalendarDate
import gastos.model.Money

/** The most common entry, an expense made today, over the month and with only the essential. */
@Composable
fun QuickEntry(
    isOpen: Boolean,
    options: LedgerOptions,
    balances: List<AccountBalance>,
    home: Space?,
    /** Whether the tag starts on. */
    startsShared: Boolean,
    today: CalendarDate,
    isWide: Boolean,
    runner: ActionRunner,
    onSave: (id: String, input: EntryInput) -> Unit,
    onMore: (FormMode.NewEntry) -> Unit,
    onClose: () -> Unit,
) {
    val time = if (LocalMotion.current) 380 else 0
    AnimatedVisibility(isOpen, enter = fadeIn(tween(time)), exit = fadeOut(tween(time))) {
        Box(
            Modifier.fillMaxSize().background(Color(0x80060A1E))
                .clickable(remember { MutableInteractionSource() }, indication = null, onClick = onClose),
        )
    }
    AnimatedVisibility(
        isOpen,
        enter = slideInVertically(tween(time, easing = EaseOutQuart)) { it },
        exit = slideOutVertically(tween(time)) { it },
    ) {
        Box(Modifier.fillMaxSize(), Alignment.BottomCenter) {
            // On a phone it goes almost to the top, so the keyboard does not cover the choices.
            val height = if (isWide) Modifier.heightIn(max = 640.dp) else Modifier.fillMaxHeight(0.9f)
            Surface(
                // Takes the clicks, so they do not reach what is behind and close it.
                Modifier.widthIn(max = 480.dp).fillMaxWidth().then(height)
                    .clickable(remember { MutableInteractionSource() }, indication = null, onClick = {}),
                RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            ) { QuickEntryForm(options, balances, home, startsShared, today, runner, onSave, onMore, onClose) }
        }
    }
}

@Composable
private fun QuickEntryForm(
    options: LedgerOptions,
    balances: List<AccountBalance>,
    home: Space?,
    /** Whether the tag starts on. */
    startsShared: Boolean,
    today: CalendarDate,
    runner: ActionRunner,
    onSave: (id: String, input: EntryInput) -> Unit,
    onMore: (FormMode.NewEntry) -> Unit,
    onClose: () -> Unit,
) {
    // Kept across retries, so sending again after a lost connection does not create anything twice.
    val id = remember { newId() }
    var amount by remember { mutableStateOf("") }
    var categoryId by remember { mutableStateOf<String?>(null) }
    var description by remember { mutableStateOf("") }
    var accountId by remember { mutableStateOf(options.accounts.firstOrNull()?.id) }
    var isShared by remember { mutableStateOf(startsShared) }
    val categories = options.categories.filter { it.kind == EntryKind.EXPENSE }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runner.error = null
        focus.requestFocus()
    }

    val save: () -> Unit = {
        val money = Money.parse(amount)
        val category = categoryId
        val account = accountId
        when {
            money == null || money <= Money.ZERO -> runner.error = "Informe um valor, como 25,90"
            category == null -> runner.error = "Escolha uma categoria"
            account == null -> runner.error = "Escolha uma conta"
            else -> onSave(id, EntryInput(EntryKind.EXPENSE, money.cents, description, today.iso, account, category, sharedWith = home?.id.takeIf { isShared }))
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp, 16.dp, 20.dp, 28.dp),
        Arrangement.spacedBy(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text("Quanto você gastou?", color = MaterialTheme.colorScheme.onSurfaceVariant)
            LinkText("Fechar", onClose)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("R$", style = MaterialTheme.typography.displaySmall)
            BasicTextField(
                value = amount,
                onValueChange = { amount = it.filter { char -> char.isDigit() || char == ',' || char == '.' }.take(12) },
                modifier = Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = "Valor em reais" },
                textStyle = MaterialTheme.typography.displaySmall.copy(color = MaterialTheme.colorScheme.onSurface),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                singleLine = true,
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                decorationBox = { field ->
                    if (amount.isEmpty()) {
                        Text("0,00", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.displaySmall)
                    }
                    field()
                },
            )
        }
        Choices(categories, categories.find { it.id == categoryId }, { it.name }) { categoryId = it.id }
        Field("Descrição (opcional)", description, onSubmit = save) { description = it.take(120) }
        Text("Conta ou cartão", style = MaterialTheme.typography.titleSmall)
        AccountChoices(options.accounts, accountId, balances) { accountId = it.id }
        options.accounts.find { it.id == accountId }?.let { statementFor(it, today.iso) }?.let { statement ->
            Text(
                "Entra na fatura de ${statement.name}, que fica em Contas a pagar até você pagar.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (home != null) TagChoice(home, isShared) { isShared = it }
        ErrorText(runner.error)
        Button(enabled = !runner.running, onClick = save, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text("Lançar hoje")
        }
        LinkText("Outra data, parcelas, repetição ou receita", {
            onMore(
                FormMode.NewEntry(
                    amount = amount, description = description, categoryId = categoryId, accountId = accountId, isShared = isShared,
                ),
            )
        })
    }
}
