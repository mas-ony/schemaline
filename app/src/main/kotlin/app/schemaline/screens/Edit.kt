package app.schemaline.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.schemaline.LocalApp
import app.schemaline.R
import app.schemaline.Route
import app.schemaline.data.Field
import app.schemaline.data.Rows
import app.schemaline.data.Sheet
import app.schemaline.data.Table
import app.schemaline.data.delete
import app.schemaline.data.fill
import app.schemaline.data.insert
import app.schemaline.data.query
import app.schemaline.data.sheet
import app.schemaline.data.update
import app.schemaline.tds.Kind
import app.schemaline.ui.Confirm
import app.schemaline.ui.Entry
import app.schemaline.ui.Grid
import app.schemaline.ui.GridState
import app.schemaline.ui.IconAction
import app.schemaline.ui.Menu
import app.schemaline.ui.Page
import app.schemaline.ui.Scrolling
import app.schemaline.ui.Small
import app.schemaline.ui.count
import app.schemaline.ui.plain
import app.schemaline.ui.t
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.launch

/** A longer value would make the keyboard stand still, so it can only be read. */
private const val LONGEST_TEXT = 50_000

/** The rows of a table with the changes that were made here. */
private class Changed(val rows: Rows) : Table {
    val new = HashMap<Int, Array<String?>>()
    override val columns get() = rows.columns
    override val size get() = rows.size
    override val closed get() = rows.closed
    override fun get(row: Int, most: Int) = new[row] ?: rows.get(row, most)
}

/** What the page holds: the table, its rows, and which of them are gone. */
private class Work(val sheet: Sheet, val table: Changed) : Closeable {
    val state = GridState(table)
    override fun close() = table.rows.close()
}

private class Asking(val most: Int, val where: String, val order: String)

/** Changing the rows of a table. Each row is saved on its own. */
@Composable
fun EditPage(route: Route.Rows) {
    val app = LocalApp.current
    var most by rememberSaveable { mutableIntStateOf(200) }
    var where by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf("") }
    var asking by remember { mutableStateOf(Asking(most, where, order)) }
    var filtering by remember { mutableStateOf(false) }
    val work = ask(route.link, route.database, "rows") {
        val sheet = sheet(route.thing)
        Work(sheet, Changed(fill(sheet.query(asking.most, asking.where, asking.order)) { Rows(File(app.results, UUID.randomUUID().toString()), it) }))
    }
    var row by remember { mutableStateOf<Int?>(null) }
    var form by remember { mutableStateOf(false) }
    val now = work.value
    if (form && now != null) return RowForm(now.sheet, row?.let { now.table.get(it) }, { form = false }, { values ->
        val at = row
        if (at == null) {
            now.table.rows.add(route.link.ask(route.database) { insert(now.sheet, values) })
            now.state.rows?.let { now.state.rows = it + (now.table.size - 1) }
        } else {
            now.table.new[at] = route.link.ask(route.database) { update(now.sheet, now.table.get(at), values) }
            now.state.forget(at)
        }
        app.say(R.string.row_saved)
    }) {
        val at = row!!
        route.link.ask(route.database) { delete(now.sheet, now.table.get(at)) }
        now.state.rows = (now.state.rows ?: IntArray(now.table.size) { it }).filter { it != at }.toIntArray()
        app.say(R.string.row_deleted)
    }

    fun again() {
        // The old rows leave the phone only when the new ones are there.
        val old = work.value
        asking = Asking(most, where, order)
        work.value = null
        old?.close()
        work.again()
    }
    Page(route.thing.label, t(R.string.edit_rows), actions = {
        IconAction(R.drawable.ic_funnel, t(R.string.filter_rows), color = if (where.isEmpty() && order.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary) { filtering = true }
        IconAction(R.drawable.ic_refresh_cw, t(R.string.refresh)) { again() }
        if (now?.sheet?.editable == true) IconAction(R.drawable.ic_plus, t(R.string.new_row)) { row = null; form = true }
    }) { bars ->
        Column(Modifier.padding(bars)) {
            Answer(work) { w ->
                val size = w.state.size
                Column {
                    if (!w.sheet.editable) Text(t(R.string.no_key), Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.tertiaryContainer).padding(16.dp, 10.dp), MaterialTheme.colorScheme.onTertiaryContainer, style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.padding(16.dp, 8.dp)) { Small(if (w.table.rows.size >= asking.most) t(R.string.first_rows, plain(asking.most.toLong())) else count(R.plurals.rows, size)) }
                    if (w.sheet.editable) Grid(w.state, size, Modifier.weight(1f)) { at, _ -> row = w.state.row(at); form = true }
                    else ResultView(w.state, size, route.thing.name, true, Modifier.weight(1f))
                }
            }
        }
    }
    if (filtering) FilterDialog(where, order, most, { filtering = false }) { newWhere, newOrder, newMost ->
        where = newWhere
        order = newOrder
        most = newMost
        again()
    }
}

