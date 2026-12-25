package app.schemaline.ui

import android.graphics.Bitmap
import android.icu.text.CompactDecimalFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.schemaline.R
import app.schemaline.data.Chart
import app.schemaline.data.PARTS
import app.schemaline.data.Shape
import app.schemaline.data.moments
import app.schemaline.data.steps
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/** What a chart is drawn with. [rest] is the name of the part that holds everything small. */
class Pen(val measurer: TextMeasurer, val inks: Inks, val colors: ColorScheme, val small: TextStyle, val title: TextStyle, val rest: String)

@Composable
fun rememberPen(): Pen {
    val measurer = rememberTextMeasurer(64)
    val inks = LocalInks.current
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val rest = t(R.string.other_parts)
    return remember(measurer, inks, colors, type, rest) { Pen(measurer, inks, colors, type.labelMedium, type.titleSmall, rest) }
}

/** A number of a chart in full. */
fun exact(value: Double): String = NumberFormat.getNumberInstance().apply { maximumFractionDigits = if (abs(value) < 1) 6 else 3 }.format(value)

/** The numbers of an axis: all of them in full, or all of them short. */
private fun axis(values: List<Double>): List<String> {
    val form = if (values.maxOf { abs(it) } < 10_000) NumberFormat.getNumberInstance().apply { maximumFractionDigits = 8 }
    else CompactDecimalFormat.getInstance(Locale.getDefault(), CompactDecimalFormat.CompactStyle.SHORT).apply { maximumFractionDigits = 2 }
    return values.map(form::format)
}

/**
 * A chart laid out for a width. The same layout draws it on the page and into a picture, and finds the row under a
 * finger.
 */
sealed class Sketch(density: Density, protected val pen: Pen, val chart: Chart, protected val width: Float) : Density by density {
    protected fun text(text: String, most: Float = width, lines: Int = 1, style: TextStyle = pen.small): TextLayoutResult =
        pen.measurer.measure(text, style, TextOverflow.Ellipsis, maxLines = lines, constraints = Constraints(maxWidth = maxOf(1, most.toInt())), density = this)

    private class Key(val text: TextLayoutResult, val at: Offset, val color: Color)

    private val title = text(chart.title, lines = 2, style = pen.title)
    private val keys = ArrayList<Key>()

    /** Where the chart itself starts, below its title and what the colours mean. */
    protected val top: Float
    abstract val height: Float

    init {
        var x = 0f
        var y = title.size.height + 8.dp.toPx()
        if (chart.series.size > 1) {
            for ((i, series) in chart.series.withIndex()) {
                val name = text(series.name, width - 20.dp.toPx())
                val need = 16.dp.toPx() + name.size.width
                if (x > 0 && x + need > width) {
                    x = 0f
                    y += name.size.height + 6.dp.toPx()
                }
                keys += Key(name, Offset(x, y), color(i))
                x += need + 16.dp.toPx()
            }
            y += keys.last().text.size.height + 10.dp.toPx()
        }
        top = y
    }

    protected fun color(i: Int) = pen.inks.series[i % PARTS]
    protected fun Color.unless(other: Boolean) = if (other) copy(alpha = 0.35f) else this

    fun DrawScope.draw(picked: Int?) {
        drawText(title, pen.colors.onSurface)
        for (key in keys) {
            drawRoundRect(key.color, key.at + Offset(0f, (key.text.size.height - 10.dp.toPx()) / 2), Size(10.dp.toPx(), 10.dp.toPx()), CornerRadius(3.dp.toPx()))
            drawText(key.text, pen.colors.onSurfaceVariant, key.at + Offset(16.dp.toPx(), 0f))
        }
        paint(picked)
    }

    protected abstract fun DrawScope.paint(picked: Int?)

    /** The row at a place, or null. */
    abstract fun at(place: Offset): Int?

    protected fun values() = chart.series.flatMap { it.values }.filterNotNull()

