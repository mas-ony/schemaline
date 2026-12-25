package app.schemaline.screens

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import app.schemaline.LocalApp
import app.schemaline.R
import app.schemaline.Schemaline
import app.schemaline.data.Condition
import app.schemaline.data.EXCEL_ROWS
import app.schemaline.data.Format
import app.schemaline.data.How
import app.schemaline.data.SORT_LIMIT
import app.schemaline.data.Sorting
import app.schemaline.data.Summary
import app.schemaline.data.arrange
import app.schemaline.data.export
import app.schemaline.data.summary
import app.schemaline.data.takes
import app.schemaline.tds.Kind
import app.schemaline.ui.Grid
import app.schemaline.ui.GridState
import app.schemaline.ui.IconAction
import app.schemaline.ui.ItemRow
import app.schemaline.ui.Marked
import app.schemaline.ui.Sheet
import app.schemaline.ui.Small
import app.schemaline.ui.count
import app.schemaline.ui.plain
import app.schemaline.ui.t
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.io.StringWriter
import javax.xml.transform.OutputKeys
import javax.xml.transform.TransformerFactory
import javax.xml.transform.stream.StreamResult
import javax.xml.transform.stream.StreamSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** The clipboard takes about a megabyte; more makes Android stop the app. */
private const val CLIPBOARD = 400_000

/** Copies a text, or tells that it is too long. */
@Composable
fun rememberCopy(): (String) -> Unit {
    val app = LocalApp.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    return { text -> if (text.length > CLIPBOARD) app.say(R.string.too_long_to_copy) else scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("SQL", text))) } }
}

/** Android stops an app that hands over much more than this as a text. */
private const val SHARED = 100_000

/** Hands a text to another app, a long one as a file with this [name]. */
fun share(app: Schemaline, context: Context, text: String, name: String) = app.run {
    if (text.length > SHARED) {
        val file = File(app.shared, name)
        withContext(Dispatchers.IO) { file.writeText(text) }
        // Apps that take only the letters of a text, such as those for SMS, must not be offered a file.
        share(context, file, "application/octet-stream")
    } else context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
}

fun share(context: Context, file: File, mime: String) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    context.startActivity(Intent.createChooser(send, null))
}

/** A name for a file, without the signs that file systems do not like. */
fun fileName(title: String) = title.removeSuffix(".sql").removeSuffix(".ipynb").replace(Regex("[^\\p{L}\\p{N} ._()-]"), "_").trim().take(80).ifEmpty { "result" }

/** A result with what can be done with it. [settled] says that no more rows will come. */
@Composable
fun ResultView(state: GridState, size: Int, name: String, settled: Boolean, modifier: Modifier = Modifier, onChart: (() -> Unit)? = null, onCell: ((Int, Int) -> Unit)? = null) = Column(modifier) {
    val app = LocalApp.current
    val table = state.table
    var cell by remember(state) { mutableStateOf<Pair<Int, Int>?>(null) }
    var column by remember(state) { mutableStateOf<Int?>(null) }
    var exporting by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state, settled) { state.measure() }
    LaunchedEffect(state, state.sorting, state.conditions, settled) {
        if (state.sorting == null && state.conditions.isEmpty()) state.rows = null
        else if (settled) state.rows = withContext(Dispatchers.Default) { table.arrange(state.sorting, state.conditions) }
        state.marked = null
    }
    val shown = state.rows?.size ?: size
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Small(if (state.rows != null && shown != size) t(R.string.rows_of, plain(shown.toLong()), plain(size.toLong())) else count(R.plurals.rows, size), Modifier.weight(1f))
        if (state.conditions.isNotEmpty() || state.sorting != null) TextButton({ state.conditions = emptyList(); state.sorting = null }) { Text(t(R.string.show_all)) }
        if (onChart != null) IconAction(R.drawable.ic_chart_column, t(R.string.chart), enabled = size > 0, onClick = onChart)
        IconAction(R.drawable.ic_save, t(R.string.save_or_share), enabled = settled) { exporting = true }
    }
    Grid(state, shown, Modifier.weight(1f), onTitle = { if (!settled) app.say(R.string.wait_for_rows) else if (size > SORT_LIMIT) app.say(R.string.too_many_to_sort, plain(SORT_LIMIT.toLong())) else column = it }) { row, i -> if (onCell == null) cell = row to i else onCell(row, i) }
    state.marked?.let { MarkedBar(state, it) }

    cell?.let { (row, i) -> if (row < state.size) CellSheet(state, row, i) { cell = null } }
    column?.let { ColumnSheet(state, it) { column = null } }
    if (exporting) ExportSheet(state, name) { exporting = false }
}

