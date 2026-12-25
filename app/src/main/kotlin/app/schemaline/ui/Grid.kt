package app.schemaline.ui

import android.util.LruCache
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.schemaline.R
import app.schemaline.data.Condition
import app.schemaline.data.SHORT
import app.schemaline.data.Sorting
import app.schemaline.data.Table
import app.schemaline.tds.Kind

/** Some cells next to each other: from the one that was pressed first to the one that was touched last. */
class Marked(val row: Int, val column: Int, val toRow: Int = row, val toColumn: Int = column) {
    val rows get() = minOf(row, toRow)..maxOf(row, toRow)
    val columns get() = minOf(column, toColumn)..maxOf(column, toColumn)
    val size get() = (rows.last - rows.first + 1L) * (columns.last - columns.first + 1)
    operator fun contains(cell: Pair<Int, Int>) = cell.first in rows && cell.second in columns
}

/** How a result is shown at the moment: where, in what order, and what is marked. */
class GridState(val table: Table) {
    val list = LazyListState()
    val x = mutableFloatStateOf(0f)

    /** The numbers of the rows to show; null shows all as they came. */
    var rows by mutableStateOf<IntArray?>(null)
    var marked by mutableStateOf<Marked?>(null)
    var sorting by mutableStateOf<Sorting?>(null)
    var conditions by mutableStateOf(emptyList<Condition>())
    val size get() = rows?.size ?: table.size
    fun row(at: Int) = rows?.getOrNull(at) ?: at

    /** Rows near the ones in sight, so that scrolling does not read the same ones again. */
    private val near = LruCache<Int, Array<String?>>(400)
    fun cells(at: Int): Array<String?> = row(at).let { row -> near.get(row) ?: table.get(row, SHORT).also { near.put(row, it) } }

    /** Reads a row again after it has changed. */
    fun forget(row: Int) { near.remove(row) }

    /** As wide as the title and what the first rows need, within limits. In characters. */
    var widths by mutableStateOf(emptyList<Int>())
        private set

    init {
        measure()
    }

    fun measure() {
        val rows = List(minOf(table.size, 60)) { table.get(it, SHORT) }
        widths = table.columns.mapIndexed { i, column ->
            maxOf(column.name.length + 3, rows.maxOfOrNull { row -> row[i]?.let { text -> text.indexOf('\n').let { if (it < 0) text.length else it } } ?: 4 } ?: 4).coerceIn(5, 36)
        }
    }
}

/** What a row needs at the phone's text size: 32 dp at the normal one. */
@Composable
fun rowHeight(): Dp = MaterialTheme.typography.bodyMedium.let { with(LocalDensity.current) { it.fontSize.toDp() } * (it.lineHeight.value / it.fontSize.value) + 12.dp }

