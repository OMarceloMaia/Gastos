package gastos.web

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.EaseOutQuart
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import gastos.model.Money

/** A place on a chart. [x] goes from 0, on the left, to 1, on the right. */
class ChartPoint(val x: Float, val cents: Long)

class ChartLine(val points: List<ChartPoint>, val color: Color, val filled: Boolean = false)

/**
 * Lines that draw themselves. The chart always includes zero.
 * [onPoint] receives where the pointer is, from 0 to 1, and null when it leaves.
 */
@Composable
fun LineChart(
    lines: List<ChartLine>,
    labels: List<Pair<Float, String>>,
    marker: ChartPoint?,
    description: String,
    /** A dashed line across the chart, such as a limit. */
    limitCents: Long? = null,
    showsAmounts: Boolean = false,
    onPoint: ((Float?) -> Unit)? = null,
) {
    val colors = chartColors
    val textColor = MaterialTheme.colorScheme.onSurfaceVariant
    val background = MaterialTheme.colorScheme.background
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.bodySmall
    val drawn = drawingEntrance()

    val amounts = lines.flatMap { line -> line.points.map { it.cents } } + listOfNotNull(limitCents, 0L)
    val low = amounts.min()
    val high = amounts.max().coerceAtLeast(low + 100)
    val ticks = if (showsAmounts) axisAmounts(low, high).map { it to measurer.measure(axisLabel(it), style) } else emptyList()
    val measuredLabels = labels.map { (x, text) -> x to measurer.measure(text, style) }
    val density = LocalDensity.current
    val left = ticks.maxOfOrNull { it.second.size.width }?.let { it + with(density) { 8.dp.toPx() } } ?: 0f
    val right = with(density) { 7.dp.toPx() }

    val markerX by animateFloatAsState(marker?.x ?: 0f, tween(180))
    val markerCents by animateFloatAsState((marker?.cents ?: 0L).toFloat(), tween(180))
    // The pointer loop outlives this call, so it always needs the latest one.
    val report by rememberUpdatedState(onPoint)
    val pointer = if (onPoint == null) Modifier else Modifier.pointerInput(left) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                val position = event.changes.firstOrNull()?.position ?: continue
                when (event.type) {
                    PointerEventType.Exit -> report?.invoke(null)
                    PointerEventType.Enter, PointerEventType.Move, PointerEventType.Press ->
                        report?.invoke(((position.x - left) / (size.width - left - right)).coerceIn(0f, 1f))
                }
            }
        }
    }

    Canvas(Modifier.fillMaxWidth().height(184.dp).semantics { contentDescription = description }.then(pointer)) {
        val top = 10.dp.toPx()
        val bottom = size.height - 24.dp.toPx()
        val width = size.width - left - right
        fun x(position: Float) = left + position * width
        fun y(cents: Float) = bottom - (cents - low) / (high - low) * (bottom - top)

        ticks.forEach { (cents, label) ->
            val line = y(cents.toFloat())
            drawLine(if (cents == 0L) colors.comparison else colors.grid, Offset(left, line), Offset(size.width, line), 1.dp.toPx())
            drawText(label, textColor, Offset(left - 8.dp.toPx() - label.size.width, line - label.size.height / 2f))
        }
        measuredLabels.forEach { (position, label) ->
            val start = maxOf(left, minOf(x(position) - label.size.width / 2f, size.width - label.size.width))
            drawText(label, textColor, Offset(start, size.height - label.size.height))
        }
        if (limitCents != null) {
            val dashes = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))
            val line = y(limitCents.toFloat())
            drawLine(textColor, Offset(left, line), Offset(size.width, line), 1.5.dp.toPx(), pathEffect = dashes)
        }

        clipRect(right = size.width * drawn.value) {
            lines.filter { it.points.isNotEmpty() }.forEach { line -> drawChartLine(line, ::x, { y(it.toFloat()) }) }
        }
        val appeared = ((drawn.value - 0.8f) / 0.2f).coerceIn(0f, 1f)
        if (marker != null && appeared > 0f) {
            val center = Offset(x(markerX), y(markerCents))
            drawCircle(background, 9.dp.toPx() * appeared, center)
            drawCircle(colors.line, 6.dp.toPx() * appeared, center)
        }
    }
}

