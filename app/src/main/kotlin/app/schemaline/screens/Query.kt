package app.schemaline.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.schemaline.LocalApp
import app.schemaline.LocalConnector
import app.schemaline.LocalNav
import app.schemaline.LocalWide
import app.schemaline.R
import app.schemaline.data.Cell
import app.schemaline.data.Counted
import app.schemaline.data.Draft
import app.schemaline.data.Link
import app.schemaline.data.Mode
import app.schemaline.data.Notebook
import app.schemaline.data.Run
import app.schemaline.data.Said
import app.schemaline.data.Server
import app.schemaline.data.databases
import app.schemaline.sql.SNIPPETS
import app.schemaline.sql.batches
import app.schemaline.sql.follow
import app.schemaline.sql.format
import app.schemaline.sql.statementAt
import app.schemaline.ui.Confirm
import app.schemaline.ui.Empty
import app.schemaline.ui.Entry
import app.schemaline.ui.ItemRow
import app.schemaline.ui.Menu
import app.schemaline.ui.Page
import app.schemaline.ui.Prompt
import app.schemaline.ui.Sheet
import app.schemaline.ui.Small
import app.schemaline.ui.SqlField
import app.schemaline.ui.Typing
import app.schemaline.ui.Waiting
import app.schemaline.ui.count
import app.schemaline.ui.t
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val SQL = 0
private const val RESULTS = 1
private const val MESSAGES = 2
private const val CHART = 3
private const val PLAN = 4

/** Does [then] with the server of an open query or notebook, and asks for one when it has none. */
@Composable
fun rememberServer(draft: Draft): (then: (Link) -> Unit) -> Unit {
    val app = LocalApp.current
    val connector = LocalConnector.current
    val saved by app.store.saved.collectAsState()
    var waiting by remember { mutableStateOf<((Link) -> Unit)?>(null) }
    fun use(server: Server, then: (Link) -> Unit) = connector.open(server) { link ->
        // Another server does not have the same databases.
        val now = app.store.saved.value.drafts.find { it.id == draft.id } ?: draft
        if (now.server != server.id || now.database.isEmpty()) app.store.change(now.copy(server = server.id, database = link.home))
        then(link)
    }
    waiting?.let { then -> ServerSheet(saved.servers, { waiting = null }) { server -> waiting = null; use(server, then) } }
    return { then -> saved.servers.find { it.id == draft.server }?.let { use(it, then) } ?: run { waiting = then } }
}

@Composable
private fun ServerSheet(servers: List<Server>, onClose: () -> Unit, onPick: (Server) -> Unit) = Sheet(onClose, t(R.string.pick_server)) {
    val nav = LocalNav.current
    for (server in servers.sortedByDescending { it.used }) ItemRow(server.title, "${server.user} · ${server.address}", R.drawable.ic_server) { onPick(server) }
    ItemRow(t(R.string.add_server), icon = R.drawable.ic_plus) {
        onClose()
        nav.go(app.schemaline.Route.Form(Server("")))
    }
}

/** Where an open query goes: its database, or another server. */
@Composable
fun PlaceSheet(draft: Draft, onClose: () -> Unit) {
    val app = LocalApp.current
    val saved by app.store.saved.collectAsState()
    val connector = LocalConnector.current
    val link = app.links[draft.server]
    var other by remember { mutableStateOf(link == null) }
    val ending = rememberEnding()
    if (other || link == null) return ServerSheet(saved.servers, onClose) { server ->
        ending(app.tab(draft.id).unfinished) {
            onClose()
            app.tab(draft.id).disconnect()
            connector.open(server) { app.store.change(draft.copy(server = server.id, database = it.home)) }
        }
    }
    val databases = ask(link, "", "databases ${draft.server}") { databases() }
    // A script may have made one since the last time.
    LaunchedEffect(databases) { if (databases.done >= 0) databases.again() }
    Sheet(onClose, t(R.string.database)) {
        ItemRow(t(R.string.other_server), icon = R.drawable.ic_server) { other = true }
        Answer(databases) { all ->
            for (d in all.filter { it.online }.sortedBy { it.system }) ItemRow(d.name, icon = if (d.name == draft.database) R.drawable.ic_check else R.drawable.ic_database) {
                app.store.change(draft.copy(database = d.name))
                onClose()
            }
        }
    }
}