/**
 * A result as a table. Only what is in sight exists, however long and wide the result is. The title of a column asks
 * for its menu, a cell opens, and a long press marks cells.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Grid(state: GridState, size: Int, modifier: Modifier = Modifier, onTitle: ((Int) -> Unit)? = null, onCell: (row: Int, column: Int) -> Unit) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val density = LocalDensity.current
    val style = MaterialTheme.typography.bodyMedium
    val inks = LocalInks.current
    val colors = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val high = rowHeight()
    val char = remember(style, density) { measurer.measure("0".repeat(20), style, density = density).size.width / 20f }
    val edges = remember(state.widths, char) { state.widths.runningFold(0f) { sum, width -> sum + width * char + 20 * density.density } }
    val numberWidth: Dp = with(density) { (maxOf(2, "$size".length) * char + 16 * density.density).toDp() }
    val view = with(density) { (maxWidth - numberWidth).toPx() }
    val most = maxOf(0f, edges.last() - view)
    if (state.x.floatValue > most) state.x.floatValue = most
    val sideways = rememberScrollableState { delta ->
        val before = state.x.floatValue
        state.x.floatValue = (before - delta).coerceIn(0f, most)
        before - state.x.floatValue
    }
    val visible by remember(state, edges, view) {
        derivedStateOf {
            val x = state.x.floatValue
            val first = edges.indexOfLast { it <= x }.coerceIn(0, maxOf(0, state.widths.size - 1))
            val last = edges.indexOfFirst { it >= x + view }.let { if (it < 0) state.widths.size - 1 else it - 1 }
            first..maxOf(first, last)
        }
    }

    /** The cells of one row that are in sight. Moving sideways only puts them somewhere else. */
    @Composable
    fun Cells(range: IntRange, modifier: Modifier = Modifier, cell: @Composable (Int) -> Unit) = Layout({ for (i in range) cell(i) }, modifier.fillMaxSize().clipToBounds()) { all, constraints ->
        val placed = all.mapIndexed { n, one -> one.measure(Constraints.fixed((edges[range.first + n + 1] - edges[range.first + n]).toInt(), constraints.maxHeight)) }
        layout(constraints.maxWidth, constraints.maxHeight) { placed.forEachIndexed { n, one -> one.place((edges[range.first + n] - state.x.floatValue).toInt(), 0) } }
    }

    Column(Modifier.scrollable(sideways, Orientation.Horizontal, flingBehavior = androidx.compose.foundation.gestures.ScrollableDefaults.flingBehavior())) {
        Row(Modifier.height(high + 8.dp).background(colors.surfaceContainerHighest)) {
            Box(Modifier.width(numberWidth))
            Cells(visible) { i ->
                val column = state.table.columns[i]
                val title = column.name.ifEmpty { t(R.string.no_name) }
                Row(
                    (if (onTitle == null) Modifier else Modifier.combinedClickable(onClickLabel = t(R.string.column_menu)) { onTitle(i) }).fillMaxSize().padding(horizontal = 10.dp),
                    Arrangement.spacedBy(4.dp, if (column.kind == Kind.NUMBER) Alignment.End else Alignment.Start), Alignment.CenterVertically,
                ) {
                    Text(title, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge, fontStyle = if (column.name.isEmpty()) FontStyle.Italic else null)
                    val sorting = state.sorting
                    if (sorting?.column == i) Icon(painterResource(if (sorting.down) R.drawable.ic_arrow_down else R.drawable.ic_arrow_up), t(if (sorting.down) R.string.sorted_down else R.string.sorted_up), Modifier.size(14.dp), colors.primary)
                    if (state.conditions.any { it.column == i }) Icon(painterResource(R.drawable.ic_funnel), t(R.string.filtered), Modifier.size(14.dp), colors.tertiary)
                }
            }
        }
        HorizontalDivider(color = colors.outlineVariant)
        LazyColumn(Modifier.fillMaxSize(), state.list) {
            items(size) { at ->
                if (at >= state.size) return@items
                val cells = state.cells(at)
                // Three white lines and three green ones, like the paper.
                Row(Modifier.height(high).background(if (at / 3 % 2 == 1) inks.bar else Color.Transparent)) {
                    Text(
                        "${state.row(at) + 1}", Modifier.width(numberWidth).fillMaxHeight().background(colors.surfaceContainerHigh).padding(8.dp, 7.dp), colors.onSurfaceVariant,
                        maxLines = 1, textAlign = TextAlign.End, style = MaterialTheme.typography.labelMedium,
                    )
                    Cells(visible) { i ->
                        val column = state.table.columns[i]
                        val value = cells.getOrNull(i)
                        val spoken = "${column.name}: ${value ?: "NULL"}"
                        Text(
                            value?.substringBefore('\n') ?: "NULL",
                            Modifier.background(if (state.marked?.contains(at to i) == true) inks.marked else Color.Transparent)
                                .combinedClickable(
                                    onLongClick = { state.marked = Marked(at, i) },
                                    onClick = { state.marked?.let { m -> state.marked = Marked(m.row, m.column, at, i) } ?: onCell(at, i) },
                                ).semantics { contentDescription = spoken }.padding(10.dp, 6.dp),
                            if (value == null) colors.outline else colors.onSurface, fontStyle = if (value == null) FontStyle.Italic else null, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            textAlign = if (column.kind == Kind.NUMBER) TextAlign.End else TextAlign.Start, style = style,
                        )
                    }
                }
            }
        }
    }
}
