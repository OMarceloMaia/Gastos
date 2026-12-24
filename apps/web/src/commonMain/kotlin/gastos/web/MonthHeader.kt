package gastos.web

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import gastos.contracts.Space
import gastos.model.Month

@Composable
fun MonthHeader(
    spaces: List<Space>,
    space: Space?,
    onSpace: (Space) -> Unit,
    /** Null on the tabs that do not depend on a month. */
    month: Month?,
    currentMonth: Month,
    onMonth: (Month) -> Unit,
    onSettings: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            if (space != null) {
                Segments(spaces, space, { it.name }, onSpace, Modifier.width((74 * spaces.size + 8).dp))
            } else {
                Box(Modifier)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (month != null) {
                    ArrowButton("Mês anterior", pointsLeft = true) { onMonth(month.previous()) }
                    Text("${month.shortName} ${month.year}", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    ArrowButton("Próximo mês", pointsLeft = false) { onMonth(month.next()) }
                }
                SettingsButton(onSettings)
            }
        }
        val time = if (LocalMotion.current) 250 else 0
        AnimatedVisibility(
            month != null && month != currentMonth,
            Modifier.align(Alignment.End),
            enter = expandVertically(tween(time)) + fadeIn(tween(time)),
            exit = shrinkVertically(tween(time)) + fadeOut(tween(time)),
        ) {
            Text(
                "Voltar para ${currentMonth.name}",
                Modifier.padding(top = 10.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(role = Role.Button) { onMonth(currentMonth) }.padding(horizontal = 16.dp, vertical = 10.dp),
                maxLines = 1,
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

@Composable
private fun ArrowButton(description: String, pointsLeft: Boolean, onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    IconButton(onClick, Modifier.size(40.dp).semantics { contentDescription = description }) {
        Canvas(Modifier.size(18.dp)) {
            val near = size.width * if (pointsLeft) 0.62f else 0.38f
            val tip = Offset(size.width * if (pointsLeft) 0.32f else 0.68f, size.height / 2)
            drawLine(color, Offset(near, size.height * 0.2f), tip, 2.dp.toPx(), StrokeCap.Round)
            drawLine(color, tip, Offset(near, size.height * 0.8f), 2.dp.toPx(), StrokeCap.Round)
        }
    }
}

/** Two sliders. */
@Composable
private fun SettingsButton(onClick: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    val background = MaterialTheme.colorScheme.background
    IconButton(onClick, Modifier.size(40.dp).semantics { contentDescription = "Ajustes" }) {
        Canvas(Modifier.size(20.dp)) {
            listOf(0.3f to 0.68f, 0.7f to 0.32f).forEach { (line, knob) ->
                val y = size.height * line
                drawLine(color, Offset(size.width * 0.1f, y), Offset(size.width * 0.9f, y), 2.dp.toPx(), StrokeCap.Round)
                drawCircle(color, 3.5.dp.toPx(), Offset(size.width * knob, y))
                drawCircle(background, 1.5.dp.toPx(), Offset(size.width * knob, y))
            }
        }
    }
}