/** Saves the text of a draft in a file, the one that it came from or a new one, and shares it. */
class Keeping(val save: () -> Unit, val saveAs: () -> Unit)

@Composable
fun rememberKeeping(draft: Draft, extension: String, mime: String, text: () -> String): Keeping {
    val app = LocalApp.current
    fun put(uri: android.net.Uri, title: String?) = app.run {
        val now = text()
        app.write(uri) { it.write(now.toByteArray()) }
        app.store.saved.value.drafts.find { it.id == draft.id }?.let { app.store.change(it.copy(uri = uri.toString(), saved = now.hashCode(), title = title ?: it.title)) }
        app.say(R.string.saved)
    }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        if (uri != null) {
            runCatching { app.context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
            app.run { put(uri, app.nameOf(uri)) }
        }
    }
    val saveAs = { create.launch("${fileName(draft.title)}.$extension") }
    var newer by remember { mutableStateOf<android.net.Uri?>(null) }
    newer?.let { uri -> Confirm(t(R.string.newer_question), t(R.string.replace), t(R.string.newer_hint), { newer = null }) { put(uri, null) } }
    val save = { uri: android.net.Uri ->
        app.run {
            // One that cannot be read any more may have become something else, such as a large export.
            val there = try { app.script(uri, draft.notebook) } catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }
            if (there != null && (there.hashCode() == draft.saved || there == text())) put(uri, null) else newer = uri
        }
    }
    return Keeping({ draft.uri?.let { save(android.net.Uri.parse(it)) } ?: saveAs() }, saveAs)
}