    /** A bar from its line at [zero] to its rounded end. */
    protected fun DrawScope.bar(rect: Rect, color: Color, standing: Boolean, below: Boolean) {
        val round = CornerRadius(minOf(4.dp.toPx(), rect.minDimension / 2, (if (standing) rect.height else rect.width)))
        val none = CornerRadius.Zero
        val shape = when {
            standing -> if (below) RoundRect(rect, none, none, round, round) else RoundRect(rect, round, round, none, none)
            else -> if (below) RoundRect(rect, round, none, none, round) else RoundRect(rect, none, round, round, none)
        }
        drawPath(Path().apply { addRoundRect(shape) }, color)
    }
}

/** Bars that lie below their names. The names have all the room, so this suits a phone best. */
private class Lying(density: Density, pen: Pen, chart: Chart, width: Float) : Sketch(density, pen, chart, width) {
    private val alone = chart.series.size == 1
    private val numbers = if (alone) chart.series[0].values.map { text(it?.let(::exact) ?: "NULL", width / 2) } else emptyList()
    private val names = chart.names.mapIndexed { i, name -> text(name, width - (numbers.getOrNull(i)?.size?.width?.plus(12.dp.toPx()) ?: 0f)) }
    private val thick = (if (alone) 14.dp else 9.dp).toPx()
    private val line = names.maxOfOrNull { it.size.height }?.toFloat() ?: 0f
    private val slot = line + 3.dp.toPx() + chart.series.size * (thick + 2.dp.toPx()) + 10.dp.toPx()

    // One series has its numbers at the names. More need an axis.
    private val ends = values().let { all -> minOf(0.0, all.minOrNull() ?: 0.0) to maxOf(0.0, all.maxOrNull() ?: 1.0) }
    private val steps = if (alone) listOf(ends.first, if (ends.second > ends.first) ends.second else 1.0) else steps(ends.first, ends.second, 3)
    private val marks = if (alone) emptyList() else axis(steps).map { text(it) }
    private val from = top + if (alone) 0f else marks[0].size.height + 8.dp.toPx()
    override val height = from + chart.names.size * slot

    private fun x(value: Double) = ((value - steps.first()) / (steps.last() - steps.first()) * width).toFloat()

    override fun DrawScope.paint(picked: Int?) {
        for ((i, mark) in marks.withIndex()) {
            val x = x(steps[i])
            drawLine(if (steps[i] == 0.0) pen.colors.outline else pen.colors.outlineVariant, Offset(x, from - 4.dp.toPx()), Offset(x, this@Lying.height), 1.dp.toPx())
            drawText(mark, pen.colors.onSurfaceVariant, Offset((x - mark.size.width / 2).coerceIn(0f, maxOf(0f, width - mark.size.width)), top))
        }
        if (alone && steps.first() < 0) x(0.0).let { drawLine(pen.colors.outline, Offset(it, from), Offset(it, this@Lying.height), 1.dp.toPx()) }
        for (i in names.indices) {
            var y = from + i * slot
            drawText(names[i], pen.colors.onSurface, Offset(0f, y))
            numbers.getOrNull(i)?.let { drawText(it, pen.colors.onSurfaceVariant, Offset(width - it.size.width, y)) }
            y += line + 3.dp.toPx()
            for ((n, series) in chart.series.withIndex()) {
                series.values[i]?.let { value ->
                    val (a, b) = listOf(x(0.0), x(value)).sorted()
                    bar(Rect(a, y, maxOf(b, a + 1.dp.toPx()), y + thick), color(n).unless(picked != null && picked != i), false, value < 0)
                }
                y += thick + 2.dp.toPx()
            }
        }
    }

    override fun at(place: Offset) = ((place.y - from) / slot).let { if (it < 0) null else it.toInt().takeIf { row -> row < chart.names.size } }
}

