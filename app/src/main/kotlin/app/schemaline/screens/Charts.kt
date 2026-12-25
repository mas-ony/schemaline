package app.schemaline.screens

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.schemaline.LocalApp
import app.schemaline.R
import app.schemaline.Tab
import app.schemaline.data.CHART_ROWS
import app.schemaline.data.Chart
import app.schemaline.data.Choice
import app.schemaline.data.Run
import app.schemaline.data.Shape
import app.schemaline.data.Table
import app.schemaline.data.chart
import app.schemaline.data.fits
import app.schemaline.data.measures
import app.schemaline.data.most
import app.schemaline.data.suggest
import app.schemaline.ui.ChartView
import app.schemaline.ui.Choose
import app.schemaline.ui.Empty
import app.schemaline.ui.IconAction
import app.schemaline.ui.LocalInks
import app.schemaline.ui.Scrolling
import app.schemaline.ui.Small
import app.schemaline.ui.Waiting
import app.schemaline.ui.exact
import app.schemaline.ui.picture
import app.schemaline.ui.rememberPen
import app.schemaline.ui.t
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val Shape.title get() = when (this) {
    Shape.ROWS -> R.string.shape_rows
    Shape.BARS -> R.string.shape_bars
    Shape.LINE -> R.string.shape_line
    Shape.TIME -> R.string.shape_time
    Shape.POINTS -> R.string.shape_points
    Shape.PIE -> R.string.shape_pie
    Shape.RING -> R.string.shape_ring
    Shape.NUMBER -> R.string.shape_number
}

/** The chart of one of the results of a run. */
@Composable
fun ChartTab(tab: Tab, run: Run?, name: String) {
    if (run == null) return NoResult()
    run.beat
    if (run.tables.isEmpty()) return if (run.going) Waiting() else Empty(R.drawable.ic_chart_column, t(R.string.no_rows_for_chart))
    val chosen = minOf(tab.chosen, run.tables.size - 1)
    ResultPicker(run, chosen) { tab.chosen = it }
    val table = run.tables[chosen]
    val names = table.columns.map { it.name }
    // Rows that still come in would make the chart jump.
    if (run.going) Waiting() else Charting(table, tab.grid(table).rows, name, tab.charts[names]) { tab.charts[names] = it }
}

