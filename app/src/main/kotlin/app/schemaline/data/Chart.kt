package app.schemaline.data

import app.schemaline.tds.Column
import app.schemaline.tds.Kind
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** The most rows that a chart shows, and the most parts of a whole; the rest of those become one part. */
const val CHART_ROWS = 300
const val PARTS = 8

/** Beyond it the arithmetic of an axis has no numbers left. */
private const val LARGEST = 1e300

/** ROWS are bars that lie, BARS stand. POINTS set one number against another. */
enum class Shape { ROWS, BARS, LINE, TIME, POINTS, PIE, RING, NUMBER }

/** Which columns make the chart. Without a [label] the rows are numbered. */
data class Choice(val shape: Shape, val label: Int?, val values: List<Int>, val zero: Boolean = false)

class Series(val name: String, val values: List<Double?>)

/** A chart before it is drawn. [places] say where the rows stand on the lower axis: a number, or the seconds of a time. */
class Chart(val shape: Shape, val title: String, val lower: String, val names: List<String>, val series: List<Series>, val places: List<Double>, val zero: Boolean, val more: Boolean)

/** Whether a value of this column can be the length of a bar. */
val Column.measures get() = kind == Kind.NUMBER && type != "bit"

/** A first guess at what the user wants to see. Null when no column has numbers. */
fun Table.suggest(): Choice? {
    val numbers = columns.indices.filter { columns[it].measures }
    if (numbers.isEmpty()) return null
    val label = columns.indices.find { !columns[it].measures } ?: numbers.first().takeIf { numbers.size > 1 }
    val values = numbers.filter { it != label }
    return when {
        size == 1 -> Choice(Shape.NUMBER, null, numbers.take(PARTS))
        label != null && columns[label].kind == Kind.DATE -> Choice(Shape.TIME, label, values.take(1))
        else -> Choice(Shape.ROWS, label, values.take(1))
    }
}

/** How many columns of numbers this kind of chart can show. More than two clouds of points are hard to tell apart. */
val Shape.most get() = when (this) { Shape.PIE, Shape.RING -> 1; Shape.POINTS -> 2; else -> PARTS }

/** Whether the rows need a number or a time of their own on the lower axis. */
fun Shape.fits(label: Column?) = when (this) {
    Shape.TIME -> label?.kind == Kind.DATE
    Shape.POINTS -> label?.measures == true
    else -> true
}

/** Reads the rows of a chart. [order] is what the user filtered and sorted. */
fun Table.chart(choice: Choice, order: IntArray? = null): Chart {
    val whole = order?.size ?: size
    var rows = List(minOf(whole, if (choice.shape == Shape.NUMBER) 1 else CHART_ROWS)) { get(order?.get(it) ?: it, 4096) }
    val title = choice.values.joinToString { columns[it].name.ifEmpty { "${it + 1}" } }
    var places = emptyList<Double>()
    if (choice.shape == Shape.TIME || choice.shape == Shape.POINTS) {
        val placed = rows.mapNotNull { row -> choice.label?.let { row[it] }?.let { if (choice.shape == Shape.TIME) seconds(it) else it.toDoubleOrNull() }?.let { it to row } }.sortedBy { it.first }
        places = placed.map { it.first }
        rows = placed.map { it.second }
    }
    var names = rows.mapIndexed { i, row -> if (choice.label == null) "${i + 1}" else row[choice.label]?.lineSequence()?.first() ?: "NULL" }
    var series = choice.values.map { i -> Series(columns[i].name.ifEmpty { "${i + 1}" }, rows.map { row -> row[i]?.toDoubleOrNull()?.takeIf { abs(it) < LARGEST } }) }
    if (choice.shape == Shape.PIE || choice.shape == Shape.RING) series.firstOrNull()?.let { all ->
        // Only amounts above zero can be parts of a whole.
        val parts = names.zip(all.values).filter { (_, value) -> value != null && value > 0 }
        val large = if (parts.size <= PARTS) parts else parts.sortedByDescending { it.second }.take(PARTS - 1).toSet().let { keep -> parts.filter { it in keep }.take(PARTS - 1) }
        val rest = parts.sumOf { it.second!! } - large.sumOf { it.second!! }
        names = large.map { it.first } + if (parts.size > PARTS) listOf("") else emptyList()
        series = listOf(Series(all.name, large.map { it.second } + if (parts.size > PARTS) listOf(rest) else emptyList()))
    }
    return Chart(choice.shape, title, choice.label?.let { columns[it].name }.orEmpty(), names, series, places, choice.zero, whole > CHART_ROWS && choice.shape != Shape.NUMBER)
}