/** Runs what is on a page, and stops it while it is [going]. */
@Composable
fun RunButton(label: String, going: Boolean, enabled: Boolean, onStop: () -> Unit, onRun: () -> Unit) = Button(
    if (going) onStop else onRun, enabled = going || enabled, contentPadding = PaddingValues(12.dp, 0.dp),
    colors = if (going) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(),
) {
    Icon(painterResource(if (going) R.drawable.ic_square else R.drawable.ic_play), null, Modifier.size(16.dp))
    Text(if (going) t(R.string.stop) else label, Modifier.padding(start = 6.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueryPage(id: String) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val saved by app.store.saved.collectAsState()
    val draft = saved.drafts.find { it.id == id } ?: return
    val tab = remember(id) { app.tab(id) }
    val state = tab.sql
    val run = tab.run
    val link = app.links[draft.server]
    val server = rememberServer(draft)
    val keyboard = LocalSoftwareKeyboardController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keeping = rememberKeeping(draft, "sql", "application/sql") { state.text }
    var page by rememberSaveable { mutableIntStateOf(if (run == null) SQL else RESULTS) }
    var place by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var snippets by remember { mutableStateOf(false) }
    val wide = LocalWide.current

    fun start(mode: Mode, script: String, line: Int) = server {
        if (tab.run?.going == true) return@server
        keyboard?.hide()
        tab.start(it, mode, script, line)
        page = when (mode) { Mode.CHECK -> page; Mode.PLAN_ONLY -> PLAN; else -> RESULTS }
    }
    fun start(mode: Mode = if (tab.plan) Mode.RUN_WITH_PLAN else Mode.RUN) {
        val part = state.selected
        if (part.isNotBlank()) start(mode, part, state.text.take(state.start).count { it == '\n' }) else if (state.text.isNotBlank()) start(mode, state.text, 0)
    }

    // The names for the suggestions come as soon as the server is open.
    LaunchedEffect(link, draft.database, tab.age) { if (link != null) try { tab.learn(link) } catch (_: IOException) { /* Typing works without suggestions, too. */ } }
    if (run != null) LaunchedEffect(run, run.going) {
        // Not again when this page comes back.
        if (run.going || run.told) return@LaunchedEffect
        run.told = true
        when (run.mode) {
            Mode.CHECK -> if (run.errors > 0) page = MESSAGES else app.say(R.string.no_mistakes)
            Mode.PLAN_ONLY -> if (run.plans.isEmpty()) page = MESSAGES
            else -> if (run.tables.isEmpty() && page != SQL) page = MESSAGES
        }
    }
    val where = listOfNotNull(saved.servers.find { it.id == draft.server }?.title, draft.database.ifEmpty { null }).joinToString(" · ").ifEmpty { t(R.string.no_server_yet) }
    Page(draft.title, where, onTitle = { place = true }, actions = {
        RunButton(t(if (state.start != state.end) R.string.run_selection else R.string.run), run?.going == true, state.text.isNotBlank(), tab::stop) { start() }
        val still = run?.going != true
        Menu(
            Entry(t(R.string.run_statement), R.drawable.ic_play, still) { statementAt(state.text, state.start)?.let { start(if (tab.plan) Mode.RUN_WITH_PLAN else Mode.RUN, state.text.substring(it), state.text.take(it.first).count { c -> c == '\n' }) } },
            Entry(t(R.string.show_plan), R.drawable.ic_workflow, still) { start(Mode.PLAN_ONLY) },
            Entry(t(R.string.run_with_plan), checked = tab.plan) { tab.plan = !tab.plan },
            Entry(t(R.string.check), R.drawable.ic_check_check, still) { start(Mode.CHECK) },
            Entry(t(R.string.tidy), R.drawable.ic_list_ordered) {
                val before = state.text
                val whole = state.selected.isBlank()
                val part = if (whole) 0..<before.length else state.start..<state.end
                scope.launch {
                    val neat = withContext(Dispatchers.Default) { format(before.substring(part)) }
                    // What was typed meanwhile is worth more.
                    if (state.text == before) state.replace(part.first, part.last + 1, neat, if (whole) follow(before, state.start, neat).let { it..<it } else neat.indices)
                }
            },
            Entry(t(R.string.snippets), R.drawable.ic_file_code) { page = SQL; snippets = true },
            Entry(t(R.string.save), R.drawable.ic_save, action = keeping.save),
            if (draft.uri != null) Entry(t(R.string.save_as), R.drawable.ic_files, action = keeping.saveAs) else null,
            Entry(t(R.string.share), R.drawable.ic_share_2, state.text.isNotBlank()) { share(app, context, state.text, fileName(draft.title) + ".sql") },
            Entry(t(R.string.to_notebook), R.drawable.ic_notebook_text) {
                val cells = batches(state.text).map { Cell(true, it.text.trim('\n') + if (it.times > 1) "\nGO ${it.times}" else "") }
                app.run { nav.open(app.new(app.freeTitle(app.context.getString(R.string.notebook)), Notebook(cells).write(), draft.server, draft.database, notebook = true)) }
            },
            Entry(t(R.string.rename), R.drawable.ic_pencil) { naming = true },
        )
    }) { bars ->
        fun show(line: Int) {
            page = SQL
            state.goTo(line)
        }
        @Composable
        fun Writing(modifier: Modifier = Modifier) = Column(modifier) {
            SqlField(state, saved.settings, t(R.string.write_sql), Modifier.weight(1f).fillMaxWidth()) { start() }
            Typing(state, tab.names, tab.columns, { thing -> if (link != null) scope.launch { runCatching { tab.learn(link, thing) } } })
        }
        val pages = listOfNotNull(if (wide) null else SQL to R.string.sql, RESULTS to R.string.results, MESSAGES to R.string.messages, CHART to R.string.chart, PLAN to R.string.plan)
        val at = pages.indexOfFirst { it.first == page }.coerceAtLeast(0)
        @Composable
        fun Reading(modifier: Modifier = Modifier) = Column(modifier) {
            PrimaryScrollableTabRow(at, edgePadding = 0.dp) { for ((n, entry) in pages.withIndex()) Tab(n == at, { page = entry.first; keyboard?.hide() }, text = { Text(t(entry.second)) }) }
            if (run?.going == true) LinearProgressIndicator(Modifier.fillMaxWidth())
            // What came before an error looks complete.
            val shown = pages[at].first
            if (run != null && run.errors > 0 && shown != SQL && shown != MESSAGES && (shown != RESULTS || run.tables.isNotEmpty())) Text(
                count(R.plurals.run_errors, run.errors), Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).clickable(role = Role.Button) { page = MESSAGES }.padding(16.dp, 10.dp),
                MaterialTheme.colorScheme.onErrorContainer,
            )
            when (shown) {
                SQL -> Writing(Modifier.weight(1f))
                RESULTS -> Results(tab, run, draft.title, ::show) { page = CHART }
                MESSAGES -> Messages(run, ::show)
                CHART -> ChartTab(tab, run, draft.title)
                else -> PlanTab(run) { sql -> app.run { nav.open(app.new(app.freeTitle(), sql, draft.server, draft.database)) } }
            }
        }
        if (wide) Row(Modifier.padding(bars).imePadding().fillMaxSize()) {
            Writing(Modifier.weight(1f).fillMaxHeight())
            VerticalDivider()
            Reading(Modifier.weight(1.2f).fillMaxHeight())
        } else Reading(Modifier.padding(bars).imePadding().fillMaxSize())
    }
    if (place) PlaceSheet(draft) { place = false }
    if (naming) Prompt(t(R.string.rename), draft.title, t(R.string.save), { naming = false }) { app.store.change(draft.copy(title = it)) }
    if (snippets) Sheet({ snippets = false }, t(R.string.snippets)) {
        for (snippet in SNIPPETS) ItemRow(snippet.title) {
            snippets = false
            // The first thing to fill in is selected, so that typing replaces it.
            val hole = Regex("<[a-z_]+>").find(snippet.sql)
            state.replace(state.start, state.end, snippet.sql, hole?.range)
        }
    }
}

/** Which of several results is shown. It is remembered while the run is the same. */
@Composable
fun ResultPicker(run: Run, chosen: Int, onChoose: (Int) -> Unit) {
    if (run.tables.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(12.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
        for ((i, table) in run.tables.withIndex()) FilterChip(i == chosen, { onChoose(i) }, { Text("${i + 1} · ${count(R.plurals.rows, table.size)}") })
    }
}

@Composable
private fun Results(tab: app.schemaline.Tab, run: Run?, name: String, onLine: (Int) -> Unit, onChart: () -> Unit) {
    if (run == null) return NoResult()
    // Reading this makes the page look again while rows come in.
    run.beat
    if (run.tables.isEmpty()) return if (run.going) Waiting() else Messages(run, onLine)
    val chosen = minOf(tab.chosen, run.tables.size - 1)
    ResultPicker(run, chosen) { tab.chosen = it }
    val table = run.tables[chosen]
    if (table.cut) Small(t(R.string.values_cut), Modifier.padding(16.dp, 4.dp), MaterialTheme.colorScheme.error)
    ResultView(tab.grid(table), table.size, name, !run.going, Modifier.fillMaxSize(), onChart)
}

@Composable
fun NoResult() = Empty(R.drawable.ic_table_2, t(R.string.no_result), t(R.string.no_result_hint))

fun time(milliseconds: Long): String = when {
    milliseconds < 1000 -> "$milliseconds ms"
    milliseconds < 60_000 -> "%.1f s".format(milliseconds / 1000.0)
    else -> "%d:%02d".format(milliseconds / 60_000, milliseconds / 1000 % 60)
}

@Composable
fun MessageRow(said: Any, onLine: ((Int) -> Unit)? = null) = when (said) {
    is Counted -> Text(count(R.plurals.rows, said.rows), Modifier.padding(16.dp, 6.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    is Said -> {
        val line = said.line
        val color = if (said.error) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
        Row((if (line == null || onLine == null) Modifier else Modifier.clickable(role = Role.Button) { onLine(line) }).fillMaxWidth().padding(16.dp, 6.dp), Arrangement.spacedBy(10.dp)) {
            if (said.error) Icon(painterResource(R.drawable.ic_triangle_alert), t(R.string.error), Modifier.size(18.dp).padding(top = 2.dp), color)
            Column {
                Text(said.text, color = color, style = MaterialTheme.typography.bodyMedium)
                val facts = listOfNotNull(line?.let { t(R.string.line, it + 1) }, said.head.ifEmpty { null }?.let { t(R.string.message_number, it) })
                if (facts.isNotEmpty()) Small(facts.joinToString(" · "))
            }
        }
    }
    else -> Unit
}

@Composable
private fun Messages(run: Run?, onLine: (Int) -> Unit) {
    if (run == null) return NoResult()
    run.beat
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
        items(run.said) { MessageRow(it, onLine) }
        item {
            Text(
                if (run.going) t(R.string.running_for, time(run.milliseconds)) else if (run.stopped) t(R.string.stopped_after, time(run.milliseconds)) else t(R.string.done_in, time(run.milliseconds)),
                Modifier.padding(16.dp, 6.dp), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}
