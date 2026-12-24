package gastos.web

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseInOutCubic
import androidx.compose.animation.core.EaseOutQuart
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong

/** False when the person asked the device for less motion. Everything then shows up in its final state. */
val LocalMotion = staticCompositionLocalOf { true }

/** Goes from 0 to 1 once, when the content enters the screen. Read it while drawing, so nothing else is redone. */
@Composable
fun entrance(durationMillis: Int = 1000, easing: Easing = LinearEasing): State<Float> {
    val moves = LocalMotion.current
    val progress = remember { Animatable(if (moves) 0f else 1f) }
    LaunchedEffect(Unit) { progress.animateTo(1f, tween(durationMillis, easing = easing)) }
    return progress.asState()
}

/** For lines that draw themselves from left to right. */
@Composable
fun drawingEntrance(): State<Float> = entrance(1100, EaseInOutCubic)

/** The share of a linear entrance that belongs to one item of a sequence, already slowing down at the end. */
fun Float.forItem(index: Int, count: Int): Float {
    val start = if (count > 1) ITEMS_SPREAD * index / (count - 1) else 0f
    return EaseOutQuart.transform(((this - start) / (1f - ITEMS_SPREAD)).coerceIn(0f, 1f))
}

fun Modifier.risingItem(progress: State<Float>, index: Int, count: Int): Modifier = graphicsLayer {
    val part = progress.value.forItem(index, count)
    alpha = part
    translationY = (1f - part) * 16.dp.toPx()
}

/** The amount to show now, on its way to [target]. It starts from zero. */
@Composable
fun rollingCents(target: Long): Long {
    val moves = LocalMotion.current
    val progress = remember { Animatable(1f) }
    var from by remember { mutableStateOf(if (moves) 0L else target) }
    var to by remember { mutableStateOf(from) }
    fun shown() = from + ((to - from) * progress.value.toDouble()).roundToLong()
    LaunchedEffect(target) {
        from = if (moves) shown() else target
        to = target
        progress.snapTo(0f)
        progress.animateTo(1f, tween(900, easing = EaseOutQuart))
    }
    return shown()
}

private const val ITEMS_SPREAD = 0.5f