/** The seconds since 1970 of a date, a time or both, as the client writes them. An offset is left out, so that the axis shows what the table shows. */
fun seconds(text: String): Double? = try {
    val time = when {
        text.length == 10 && text[4] == '-' -> LocalDate.parse(text).atStartOfDay()
        text.length > 10 && text[4] == '-' -> LocalDateTime.parse(text.replaceFirst(' ', 'T').substringBefore(' '))
        else -> LocalDate.ofEpochDay(0).atTime(LocalTime.parse(text))
    }
    time.toEpochSecond(ZoneOffset.UTC) + time.nano / 1e9
} catch (_: DateTimeException) {
    null
}

/** Round numbers that enclose the values, about [count] of them. */
fun steps(least: Double, most: Double, count: Int): List<Double> {
    val span = (most - least).takeIf { it > 0 } ?: maxOf(abs(most), 1.0)
    val rough = span / maxOf(1, count)
    val size = 10.0.pow(floor(log10(rough)))
    val step = size * (listOf(1.0, 2.0, 2.5, 5.0).firstOrNull { it * size >= rough * 0.999 } ?: 10.0)
    val first = floor(least / step + 1e-9)
    val last = maxOf(ceil(most / step - 1e-9), first + 1)
    return List((last - first).toInt() + 1) { (first + it) * step }
}

/** Round moments between two times, at most [count] of them, each with what the axis says there. */
fun moments(from: Double, to: Double, count: Int): List<Pair<Double, String>> {
    val first = LocalDateTime.ofEpochSecond(floor(from).toLong(), 0, ZoneOffset.UTC)
    val last = LocalDateTime.ofEpochSecond(ceil(to).toLong(), 0, ZoneOffset.UTC)
    val day = first.toLocalDate() == last.toLocalDate()
    for ((unit, sizes) in listOf(
        ChronoUnit.SECONDS to listOf(1, 5, 15, 30), ChronoUnit.MINUTES to listOf(1, 5, 15, 30), ChronoUnit.HOURS to listOf(1, 3, 6, 12),
        ChronoUnit.DAYS to listOf(1, 2, 7, 14), ChronoUnit.MONTHS to listOf(1, 3, 6), ChronoUnit.YEARS to listOf(1, 2, 5, 10, 25, 100, 500, 1000),
    )) for (size in sizes) {
        if (unit.between(first, last) / size > count) continue
        // Every step starts at a round one: the full hour, the first of the month, a year that ends in 0.
        val start = when (unit) {
            ChronoUnit.YEARS -> LocalDate.of(first.year - Math.floorMod(first.year, size), 1, 1).atStartOfDay()
            ChronoUnit.MONTHS -> LocalDate.of(first.year, (first.monthValue - 1) / size * size + 1, 1).atStartOfDay()
            ChronoUnit.DAYS -> first.toLocalDate().atStartOfDay()
            ChronoUnit.HOURS -> first.toLocalDate().atTime(first.hour / size * size, 0)
            ChronoUnit.MINUTES -> first.truncatedTo(ChronoUnit.HOURS).plusMinutes((first.minute / size * size).toLong())
            else -> first.truncatedTo(ChronoUnit.MINUTES).plusSeconds((first.second / size * size).toLong())
        }
        val form = DateTimeFormatter.ofPattern(when (unit) {
            ChronoUnit.YEARS -> "yyyy"
            ChronoUnit.MONTHS -> "MMM yyyy"
            ChronoUnit.DAYS -> "d MMM"
            ChronoUnit.SECONDS -> "HH:mm:ss"
            else -> if (day) "HH:mm" else "d MMM HH:mm"
        })
        return generateSequence(start) { it.plus(size.toLong(), unit) }.takeWhile { !it.isAfter(last) }.filter { !it.isBefore(first) }.map { it.toEpochSecond(ZoneOffset.UTC).toDouble() to it.format(form) }.toList()
    }
    return emptyList()
}