/** What the marked cells add up to, and copying them. */
@Composable
private fun MarkedBar(state: GridState, marked: Marked) {
    val copy = rememberCopy()
    val scope = rememberCoroutineScope()
    val table = state.table
    val much = marked.size > 200_000
    val sum by produceState<Summary?>(null, state, marked) {
        value = if (much) null else withContext(Dispatchers.Default) {
            val numeric = marked.columns.all { table.columns[it].kind == Kind.NUMBER }
            summary(marked.rows.asSequence().flatMap { at -> table.get(state.row(at)).slice(marked.columns) }.asIterable(), if (numeric) Kind.NUMBER else Kind.TEXT)
        }
    }
    fun copy(titles: Boolean) {
        scope.launch {
            copy(withContext(Dispatchers.Default) {
                buildString {
                    if (titles) marked.columns.joinTo(this, "\t", postfix = "\n") { table.columns[it].name }
                    for (at in marked.rows) {
                        table.get(state.row(at)).slice(marked.columns).joinTo(this, "\t", postfix = "\n") { (it ?: "NULL").replace(Regex("[\t\r\n]+"), " ") }
                        // It is too long already, and the rest may not even fit in the memory.
                        if (length > CLIPBOARD + 1) break
                    }
                }.removeSuffix("\n")
            })
            state.marked = null
        }
    }
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiaryContainer).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        val parts = listOfNotNull(
            count(R.plurals.cells, marked.size.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()), sum?.sum?.let { t(R.string.sum_is, it.toPlainString()) }, sum?.average?.let { t(R.string.average_is, it.toPlainString()) },
            sum?.let { t(R.string.distinct_is, plain(it.distinct.toLong())) }, sum?.takeIf { it.nulls > 0 }?.let { t(R.string.nulls_is, plain(it.nulls.toLong())) },
        )
        Text(parts.joinToString(" · "), Modifier.weight(1f).padding(vertical = 8.dp), MaterialTheme.colorScheme.onTertiaryContainer, style = MaterialTheme.typography.bodyMedium)
        IconAction(R.drawable.ic_copy, t(R.string.copy)) { copy(false) }
        IconAction(R.drawable.ic_table_2, t(R.string.copy_with_titles)) { copy(true) }
        IconAction(R.drawable.ic_x, t(R.string.unmark)) { state.marked = null }
    }
}

/** JSON and XML with a line for each part, when the value is that. */
fun pretty(value: String): String? = try {
    when (value.trimStart().firstOrNull()) {
        '{', '[' -> Json { prettyPrint = true }.let { it.encodeToString(JsonElement.serializer(), it.parseToJsonElement(value)) }
        '<' -> StringWriter().also { out ->
            TransformerFactory.newInstance().newTransformer().apply {
                setOutputProperty(OutputKeys.INDENT, "yes")
                setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes")
                setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2")
            }.transform(StreamSource(StringReader(value)), StreamResult(out))
        }.toString()
        else -> null
    }
} catch (_: Exception) {
    null
}

/** How much of a value is shown at once. */
private const val VALUE_SHOWN = 50_000

/** A cell in full, or its whole row, one value below the other. */
@Composable
private fun CellSheet(state: GridState, at: Int, i: Int, onClose: () -> Unit) {
    val copy = rememberCopy()
    val app = LocalApp.current
    val context = LocalContext.current
    var whole by remember { mutableStateOf(false) }
    val columns = state.table.columns
    val read by produceState<Pair<Array<String?>, String?>?>(null, state, at) {
        withContext(Dispatchers.Default) {
            val row = state.table.get(state.row(at))
            value = row to row[i]
            // A long document takes seconds. Until then it stands there as it came.
            value = row to row[i]?.let { pretty(it) ?: it }
        }
    }
    Sheet(onClose, columns[i].name.ifEmpty { t(R.string.no_name) }) {
        Row(Modifier.padding(16.dp, 0.dp), Arrangement.spacedBy(8.dp)) {
            FilterChip(!whole, { whole = false }, { Text(t(R.string.value)) })
            FilterChip(whole, { whole = true }, { Text(t(R.string.whole_row, state.row(at) + 1)) })
        }
        val (values, shown) = read ?: return@Sheet
        if (whole) for ((n, column) in columns.withIndex()) ItemRow(column.name.ifEmpty { t(R.string.no_name) }, (values[n] ?: "NULL").let { if (it.length > 500) it.take(500) + "…" else it }) { copy(values[n].orEmpty()) }
        else {
            val value = values[i]
            Small(columns[i].type, Modifier.padding(16.dp, 8.dp))
            SelectionContainer(Modifier.padding(16.dp, 4.dp)) { Text((shown ?: "NULL").let { if (it.length > VALUE_SHOWN) it.take(VALUE_SHOWN) + "…" else it }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium) }
            Row(Modifier.padding(16.dp, 12.dp), Arrangement.spacedBy(8.dp)) {
                Button({ copy(value.orEmpty()); onClose() }, enabled = value != null) { Text(t(R.string.copy)) }
                OutlinedButton({ share(app, context, value.orEmpty(), fileName(columns[i].name) + ".txt") }, enabled = value != null) { Text(t(R.string.share)) }
                TextButton({ state.marked = Marked(at, i); onClose() }) { Text(t(R.string.mark)) }
            }
        }
    }
}