private fun DrawScope.drawChartLine(line: ChartLine, x: (Float) -> Float, y: (Long) -> Float) {
    val path = Path()
    line.points.forEachIndexed { index, point ->
        if (index == 0) path.moveTo(x(point.x), y(point.cents)) else path.lineTo(x(point.x), y(point.cents))
    }
    if (line.filled) {
        val area = Path()
        area.addPath(path)
        area.lineTo(x(line.points.last().x), y(0))
        area.lineTo(x(line.points.first().x), y(0))
        area.close()
        drawPath(area, line.color, alpha = 0.13f)
    }
    val thickness = if (line.filled) 3.dp else 2.dp
    drawPath(path, line.color, style = Stroke(thickness.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Round amounts for the axis, never more than five. */
private fun axisAmounts(low: Long, high: Long): List<Long> {
    var unit = 100L
    while (unit * 5 * 4 < high - low) unit *= 10
    val step = listOf(1, 2, 5).map { it * unit }.first { it * 4 >= high - low }
    val first = -(-low / step) * step
    return generateSequence(first) { it + step }.takeWhile { it <= high }.toList()
}

/** Examples: 500, 3 mil and 1,5 mil */
private fun axisLabel(cents: Long): String {
    val whole = cents / 100
    return when {
        whole % 1000 == 0L && whole != 0L -> "${Money(cents / 1000).formatWhole()} mil"
        whole % 500 == 0L && (whole > 1000 || whole < -1000) -> "${whole / 1000},5 mil"
        else -> Money(cents).formatWhole()
    }
}

class ChartColumn(val name: String, val cents: Long, val highlighted: Boolean, val onClick: (() -> Unit)? = null)

/** Columns with their own amounts, so they need no axis. The dashed line marks [averageCents]. */
@Composable
fun ColumnChart(columns: List<ChartColumn>, averageCents: Long? = null) {
    val colors = chartColors
    val highest = maxOf(columns.maxOfOrNull { it.cents } ?: 0L, averageCents ?: 0L, 1L)
    val grown = entrance()
    val lineColor = MaterialTheme.colorScheme.onSurface
    fun heightOf(cents: Long): Dp = (COLUMN_HEIGHT * cents / highest).coerceAtLeast(3f).dp
    Row(
        Modifier.fillMaxWidth().drawWithContent {
            drawContent()
            if (averageCents == null) return@drawWithContent
            val y = size.height - 24.dp.toPx() - heightOf(averageCents).toPx()
            val dashes = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx()))
            drawLine(lineColor, Offset(0f, y), Offset(size.width, y), 1.5.dp.toPx(), pathEffect = dashes, alpha = 0.5f * grown.value)
        },
        Arrangement.spacedBy(8.dp),
        Alignment.Bottom,
    ) {
        columns.forEachIndexed { index, column ->
            val open = column.onClick
            val height by animateFloatAsState(heightOf(column.cents).value, tween(600))
            val fits = height >= 28f
            val color = if (column.highlighted) colors.line else colors.comparisonColumn
            val onColor = if (column.highlighted) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
            Column(
                Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                    .then(if (open != null) Modifier.clickable(onClick = open) else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (!fits) SmallText(Money(column.cents).formatWhole(), Modifier.padding(bottom = 4.dp))
                Box(
                    Modifier.fillMaxWidth().height(height.dp).drawBehind {
                        val part = size.height * grown.value.forItem(index, columns.size)
                        val radius = minOf(10.dp.toPx(), part / 2)
                        drawRoundRect(color, Offset(0f, size.height - part), Size(size.width, part), CornerRadius(radius))
                    },
                    Alignment.BottomCenter,
                ) {
                    if (fits) {
                        Text(
                            Money(column.cents).formatWhole(),
                            Modifier.padding(bottom = 6.dp),
                            color = onColor,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                Box(Modifier.height(24.dp), Alignment.BottomCenter) { SmallText(column.name) }
            }
        }
    }
}

private const val COLUMN_HEIGHT = 112f

/** A month with what comes in and the parts of what goes out, from the bottom up. */
class StackedMonth(val name: String, val incomeCents: Long, val partsCents: List<Long>, val description: String)

/**
 * What goes out is above each column, and the gap up to the dash is what is left. A month where more goes out than comes
 * in has its amount on a plate. When the whole amounts do not fit, they are in thousands.
 */
@Composable
fun StackedMonths(months: List<StackedMonth>, selected: Int, height: Dp, onSelect: (Int) -> Unit) {
    val colors = chartColors
    val partColors = listOf(colors.line, colors.second, colors.third)
    val highest = maxOf(months.maxOf { maxOf(it.incomeCents, it.partsCents.sum()) }, 1L)
    val grown = entrance(1300)
    val measurer = rememberTextMeasurer()
    val onPlate = MaterialTheme.colorScheme.onPrimary
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val isRoomy = maxWidth >= 480.dp
        val gap = if (isRoomy) 8.dp else 3.dp
        val style = MaterialTheme.typography.bodySmall.copy(
            fontSize = if (isRoomy) 14.sp else 12.sp, fontWeight = FontWeight.SemiBold,
        )
        val whole = months.map { Money(it.partsCents.sum()).formatWhole() }
        val room = with(LocalDensity.current) { ((maxWidth - gap * (months.size - 1)) / months.size).toPx() }
        val fits = whole.all { measurer.measure(it, style).size.width <= room }
        val amounts = if (fits) whole else months.map { thousands(it.partsCents.sum()) }
        Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            SmallText(if (fits) "Em cima das colunas, o total com a estimativa" else "Em cima das colunas, o total com a estimativa, em mil")
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(gap)) {
                months.forEachIndexed { index, month ->
                    val background by animateColorAsState(
                        if (index == selected) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent, tween(300),
                    )
                    Box(
                        Modifier.weight(1f).height(height).clip(RoundedCornerShape(12.dp)).background(background)
                            .clickable { onSelect(index) }.semantics { contentDescription = month.description }
                            .drawBehind {
                                val part = grown.value.forItem(index, months.size)
                                val floor = size.height - 30.dp.toPx()
                                val space = floor - 28.dp.toPx()
                                val width = minOf(size.width - 6.dp.toPx(), 40.dp.toPx())
                                val start = (size.width - width) / 2
                                val out = month.partsCents.sum()
                                var below = 0L
                                month.partsCents.forEachIndexed { at, cents ->
                                    // The gap comes out of the part, so the column still ends at the right height.
                                    val cut = if (below + cents < out) 2.dp.toPx() else 0f
                                    val length = maxOf(space * cents / highest * part - cut, 0f)
                                    drawRoundRect(
                                        partColors[at], Offset(start, floor - space * below / highest * part - length), Size(width, length),
                                        CornerRadius(minOf(3.dp.toPx(), length / 2)),
                                    )
                                    below += cents
                                }
                                val bottom = floor - space * out / highest * part
                                val income = floor - space * month.incomeCents / highest
                                if (month.incomeCents > 0) {
                                    val reach = (width / 2 + 3.dp.toPx()) * part
                                    drawLine(
                                        colors.line, Offset(size.width / 2 - reach, income), Offset(size.width / 2 + reach, income),
                                        2.dp.toPx(), StrokeCap.Round,
                                    )
                                }
                                if (out > 0) {
                                    val isShort = month.incomeCents in 1..<out
                                    val label = measurer.measure(amounts[index], style)
                                    var top = bottom - label.size.height - 1.dp.toPx()
                                    // The dash would cross the amount, so the amount goes above it.
                                    if (month.incomeCents > 0 && income > top - 2.dp.toPx() && income < bottom) {
                                        top = income - label.size.height - 3.dp.toPx()
                                    }
                                    val left = (size.width - label.size.width) / 2
                                    if (isShort) {
                                        drawRoundRect(
                                            colors.line, Offset(maxOf(left - 4.dp.toPx(), 0f), top),
                                            Size(minOf(label.size.width + 8.dp.toPx(), size.width), label.size.height.toFloat()),
                                            CornerRadius(6.dp.toPx()), alpha = part,
                                        )
                                    }
                                    drawText(label, if (isShort) onPlate else colors.line, Offset(left, top), alpha = part)
                                }
                            },
                        Alignment.BottomCenter,
                    ) {
                        Text(month.name, Modifier.padding(bottom = 7.dp), maxLines = 1, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

/** Example: 4.079,20 is 4,1. */
private fun thousands(cents: Long): String {
    val tenths = (cents + 5_000) / 10_000
    return if (tenths >= 1000) "${(tenths + 5) / 10}" else "${tenths / 10},${tenths % 10}"
}

/** How much of the whole was used, from 0 to 1. The [mark] shows where it could be by now. */
@Composable
fun Meter(part: Float, height: Dp = 6.dp, isOver: Boolean = false, mark: Float? = null) {
    val colors = chartColors
    val fill = if (isOver) MaterialTheme.colorScheme.error else colors.line
    val track = if (isOver) colors.alertTrack else colors.track
    val background = MaterialTheme.colorScheme.background
    val grown = entrance(900, EaseOutQuart)
    val shown by animateFloatAsState(part.coerceIn(0f, 1f), tween(700))
    Box(
        Modifier.fillMaxWidth().height(height).drawBehind {
            val radius = CornerRadius(size.height / 2)
            drawRoundRect(track, cornerRadius = radius)
            drawRoundRect(fill, size = Size(size.width * shown * grown.value, size.height), cornerRadius = radius)
            if (mark != null) {
                val x = size.width * mark
                val reach = 5.dp.toPx()
                drawLine(background, Offset(x, -reach), Offset(x, size.height + reach), 6.dp.toPx())
                drawLine(fill, Offset(x, -reach), Offset(x, size.height + reach), 2.dp.toPx())
            }
        },
    )
}

/** The shape of a few months, with a dot on the last one. */
@Composable
fun Sparkline(amounts: List<Long>, isAlert: Boolean) {
    val colors = chartColors
    val dot = if (isAlert) MaterialTheme.colorScheme.error else colors.line
    val low = amounts.min()
    val range = (amounts.max() - low).toFloat()
    Canvas(Modifier.size(72.dp, 28.dp)) {
        val edge = 4.dp.toPx()
        fun at(index: Int) = Offset(
            edge + (size.width - 2 * edge) * index / (amounts.size - 1),
            size.height - edge - (size.height - 2 * edge) * (if (range == 0f) 0.5f else (amounts[index] - low) / range),
        )
        val path = Path()
        amounts.indices.forEach { if (it == 0) path.moveTo(at(it).x, at(it).y) else path.lineTo(at(it).x, at(it).y) }
        drawPath(path, colors.comparison, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(dot, 3.5.dp.toPx(), at(amounts.lastIndex))
    }
}

class Flow(val name: String, val cents: Long, val isMain: Boolean = false)

/** Bands that leave one bar on the left and reach each name on the right, as wide as their amounts. */
@Composable
fun FlowChart(flows: List<Flow>, description: String) {
    val total = flows.sumOf { it.cents }.coerceAtLeast(1)
    val drawn = drawingEntrance()
    val colors = chartColors
    val source = MaterialTheme.colorScheme.onSurface
    val heights = flows.map { FLOW_HEIGHT * it.cents / total }
    val tops = heights.runningFold(0f) { top, height -> top + height + FLOW_GAP }
    BoxWithConstraints(Modifier.fillMaxWidth().height((FLOW_HEIGHT + FLOW_GAP * flows.size).dp)) {
        val bands = maxWidth * 0.42f
        Canvas(Modifier.width(bands).height(maxHeight).semantics { contentDescription = description }) {
            val bar = 8.dp.toPx()
            drawRoundRect(source, size = Size(bar, FLOW_HEIGHT.dp.toPx()), cornerRadius = CornerRadius(bar / 2))
            val start = bar + 2.dp.toPx()
            val middle = (start + size.width) / 2
            clipRect(right = size.width * drawn.value) {
                var from = 0f
                flows.forEachIndexed { index, flow ->
                    val height = heights[index].dp.toPx()
                    val to = tops[index].dp.toPx()
                    val band = Path()
                    band.moveTo(start, from)
                    band.cubicTo(middle, from, middle, to, size.width, to)
                    band.lineTo(size.width, to + height)
                    band.cubicTo(middle, to + height, middle, from + height, start, from + height)
                    band.close()
                    drawPath(band, if (flow.isMain) colors.line else colors.track)
                    from += height
                }
            }
        }
        flows.forEachIndexed { index, flow ->
            val center = tops[index] + heights[index] / 2
            val weight = if (flow.isMain) FontWeight.SemiBold else FontWeight.Normal
            Row(
                Modifier.offset(bands + 8.dp, (center - 10f).dp).width(maxWidth - bands - 8.dp).height(20.dp)
                    .graphicsLayer { alpha = drawn.value },
                Arrangement.SpaceBetween,
                Alignment.CenterVertically,
            ) {
                Text(flow.name, Modifier.weight(1f), fontWeight = weight, maxLines = 1)
                Text(Money(flow.cents).formatWhole(), fontWeight = weight, maxLines = 1)
            }
        }
    }
}

private const val FLOW_HEIGHT = 216f
private const val FLOW_GAP = 19f

@Composable
fun LegendItem(name: String, color: Color, modifier: Modifier = Modifier, isLine: Boolean = false) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        val mark = if (isLine) Modifier.size(14.dp, 2.dp) else Modifier.size(10.dp).clip(RoundedCornerShape(3.dp))
        Box(mark.background(color))
        SmallText(name)
    }
}

@Composable
fun SmallText(text: String, modifier: Modifier = Modifier) = Text(
    text, modifier, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, style = MaterialTheme.typography.bodySmall,
)