/** A chart with everything that can be chosen about it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Charting(table: Table, order: IntArray?, name: String, kept: Choice?, modifier: Modifier = Modifier, onChoose: (Choice) -> Unit) = Column(modifier.fillMaxSize()) {
    val choice = kept ?: remember(table) { table.suggest() } ?: return@Column Empty(R.drawable.ic_chart_column, t(R.string.no_numbers))
    val app = LocalApp.current
    val context = LocalContext.current
    val pen = rememberPen()
    val columns = table.columns
    val numbers = columns.indices.filter { columns[it].measures }
    @Composable
    fun title(i: Int) = columns[i].name.ifEmpty { t(R.string.no_name) }
    val fits = choice.shape.fits(choice.label?.let(columns::get)) && choice.values.isNotEmpty()
    val chart by produceState<Chart?>(null, table, choice, order) { value = if (fits) withContext(Dispatchers.Default) { table.chart(choice, order) } else null }
    var picked by remember(chart) { mutableStateOf<Int?>(null) }
    var labels by remember { mutableStateOf(false) }
    var values by remember { mutableStateOf(false) }
    val file = fileName(name) + ".png"
    fun png(image: Bitmap, out: java.io.OutputStream) = image.compress(Bitmap.CompressFormat.PNG, 100, out)
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val now = chart
        if (uri != null && now != null) app.run {
            app.write(uri) { png(picture(now, pen), it) }
            app.say(R.string.saved)
        }
    }

    Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
        for (shape in Shape.entries) FilterChip(shape == choice.shape, {
            // Some charts need a certain column below; the first that fits is taken.
            val label = if (shape.fits(choice.label?.let(columns::get))) choice.label else columns.indices.find { shape.fits(columns[it]) } ?: choice.label
            val left = choice.values.filter { it != label }.ifEmpty { numbers.filter { it != label }.take(1) }
            onChoose(choice.copy(shape = shape, label = label, values = left.take(shape.most)))
        }, { Text(t(shape.title)) })
    }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
            if (choice.shape != Shape.NUMBER) AssistChip({ labels = true }, { Text(t(if (choice.shape == Shape.TIME || choice.shape == Shape.POINTS) R.string.chart_across else R.string.chart_names, choice.label?.let { title(it) } ?: t(R.string.row_number))) })
            AssistChip({ values = true }, { Text(t(R.string.chart_values, if (choice.values.isEmpty()) "–" else choice.values.map { title(it) }.joinToString())) })
            if (choice.shape == Shape.LINE || choice.shape == Shape.TIME || choice.shape == Shape.POINTS) FilterChip(choice.zero, { onChoose(choice.copy(zero = !choice.zero)) }, { Text(t(R.string.from_zero)) })
        }
        if (choice.shape != Shape.NUMBER) {
            IconAction(R.drawable.ic_save, t(R.string.save_picture), enabled = chart != null) { save.launch(file) }
            IconAction(R.drawable.ic_share_2, t(R.string.share_picture), enabled = chart != null) {
                val now = chart ?: return@IconAction
                app.run {
                    val target = File(app.shared, file)
                    withContext(Dispatchers.Default) { target.outputStream().use { png(picture(now, pen), it) } }
                    share(context, target, "image/png")
                }
            }
        }
    }
    val now = chart
    if (!fits) Empty(R.drawable.ic_chart_column, t(if (choice.shape == Shape.TIME) R.string.needs_time else if (choice.shape == Shape.POINTS) R.string.needs_number else R.string.needs_values))
    else if (now == null) Waiting()
    else if (choice.shape == Shape.NUMBER) Scrolling {
        for (series in now.series) Column(Modifier.padding(16.dp, 12.dp)) {
            Text(series.name, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.titleMedium)
            Text(series.values.firstOrNull()?.let(::exact) ?: "NULL", style = MaterialTheme.typography.displayMedium)
        }
        if (table.size > 1) Small(t(R.string.first_row_only), Modifier.padding(16.dp, 4.dp))
    } else if (now.names.isEmpty() || now.series.all { s -> s.values.all { it == null } }) Empty(R.drawable.ic_chart_column, t(R.string.nothing_to_draw))
    else {
        // The numbers under the finger have a place of their own, so that the finger does not hide them and nothing moves.
        FlowRow(Modifier.fillMaxWidth().heightIn(min = 44.dp).background(MaterialTheme.colorScheme.surfaceContainer).padding(16.dp, 8.dp), Arrangement.spacedBy(16.dp), Arrangement.spacedBy(4.dp)) {
            val i = picked?.takeIf { it < now.names.size }
            if (i == null) Small(if (now.more) t(R.string.first_rows_only, CHART_ROWS) else t(R.string.touch_chart))
            else {
                Text(now.names[i].ifEmpty { t(R.string.other_parts) }, style = MaterialTheme.typography.titleSmall)
                for ((n, series) in now.series.withIndex()) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (now.series.size > 1) Box(Modifier.size(10.dp).background(LocalInks.current.series[n], RoundedCornerShape(3.dp)))
                    Text(listOf(if (now.series.size > 1) series.name + ":" else "", series.values[i]?.let(::exact) ?: "NULL").joinToString(" ").trim(), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        val top = now.names.indices.filter { now.series[0].values[it] != null }.maxByOrNull { now.series[0].values[it]!! } ?: 0
        val spoken = t(R.string.chart_spoken, t(choice.shape.title), now.title, now.names.size, now.names[top].ifEmpty { t(R.string.other_parts) }, now.series[0].values[top]?.let(::exact).orEmpty())
        ChartView(now, pen, spoken, picked, Modifier.weight(1f).fillMaxWidth().padding(16.dp, 12.dp)) { picked = it }
    }

    if (labels) Choose(t(if (choice.shape == Shape.TIME || choice.shape == Shape.POINTS) R.string.lower_axis else R.string.names), (if (choice.shape == Shape.TIME || choice.shape == Shape.POINTS) emptyList() else listOf(null to t(R.string.row_number))) + columns.indices.filter { choice.shape.fits(columns[it]) }.map { it to title(it) }, choice.label, { labels = false }) { label ->
        onChoose(choice.copy(label = label, values = choice.values.filter { it != label || choice.shape != Shape.POINTS }))
    }
    if (values) {
        val many = choice.shape.most > 1
        if (!many) Choose(t(R.string.values), numbers.map { it to title(it) }, choice.values.firstOrNull(), { values = false }) { onChoose(choice.copy(values = listOf(it))) }
        else AlertDialog({ values = false }, { TextButton({ values = false }) { Text(t(R.string.done)) } }, title = { Text(t(R.string.values)) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (i in numbers) {
                    val on = i in choice.values
                    val free = on || choice.values.size < choice.shape.most
                    Row(Modifier.fillMaxWidth().toggleable(on, free, Role.Checkbox) { onChoose(choice.copy(values = if (on) choice.values - i else (choice.values + i).sorted())) }.padding(vertical = 10.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
                        Checkbox(on, null, enabled = free)
                        Text(title(i))
                    }
                }
                Small(t(R.string.most_values, choice.shape.most))
            }
        })
    }
}