/** Standing bars, lines and points: numbers go up at the left, rows go along below. */
private class Standing(density: Density, pen: Pen, chart: Chart, width: Float, room: Float) : Sketch(density, pen, chart, width) {
    private val shape = chart.shape
    private val many = chart.names.size
    private val bars = shape == Shape.BARS
    private val line = text("0").size.height.toFloat()
    private val under = when {
        bars || shape == Shape.LINE -> 2 * line + 8.dp.toPx()
        shape == Shape.POINTS -> 2 * line + 10.dp.toPx()
        else -> line + 8.dp.toPx()
    }
    override val height = maxOf(room, top + under + 160.dp.toPx())
    private val steps = values().let { all ->
        val low = all.minOrNull() ?: 0.0
        val high = all.maxOrNull() ?: 1.0
        val zero = bars || chart.zero
        steps(if (zero) minOf(0.0, low) else low, if (zero) maxOf(0.0, high) else high, ((height - top - under) / 52.dp.toPx()).toInt().coerceIn(2, 7))
    }
    private val marks = axis(steps).map { text(it) }
    private val plot = Rect(marks.maxOf { it.size.width } + 8.dp.toPx(), top + line / 2, width - 6.dp.toPx(), height - under)
    private val slot = plot.width / maxOf(1, many)

    /** The numbers under a cloud of points, and from where to where the lower axis goes. */
    private val across = if (shape == Shape.POINTS) steps(chart.places.firstOrNull() ?: 0.0, chart.places.lastOrNull() ?: 1.0, (plot.width / 70.dp.toPx()).toInt().coerceIn(2, 8)) else emptyList()
    private val low = across.firstOrNull() ?: chart.places.firstOrNull() ?: 0.0
    private val high = across.lastOrNull() ?: chart.places.lastOrNull()?.takeIf { it > low } ?: (low + 1)

    private fun y(value: Double) = (plot.bottom - (value - steps.first()) / (steps.last() - steps.first()) * plot.height).toFloat()
    private fun along(place: Double) = (plot.left + (place - low) / (high - low) * plot.width).toFloat()
    private fun x(i: Int) = if (chart.places.isEmpty()) plot.left + (i + 0.5f) * slot else along(chart.places[i])

    /** What stands below, each with its middle. Names that have no room are left out evenly; a touch still tells them. */
    private val below: List<Pair<Float, TextLayoutResult>> = when (shape) {
        Shape.TIME -> moments(low, high, (plot.width / 74.dp.toPx()).toInt().coerceIn(1, 8)).map { (at, name) -> along(at) to text(name) }
        Shape.POINTS -> axis(across).mapIndexed { i, name -> along(across[i]) to text(name) }
        else -> {
            val need = chart.names.take(40).maxOfOrNull { text(it, 72.dp.toPx()).size.width } ?: 0
            val every = if (slot >= 44.dp.toPx() || slot >= need + 6.dp.toPx()) 1 else kotlin.math.ceil((minOf(need.toFloat(), 72.dp.toPx()) + 8.dp.toPx()) / slot).toInt()
            chart.names.indices.filter { it % every == 0 }.map { x(it) to text(chart.names[it], if (every == 1) slot - 4.dp.toPx() else 72.dp.toPx(), if (every == 1) 2 else 1) }
        }
    }

