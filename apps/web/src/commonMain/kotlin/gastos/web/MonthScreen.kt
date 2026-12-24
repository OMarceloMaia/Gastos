package gastos.web

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

enum class MonthTab(val label: String) {
    SUMMARY("Resumo"),
    FORECAST("Previstos"),
    ENTRIES("Lançamentos"),
}

/** The colored panel at the top of every tab. */
@Composable
fun Panel(header: @Composable () -> Unit, content: @Composable () -> Unit) {
    PanelTheme {
        Surface(Modifier.fillMaxWidth(), RoundedCornerShape(bottomStart = 32.dp, bottomEnd = 32.dp)) {
            Box(Modifier.fillMaxWidth(), Alignment.TopCenter) {
                Column(
                    Modifier.widthIn(max = CONTENT_WIDTH.dp).fillMaxWidth().padding(20.dp, 14.dp, 20.dp, 26.dp),
                    Arrangement.spacedBy(20.dp),
                ) {
                    header()
                    content()
                }
            }
        }
    }
}

const val CONTENT_WIDTH = 1160

/** Swaps what is on the screen, moving in the direction of the change. */
@Composable
fun <T> SlidingContent(target: T, key: (T) -> Any, order: (T) -> Int, content: @Composable (T) -> Unit) {
    val moves = LocalMotion.current
    AnimatedContent(
        target,
        Modifier.fillMaxWidth(),
        transitionSpec = {
            val direction = if (order(targetState) >= order(initialState)) 1 else -1
            if (moves) slide(direction) else EnterTransition.None togetherWith ExitTransition.None
        },
        contentKey = key,
    ) { content(it) }
}

private fun slide(direction: Int): ContentTransform {
    val enter = slideInHorizontally(tween(350)) { direction * it / 8 } + fadeIn(tween(300, delayMillis = 60))
    val exit = slideOutHorizontally(tween(250)) { -direction * it / 8 } + fadeOut(tween(160))
    return ContentTransform(enter, exit, sizeTransform = SizeTransform(clip = false) { _, _ -> tween(350) })
}

/** The tabs and the button for the most common action, close to the thumb. */
@Composable
fun BottomBar(tab: MonthTab, onTab: (MonthTab) -> Unit, onNewEntry: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier.padding(horizontal = 12.dp, vertical = 16.dp).widthIn(max = 420.dp).fillMaxWidth(),
        Arrangement.spacedBy(8.dp),
        Alignment.CenterVertically,
    ) {
        Segments(
            MonthTab.entries, tab, { it.label }, onTab,
            Modifier.weight(1f).shadow(14.dp, CircleShape),
            height = 60.dp,
            track = barColor,
            offColor = Color.White,
            onColor = Color(0xFF0B0E14),
            textStyle = MaterialTheme.typography.labelMedium,
        )
        val color = MaterialTheme.colorScheme.onPrimary
        Box(
            Modifier.size(60.dp).shadow(14.dp, CircleShape).clip(CircleShape).background(MaterialTheme.colorScheme.primary)
                .clickable(role = Role.Button, onClick = onNewEntry).semantics { contentDescription = "Novo lançamento" },
            Alignment.Center,
        ) {
            Canvas(Modifier.size(20.dp)) {
                val width = 2.5.dp.toPx()
                drawLine(color, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), width, StrokeCap.Round)
                drawLine(color, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), width, StrokeCap.Round)
            }
        }
    }
}
