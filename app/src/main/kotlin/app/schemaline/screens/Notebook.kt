package app.schemaline.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.schemaline.Block
import app.schemaline.LocalApp
import app.schemaline.LocalNav
import app.schemaline.R
import app.schemaline.Tab
import app.schemaline.data.TableOutput
import app.schemaline.data.TextOutput
import app.schemaline.ui.Empty
import app.schemaline.ui.Entry
import app.schemaline.ui.GridState
import app.schemaline.ui.IconAction
import app.schemaline.ui.Markdown
import app.schemaline.ui.Menu
import app.schemaline.ui.Page
import app.schemaline.ui.Prompt
import app.schemaline.ui.SqlField
import app.schemaline.ui.Typing
import app.schemaline.ui.rowHeight
import app.schemaline.ui.t
import java.io.IOException
import kotlinx.coroutines.launch

/** A notebook: cells of SQL with what they answered, and text between them. */
@Composable
fun NotebookPage(id: String) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val saved by app.store.saved.collectAsState()
    val draft = saved.drafts.find { it.id == id } ?: return
    val tab = remember(id) { app.tab(id) }
    val pad = tab.pad
    val link = app.links[draft.server]
    val server = rememberServer(draft)
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keeping = rememberKeeping(draft, "ipynb", "application/x-ipynb+json") { tab.written() }
    var place by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }

    /** The cell that is written in, for the suggestions. */
    var active by remember { mutableStateOf<Block?>(null) }
    fun run(blocks: List<Block>) = server { opened ->
        if (pad.busy) return@server
        keyboard?.hide()
        app.scope.launch { pad.run(tab, opened, blocks.toList()) }
    }
    LaunchedEffect(link, draft.database, tab.age) { if (link != null) try { tab.learn(link) } catch (_: IOException) { /* Typing works without suggestions, too. */ } }
    val where = listOfNotNull(saved.servers.find { it.id == draft.server }?.title, draft.database.ifEmpty { null }).joinToString(" · ").ifEmpty { t(R.string.no_server_yet) }
    Page(draft.title, where, onTitle = { place = true }, actions = {
        RunButton(t(R.string.run_all), pad.busy, true, tab::stop) { run(pad.blocks) }
        Menu(
            Entry(t(R.string.clear_results), R.drawable.ic_x, !pad.busy) { pad.clear() },
            Entry(t(R.string.save), R.drawable.ic_save, action = keeping.save),
            if (draft.uri != null) Entry(t(R.string.save_as), R.drawable.ic_files, action = keeping.saveAs) else null,
            Entry(t(R.string.to_script), R.drawable.ic_file_code) { app.run { nav.open(app.new(app.freeTitle(), pad.script(), draft.server, draft.database)) } },
            Entry(t(R.string.rename), R.drawable.ic_pencil) { naming = true },
        )
    }) { bars ->
        pad.broken?.let { return@Page Empty(R.drawable.ic_triangle_alert, t(R.string.not_a_notebook), it, Modifier.padding(bars)) }
        Column(Modifier.padding(bars).imePadding()) {
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(top = 4.dp, bottom = 48.dp)) {
                itemsIndexed(pad.blocks, { _, block -> block.id }) { i, block ->
                    Column {
                        if (block.code) CodeCell(tab, block, draft.title, !pad.busy, { active = block }, { run(listOf(block)) }) else TextCell(block)
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            TextButton({ pad.add(i + 1, true) }) { Text(t(R.string.add_sql)) }
                            TextButton({ pad.add(i + 1, false) }) { Text(t(R.string.add_text)) }
                            Box(Modifier.weight(1f))
                            Menu(
                                if (block.code) Entry(t(R.string.run_from_here), R.drawable.ic_play, !pad.busy) { run(pad.blocks.drop(i)) } else null,
                                if (block.code) Entry(t(R.string.open_as_query), R.drawable.ic_terminal) { app.run { nav.open(app.new(app.freeTitle(), block.text.text, draft.server, draft.database)) } } else null,
                                Entry(t(R.string.move_up), R.drawable.ic_arrow_up, i > 0) { pad.move(block, -1) },
                                Entry(t(R.string.move_down), R.drawable.ic_arrow_down, i < pad.blocks.size - 1) { pad.move(block, 1) },
                                Entry(t(if (block.code) R.string.make_text else R.string.make_sql), R.drawable.ic_refresh_cw, !pad.busy) { pad.turn(block) },
                                Entry(t(R.string.delete_cell), R.drawable.ic_trash_2, !pad.busy) { pad.remove(block) },
                            )
                        }
                    }
                }
                if (pad.blocks.isEmpty()) item {
                    Row(Modifier.padding(8.dp)) {
                        TextButton({ pad.add(0, true) }) { Text(t(R.string.add_sql)) }
                        TextButton({ pad.add(0, false) }) { Text(t(R.string.add_text)) }
                    }
                }
            }
            active?.takeIf { it in pad.blocks }?.let { block -> Typing(block.text, tab.names, tab.columns, { thing -> if (link != null) scope.launch { runCatching { tab.learn(link, thing) } } }) }
        }
    }
    if (place) PlaceSheet(draft) { place = false }
    if (naming) Prompt(t(R.string.rename), draft.title, t(R.string.save), { naming = false }) { app.store.change(draft.copy(title = it)) }
}

@Composable
private fun CodeCell(tab: Tab, block: Block, name: String, free: Boolean, onFocus: () -> Unit, onRun: () -> Unit) = Column {
    val app = LocalApp.current
    val saved by app.store.saved.collectAsState()
    var charting by remember { mutableStateOf<TableOutput?>(null) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceContainer), verticalAlignment = Alignment.Top) {
        if (block.run?.going == true) Box(Modifier.size(48.dp), Alignment.Center) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) }
        else IconAction(R.drawable.ic_play, t(R.string.run_cell), enabled = free && block.text.text.isNotBlank(), color = MaterialTheme.colorScheme.primary, onClick = onRun)
        SqlField(block.text, saved.settings, t(R.string.write_sql), Modifier.weight(1f).heightIn(48.dp, 320.dp).onFocusChanged { if (it.hasFocus) onFocus() }, numbers = false) { if (free) onRun() }
    }
    for (output in block.outputs) when (output) {
        is TextOutput -> SelectionContainer(Modifier.padding(24.dp, 6.dp)) { Text(output.text, color = if (output.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium) }
        is TableOutput -> ResultView(remember(output) { GridState(output.table) }, output.table.size, name, true, Modifier.height(68.dp + rowHeight() * (1 + output.table.size.coerceAtMost(8))).padding(horizontal = 12.dp), onChart = { charting = output })
    }
    charting?.let { output ->
        Dialog({ charting = null }, DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                val names = output.table.columns.map { it.name }
                Column {
                    IconAction(R.drawable.ic_x, t(R.string.close)) { charting = null }
                    Charting(output.table, null, name, tab.charts[names], Modifier.weight(1f)) { tab.charts[names] = it }
                }
            }
        }
    }
}

@Composable
private fun TextCell(block: Block) = Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
    if (block.writing) {
        val state = block.text
        OutlinedTextField(state.text, { state.replace(0, state.text.length, it) }, Modifier.fillMaxWidth(), placeholder = { Text(t(R.string.write_text)) }, minLines = 3)
        TextButton({ block.writing = false }, Modifier.align(Alignment.End), enabled = state.text.isNotBlank()) { Text(t(R.string.done)) }
    } else Markdown(block.text.text, Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = t(R.string.edit), role = Role.Button) { block.writing = true }.padding(12.dp, 6.dp))
}