    override fun DrawScope.paint(picked: Int?) {
        for ((i, mark) in marks.withIndex()) {
            val y = y(steps[i])
            drawLine(if (steps[i] == 0.0) pen.colors.outline else pen.colors.outlineVariant, Offset(plot.left, y), Offset(plot.right, y), 1.dp.toPx())
            drawText(mark, pen.colors.onSurfaceVariant, Offset(plot.left - 8.dp.toPx() - mark.size.width, y - mark.size.height / 2))
        }
        for ((x, name) in below) drawText(name, pen.colors.onSurfaceVariant, Offset((x - name.size.width / 2).coerceIn(0f, maxOf(0f, width - name.size.width)), plot.bottom + 6.dp.toPx()))
        if (shape == Shape.POINTS) text(chart.lower).let { drawText(it, pen.colors.onSurfaceVariant, Offset(plot.right - it.size.width, plot.bottom + 8.dp.toPx() + line)) }
        if (bars) return standing(picked)
        if (picked != null && shape != Shape.POINTS) drawLine(pen.colors.outline, Offset(x(picked), plot.top), Offset(x(picked), plot.bottom), 1.dp.toPx())
        for ((n, series) in chart.series.withIndex()) {
            val color = color(n)
            if (shape != Shape.POINTS) {
                val path = Path()
                var down = false
                for (i in 0 until many) series.values[i].let { value ->
                    // A missing number leaves a gap; the line does not guess.
                    if (value == null) down = false else {
                        if (down) path.lineTo(x(i), y(value)) else path.moveTo(x(i), y(value))
                        down = true
                    }
                }
                drawPath(path, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            for (i in 0 until many) {
                val value = series.values[i] ?: continue
                // Between two gaps there is no line to see, only this point.
                val single = shape != Shape.POINTS && series.values.getOrNull(i - 1) == null && series.values.getOrNull(i + 1) == null
                if (shape == Shape.POINTS || many <= 12 || single || i == picked) dot(Offset(x(i), y(value)), color.unless(shape == Shape.POINTS && picked != null && picked != i), i == picked)
            }
        }
    }

    private fun DrawScope.dot(at: Offset, color: Color, large: Boolean) {
        val radius = (if (large) 6.dp else 4.dp).toPx()
        drawCircle(pen.colors.surface, radius + 2.dp.toPx(), at)
        drawCircle(color, radius, at)
    }

    private fun DrawScope.standing(picked: Int?) {
        val gap = minOf(2.dp.toPx(), slot * 0.15f)
        val count = chart.series.size
        val thick = minOf(24.dp.toPx(), (slot * (if (slot > 10.dp.toPx()) 0.8f else 0.95f)) / count - gap).coerceAtLeast(1f)
        for (i in 0 until many) for ((n, series) in chart.series.withIndex()) {
            val value = series.values[i] ?: continue
            val left = x(i) - (count * (thick + gap) - gap) / 2 + n * (thick + gap)
            val (a, b) = listOf(y(0.0), y(value)).sorted()
            bar(Rect(left, a, left + thick, maxOf(b, a + 1.dp.toPx())), color(n).unless(picked != null && picked != i), true, value < 0)
        }
    }

    override fun at(place: Offset): Int? {
        if (many == 0 || place.y < plot.top - 12.dp.toPx()) return null
        if (shape != Shape.POINTS) return (0 until many).minBy { abs(x(it) - place.x) }
        return (0 until many).flatMap { i -> chart.series.mapNotNull { s -> s.values[i]?.let { i to hypot(x(i) - place.x, y(it) - place.y) } } }.minByOrNull { it.second }?.takeIf { it.second < 32.dp.toPx() }?.first
    }
}

/** The parts of a whole: a circle, and below it each part with its number. */
private class Round(density: Density, pen: Pen, chart: Chart, width: Float) : Sketch(density, pen, chart, width) {
    private val values = chart.series.first().values.map { it ?: 0.0 }
    private val whole = values.sum().takeIf { it > 0 } ?: 1.0
    private val across = minOf(width, 240.dp.toPx())
    private val middle = Offset(width / 2, top + across / 2)
    private val names = chart.names.map { it.ifEmpty { pen.rest } }
    private val numbers = values.map { text("${exact(it)} · ${percent(it / whole)}", width / 2) }
    private val lines = names.mapIndexed { i, name -> text(name, width - numbers[i].size.width - 34.dp.toPx()) }
    private val row = (lines.maxOfOrNull { it.size.height } ?: 0) + 10.dp.toPx()
    private val list = top + across + 20.dp.toPx()
    override val height = list + names.size * row

    private fun percent(part: Double) = NumberFormat.getPercentInstance().apply { maximumFractionDigits = if (part < 0.1) 1 else 0 }.format(part)
    private fun ink(i: Int) = if (chart.names[i].isEmpty()) pen.colors.outline else color(i)

    override fun DrawScope.paint(picked: Int?) {
        var angle = -90f
        val edges = ArrayList<Float>()
        for ((i, value) in values.withIndex()) {
            val turn = (value / whole * 360).toFloat()
            drawArc(ink(i).unless(picked != null && picked != i), angle, turn, true, middle - Offset(across / 2, across / 2), Size(across, across))
            edges += angle
            angle += turn
        }
        if (values.size > 1) for (edge in edges) (edge * PI / 180).let { drawLine(pen.colors.surface, middle, middle + Offset(cos(it).toFloat(), sin(it).toFloat()) * (across / 2 + 1), 2.dp.toPx()) }
        if (chart.shape == Shape.RING) {
            drawCircle(pen.colors.surface, across * 0.3f, middle)
            val sum = text(exact(values.sum()), across * 0.52f, style = pen.title)
            drawText(sum, pen.colors.onSurface, middle - Offset(sum.size.width / 2f, sum.size.height / 2f))
        }
        for (i in names.indices) {
            val y = list + i * row
            drawRoundRect(ink(i), Offset(0f, y + (lines[i].size.height - 12.dp.toPx()) / 2), Size(12.dp.toPx(), 12.dp.toPx()), CornerRadius(3.dp.toPx()))
            drawText(lines[i], pen.colors.onSurface, Offset(20.dp.toPx(), y))
            drawText(numbers[i], pen.colors.onSurfaceVariant, Offset(width - numbers[i].size.width, y))
        }
    }

    override fun at(place: Offset): Int? {
        if (place.y >= list) return ((place.y - list) / row).toInt().takeIf { it < names.size }
        val from = place - middle
        if (from.getDistance() > across / 2) return null
        var turn = Math.floorMod((atan2(from.y, from.x) * 180 / PI + 90).roundToInt(), 360) / 360.0 * whole
        for ((i, value) in values.withIndex()) {
            turn -= value
            if (turn < 0) return i
        }
        return null
    }
}

fun sketch(density: Density, pen: Pen, chart: Chart, width: Float, room: Float): Sketch = when (chart.shape) {
    Shape.PIE, Shape.RING -> Round(density, pen, chart, width)
    Shape.BARS, Shape.LINE, Shape.TIME, Shape.POINTS -> Standing(density, pen, chart, width, room)
    else -> Lying(density, pen, chart, width)
}

/** Shows a chart. A touch picks a row; what it holds is told by the page. */
@Composable
fun ChartView(chart: Chart, pen: Pen, spoken: String, picked: Int?, modifier: Modifier = Modifier, onPick: (Int?) -> Unit) = BoxWithConstraints(modifier) {
    val density = LocalDensity.current
    val sketch = remember(chart, pen, density, maxWidth, maxHeight) { with(density) { sketch(this, pen, chart, maxWidth.toPx(), minOf(maxHeight, 480.dp).toPx()) } }
    val touch = Modifier.pointerInput(sketch) { detectTapGestures { place -> onPick(sketch.at(place).takeIf { it != picked }) } }
    val slide = if (chart.shape == Shape.LINE || chart.shape == Shape.TIME) Modifier.pointerInput(sketch) { detectHorizontalDragGestures { change, _ -> onPick(sketch.at(change.position)) } } else Modifier
    Canvas(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).fillMaxWidth().height(with(density) { sketch.height.toDp() }).then(touch).then(slide).semantics { contentDescription = spoken }) { with(sketch) { draw(picked) } }
}

/** The chart as a picture that is as wide as a page. Long ones become smaller, because programs refuse huge pictures. */
fun picture(chart: Chart, pen: Pen): Bitmap {
    val wide: Dp = 520.dp
    val edge: Dp = 20.dp
    var density = Density(3f)
    fun sketch() = with(density) { sketch(this, pen, chart, (wide - edge * 2).toPx(), 320.dp.toPx()) }
    var sketch = sketch()
    if (sketch.height > 8000) {
        density = Density(3f * 8000 / sketch.height)
        sketch = sketch()
    }
    val size = with(density) { Size(wide.toPx(), sketch.height + (edge * 2).toPx()) }
    val image = ImageBitmap(size.width.toInt(), size.height.toInt())
    CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(image), size) {
        drawRect(pen.colors.surface)
        translate(edge.toPx(), edge.toPx()) { with(sketch) { draw(null) } }
    }
    return image.asAndroidBitmap()
}