/** Which rows to edit, in the words of SQL. */
@Composable
private fun FilterDialog(where: String, order: String, most: Int, onClose: () -> Unit, onDone: (String, String, Int) -> Unit) {
    var newWhere by remember { mutableStateOf(where) }
    var newOrder by remember { mutableStateOf(order) }
    var newMost by remember { mutableIntStateOf(most) }
    app.schemaline.ui.Sheet(onClose, t(R.string.filter_rows)) {
        app.schemaline.ui.Field("WHERE", newWhere, { newWhere = it }, hint = t(R.string.where_hint))
        app.schemaline.ui.Field("ORDER BY", newOrder, { newOrder = it }, hint = t(R.string.order_hint), last = true)
        Row(Modifier.padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp)) { for (n in listOf(200, 1_000, 10_000)) FilterChip(n == newMost, { newMost = n }, { Text(t(R.string.up_to_rows, plain(n.toLong()))) }) }
        Button({ onClose(); onDone(newWhere.trim(), newOrder.trim(), newMost) }, Modifier.padding(16.dp, 8.dp)) { Text(t(R.string.show)) }
    }
}

/** One row as a form. [old] is null for a new one. */
@Composable
private fun RowForm(sheet: Sheet, old: Array<String?>?, onClose: () -> Unit, onSave: suspend (Map<Int, String?>) -> Unit, onDelete: suspend () -> Unit) {
    val app = LocalApp.current

    // Only what the user touched goes to the server, so that a new row gets its defaults and an old one keeps what others changed.
    val values = remember { mutableStateMapOf<Int, String?>() }
    // Asked when it is needed: what was typed a moment ago counts, too.
    fun changes() = values.filter { (i, value) -> old == null || value != old[i] }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val close = { if (busy) Unit else if (changes().isEmpty()) onClose() else leaving = true }
    BackHandler(onBack = close)
    fun work(what: suspend () -> Unit) {
        busy = true
        error = null
        // It goes on when the page is left, and the page is told when it is still there.
        app.scope.launch {
            try {
                what()
                onClose()
            } catch (e: IOException) {
                error = app.why(e)
            }
            busy = false
        }
    }
    Page(t(if (old == null) R.string.new_row else R.string.edit_row), sheet.thing.label, onBack = close, actions = {
        TextButton({ work { onSave(changes()) } }, enabled = !busy && (old == null || changes().isNotEmpty())) { Text(t(R.string.save)) }
        if (old != null) Menu(Entry(t(R.string.delete_row), R.drawable.ic_trash_2, !busy) { deleting = true })
    }) { bars ->
        Scrolling(Modifier.padding(bars).imePadding()) {
            error?.let { Text(it, Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(16.dp, 10.dp), MaterialTheme.colorScheme.onErrorContainer) }
            for ((i, field) in sheet.fields.withIndex()) if (!field.fixed || old != null) FieldRow(field, if (i in values) values[i] else old?.get(i), old == null && i !in values, !busy) { values[i] = it }
        }
    }
    if (leaving) Confirm(t(R.string.leave_question), t(R.string.discard), t(R.string.leave_hint), { leaving = false }, onClose)
    if (deleting) Confirm(t(R.string.delete_row_question), t(R.string.delete), t(R.string.delete_row_hint), { deleting = false }) { work(onDelete) }
}

/** A value of a row. [untouched] ones of a new row are left to the server. */
@Composable
private fun FieldRow(field: Field, value: String?, untouched: Boolean, enabled: Boolean, onChange: (String?) -> Unit) {
    val long = (value?.length ?: 0) > LONGEST_TEXT
    val free = enabled && !field.fixed && !long
    val hint = listOfNotNull(
        field.type.ifEmpty { null }, if (field.key) t(R.string.mark_primary) else null, if (field.fixed) t(R.string.fills_itself) else null, if (long) t(R.string.too_long_to_edit) else null,
        if (untouched && !field.fixed) t(if (field.automatic) R.string.default_value else if (field.nullable) R.string.stays_null else R.string.needed) else null,
    ).joinToString(" · ")
    Row(Modifier.padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
        if (field.bit && free) Column(Modifier.weight(1f)) {
            Text(field.name, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (option in listOf("1", "0")) FilterChip(value == option, { onChange(option) }, { Text(t(if (option == "1") R.string.yes else R.string.no)) }) }
            Small(hint)
        } else OutlinedTextField(
            if (long) value!!.take(500) + "…" else value.orEmpty(), onChange, Modifier.weight(1f), free, label = { Text(field.name) }, supportingText = { Text(hint) }, singleLine = !field.long && value?.contains('\n') != true, maxLines = 8,
            placeholder = { if (value == null && !untouched) Text("NULL") },
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = field.kind == Kind.TEXT, keyboardType = if (field.kind == Kind.NUMBER) KeyboardType.DecimalSigned else KeyboardType.Text),
        )
        if (field.nullable && free) FilterChip(value == null && !untouched, { onChange(if (value == null && !untouched) "" else null) }, { Text("NULL") }, Modifier.padding(top = 12.dp))
    }
}
