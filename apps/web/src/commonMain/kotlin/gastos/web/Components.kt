@file:OptIn(ExperimentalLayoutApi::class)

package gastos.web

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import gastos.contracts.Account
import gastos.contracts.AccountBalance
import gastos.model.Money
import kotlin.math.roundToInt
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalUuidApi::class)
fun newId(): String = Uuid.random().toString()

@Composable
fun Title(text: String) = Text(text, style = MaterialTheme.typography.headlineSmall)

@Composable
fun ErrorText(message: String?) {
    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
fun Field(
    label: String,
    value: String,
    hidden: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text,
    onSubmit: (() -> Unit)? = null,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (hidden) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (hidden) KeyboardType.Password else keyboard,
            imeAction = if (onSubmit != null) ImeAction.Done else ImeAction.Next,
        ),
        keyboardActions = if (onSubmit != null) KeyboardActions(onDone = { onSubmit() }) else KeyboardActions.Default,
        modifier = Modifier.fillMaxWidth(),
    )
}

/** A titled part of a page. */
@Composable
fun Section(
    title: String,
    subtitle: String? = null,
    isAlert: Boolean = false,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = if (isAlert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleMedium,
                )
                if (subtitle != null) {
                    Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
            }
            action?.invoke()
        }
        content()
    }
}

/** Side by side on wide screens, one below the other on the rest. */
@Composable
fun TwoColumns(isWide: Boolean, first: @Composable ColumnScope.() -> Unit, second: @Composable ColumnScope.() -> Unit) {
    if (isWide) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(56.dp)) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(32.dp), content = first)
            Column(Modifier.weight(1f), Arrangement.spacedBy(32.dp), content = second)
        }
    } else {
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(28.dp)) {
            first()
            second()
        }
    }
}

/** The one number a page is about. It rolls to each new value. */
@Composable
fun BigNumber(label: String, cents: Long, modifier: Modifier = Modifier) {
    val text = Money(rollingCents(cents)).format()
    // The size follows the final value, so it does not change halfway.
    val style = if (Money(cents).format().length > 13) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall
    Column(modifier, Arrangement.spacedBy(2.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(text, style = style, maxLines = 1)
    }
}

/** A smaller number beside others. */
@Composable
fun Figure(label: String, cents: Long, modifier: Modifier = Modifier) {
    Column(modifier) {
        SmallText(label)
        Text(Money(rollingCents(cents)).formatPlain(), style = MaterialTheme.typography.titleLarge, maxLines = 1)
    }
}

/** A choice among a few short options. A light piece slides to the chosen one. */
@Composable
fun <T> Segments(
    options: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 44.dp,
    track: Color = MaterialTheme.colorScheme.surfaceVariant,
    offColor: Color = MaterialTheme.colorScheme.onSurface,
    onColor: Color = Color(0xFF0B2BA0),
    textStyle: TextStyle = MaterialTheme.typography.labelLarge,
) {
    val moves = LocalMotion.current
    val position by animateFloatAsState(
        options.indexOf(selected).coerceAtLeast(0).toFloat(),
        if (moves) spring(dampingRatio = 0.72f, stiffness = 380f) else snap(),
    )
    BoxWithConstraints(modifier.height(height).clip(CircleShape).background(track).padding(4.dp)) {
        val cell = maxWidth / options.size
        Box(
            Modifier.offset { IntOffset((cell.toPx() * position).roundToInt(), 0) }.width(cell).fillMaxHeight()
                .clip(CircleShape).background(Color.White),
        )
        Row(Modifier.fillMaxSize()) {
            options.forEach { option ->
                val isSelected = option == selected
                val color by animateColorAsState(if (isSelected) onColor else offColor, tween(250))
                Box(
                    Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                        .selectable(isSelected, role = Role.Tab, onClick = { onSelect(option) }),
                    Alignment.Center,
                ) { Text(label(option), color = color, maxLines = 1, style = textStyle) }
            }
        }
    }
}

/** An action that reads as text, aligned with what is around it. */
@Composable
fun LinkText(text: String, onClick: () -> Unit, enabled: Boolean = true) {
    Text(
        text,
        Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = enabled, onClick = onClick).padding(vertical = 10.dp),
        color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        fontWeight = FontWeight.Medium,
        style = MaterialTheme.typography.bodyMedium,
    )
}

/** A single choice among a few named options. */
@Composable
fun <T> Choices(options: List<T>, selected: T?, label: (T) -> String, onSelect: (T) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { option ->
            FilterChip(selected = option == selected, onClick = { onSelect(option) }, label = { Text(label(option)) })
        }
    }
}

/** A choice among accounts, with what each one has today. A card has no balance, and neither has an account nobody informed. */
@Composable
fun AccountChoices(accounts: List<Account>, selectedId: String?, balances: List<AccountBalance>, onSelect: (Account) -> Unit) {
    val cents = balances.associate { it.id to it.balanceCents }
    Choices(
        accounts, accounts.find { it.id == selectedId },
        { account -> cents[account.id]?.let { "${account.name} · ${Money(it).formatPlain()}" } ?: account.name },
        onSelect,
    )
}

/** Runs one action at a time and keeps its error message for the screen to show. */
class ActionRunner(private val scope: CoroutineScope, private val onSessionEnded: () -> Unit) {
    var running by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)

    fun run(action: suspend () -> Unit) {
        if (running) return
        running = true
        error = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e is ApiException && e.sessionEnded) onSessionEnded() else error = e.message ?: "Algo deu errado"
            } finally {
                running = false
            }
        }
    }
}

@Composable
fun rememberActionRunner(onSessionEnded: () -> Unit = {}): ActionRunner {
    val scope = rememberCoroutineScope()
    return remember { ActionRunner(scope, onSessionEnded) }
}

@Composable
fun SubmitButton(text: String, runner: ActionRunner, enabled: Boolean = true, onClick: () -> Unit) {
    Button(enabled = enabled && !runner.running, onClick = onClick) { Text(text) }
    ErrorText(runner.error)
}