/** Sorting, filtering and adding up one column. */
@Composable
private fun ColumnSheet(state: GridState, i: Int, onClose: () -> Unit) {
    val column = state.table.columns[i]
    val copy = rememberCopy()
    val now = state.conditions.find { it.column == i }
    var how by remember { mutableStateOf(now?.how ?: if (column.kind == Kind.NUMBER) How.IS else How.CONTAINS) }
    var text by remember { mutableStateOf(now?.text.orEmpty()) }
    val sum by produceState<Summary?>(null, state) { value = withContext(Dispatchers.Default) { summary((0 until state.size).asSequence().map { state.table.get(state.row(it))[i] }.asIterable(), column.kind) } }
    fun filter(condition: Condition?) {
        state.conditions = state.conditions.filter { it.column != i } + listOfNotNull(condition)
        onClose()
    }
    Sheet(onClose, column.name.ifEmpty { t(R.string.no_name) }) {
        Small(column.type, Modifier.padding(16.dp, 0.dp))
        for ((label, icon, sorting) in listOf(Triple(R.string.sort_up, R.drawable.ic_arrow_up, Sorting(i, false)), Triple(R.string.sort_down, R.drawable.ic_arrow_down, Sorting(i, true)))) ItemRow(t(label), icon = icon) {
            state.sorting = sorting
            onClose()
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
            for ((option, label) in listOf(How.CONTAINS to R.string.contains, How.IS to R.string.is_equal, How.IS_NOT to R.string.is_not, How.MORE to R.string.is_more, How.LESS to R.string.is_less, How.EMPTY to R.string.is_null, How.FILLED to R.string.is_not_null))
                FilterChip(how == option, { how = option }, { Text(t(label)) })
        }
        val needs = how != How.EMPTY && how != How.FILLED
        val wrong = needs && text.isNotEmpty() && !column.kind.takes(how, text)
        if (needs) OutlinedTextField(
            text, { text = it }, Modifier.fillMaxWidth().padding(16.dp, 4.dp), label = { Text(t(R.string.value)) }, supportingText = if (wrong) ({ Text(t(R.string.not_a_number)) }) else null, isError = wrong,
            singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        )
        Row(Modifier.padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
            Button({ filter(Condition(i, how, if (column.kind == Kind.NUMBER) text.trim() else text)) }, enabled = !needs || text.isNotEmpty() && !wrong) { Text(t(R.string.filter)) }
            if (now != null) OutlinedButton({ filter(null) }) { Text(t(R.string.remove_filter)) }
        }
        sum?.let { s ->
            Fact(t(R.string.values), plain((s.count - s.nulls).toLong()))
            Fact("NULL", plain(s.nulls.toLong()))
            Fact(t(R.string.distinct), plain(s.distinct.toLong()))
            for ((label, value) in listOf(R.string.sum to s.sum?.toPlainString(), R.string.average to s.average?.toPlainString(), R.string.least to s.least, R.string.most to s.most)) if (value != null) Fact(t(label), value.take(200))
        }
        ItemRow(t(R.string.copy_title), icon = R.drawable.ic_copy) { copy(column.name); onClose() }
    }
}

@Composable
private fun ExportSheet(state: GridState, name: String, onClose: () -> Unit) {
    val app = LocalApp.current
    val context = LocalContext.current
    val copy = rememberCopy()
    var format by remember { mutableStateOf(Format.CSV) }
    val file = fileName(name) + "." + format.extension
    val many = format == Format.EXCEL && state.size > EXCEL_ROWS
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(format.mime)) { uri ->
        if (uri != null) app.run {
            app.write(uri) { state.table.export(format, it, state.rows) }
            app.say(R.string.saved)
        }
        onClose()
    }
    Sheet(onClose, t(R.string.save_or_share)) {
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
            for (option in Format.entries) FilterChip(format == option, { format = option }, { Text(if (option == Format.EXCEL) "Excel" else if (option == Format.MARKDOWN) "Markdown" else option.name) })
        }
        Small(if (many) t(R.string.too_many_for_excel, plain(EXCEL_ROWS.toLong())) else t(if (state.rows == null) R.string.export_hint else R.string.export_filtered_hint, plain(state.size.toLong())), Modifier.padding(16.dp, 8.dp))
        ItemRow(t(R.string.save_file), file, R.drawable.ic_save) { if (!many) save.launch(file) }
        ItemRow(t(R.string.share), icon = R.drawable.ic_share_2) {
            if (!many) app.run {
                val target = File(app.shared, file)
                withContext(Dispatchers.IO) { target.outputStream().buffered().use { state.table.export(format, it, state.rows) } }
                share(context, target, format.mime)
                onClose()
            }
        }
        if (format != Format.EXCEL) ItemRow(t(R.string.copy), icon = R.drawable.ic_copy) {
            app.run {
                val text = object : ByteArrayOutputStream() {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        // No letter has more than three bytes, so this is too long in any case.
                        if (size() + len > CLIPBOARD * 3) throw IOException(app.context.getString(R.string.too_long_to_copy))
                        super.write(b, off, len)
                    }
                }
                copy(withContext(Dispatchers.IO) { text.also { state.table.export(format, it, state.rows) }.toString("UTF-8") })
                onClose()
            }
        }
    }
}
