package app.schemaline.screens

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.schemaline.LocalApp
import app.schemaline.LocalNav
import app.schemaline.LocalRoute
import app.schemaline.Nav
import app.schemaline.R
import app.schemaline.Route
import app.schemaline.Schemaline
import app.schemaline.data.Action
import app.schemaline.data.Database
import app.schemaline.data.Folder
import app.schemaline.data.Link
import app.schemaline.data.Mode
import app.schemaline.data.Thing
import app.schemaline.data.What
import app.schemaline.data.about
import app.schemaline.data.actions
import app.schemaline.data.columns
import app.schemaline.data.constraints
import app.schemaline.data.counts
import app.schemaline.data.databases
import app.schemaline.data.indexes
import app.schemaline.data.keys
import app.schemaline.data.largest
import app.schemaline.data.list
import app.schemaline.data.orGone
import app.schemaline.data.parameters
import app.schemaline.data.script
import app.schemaline.data.search
import app.schemaline.data.slowest
import app.schemaline.data.statistics
import app.schemaline.data.triggers
import app.schemaline.data.unlessRefused
import app.schemaline.sql.short
import app.schemaline.tds.Connection
import app.schemaline.ui.Empty
import app.schemaline.ui.Entry
import app.schemaline.ui.Heading
import app.schemaline.ui.IconAction
import app.schemaline.ui.ItemRow
import app.schemaline.ui.LocalInks
import app.schemaline.ui.Menu
import app.schemaline.ui.Page
import app.schemaline.ui.Scrolling
import app.schemaline.ui.Small
import app.schemaline.ui.SqlField
import app.schemaline.ui.SqlState
import app.schemaline.ui.Waiting
import app.schemaline.ui.plain
import app.schemaline.ui.t
import java.io.IOException
import kotlinx.coroutines.delay

// Asking the server

/** An answer that a page waits for. It stays with the page while others lie on top. */
class Asked<T : Any> {
    var value by mutableStateOf<T?>(null)
    var error by mutableStateOf<String?>(null)
    var turn by mutableIntStateOf(0)
    var done = -1
    fun again() { turn++ }
}

@Suppress("UNCHECKED_CAST")
@Composable
fun <T : Any> ask(link: Link, database: String, key: Any, work: Connection.() -> T): Asked<T> {
    val app = LocalApp.current
    val held = LocalRoute.current.held
    val asked = remember(held, key) { held.getOrPut(key) { Asked<T>() } as Asked<T> }
    LaunchedEffect(asked, asked.turn) {
        if (asked.done == asked.turn) return@LaunchedEffect
        asked.error = null
        try {
            asked.value = link.ask(database, work)
            asked.done = asked.turn
        } catch (e: IOException) {
            asked.error = app.why(e)
        }
    }
    return asked
}

/** Shows the answer, that it is still on its way, or why there is none. */
@Composable
fun <T : Any> Answer(asked: Asked<T>, content: @Composable (T) -> Unit) {
    val value = asked.value
    val error = asked.error
    if (error != null) Empty(R.drawable.ic_triangle_alert, t(R.string.no_answer), error) { TextButton(asked::again) { Text(t(R.string.try_again)) } }
    else if (value == null) Waiting()
    else content(value)
}

// Parts

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Tabs(titles: List<String>, selected: Int, onSelect: (Int) -> Unit) = PrimaryTabRow(selected) {
    for ((i, title) in titles.withIndex()) Tab(i == selected, { onSelect(i) }, text = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) })
}

@Composable
fun SearchField(text: String, label: String, onChange: (String) -> Unit) = OutlinedTextField(
    text, onChange, Modifier.fillMaxWidth().padding(16.dp, 8.dp), placeholder = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
    leadingIcon = { Icon(painterResource(R.drawable.ic_search), null, Modifier.size(20.dp)) },
    trailingIcon = if (text.isEmpty()) null else ({ IconAction(R.drawable.ic_x, t(R.string.clear)) { onChange("") } }),
    shape = RoundedCornerShape(12.dp),
)

/** A fact with its name in front. */
@Composable
fun Fact(label: String, value: String) = Row(Modifier.fillMaxWidth().padding(16.dp, 5.dp), Arrangement.spacedBy(12.dp)) {
    Text(label, Modifier.weight(0.38f), MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    SelectionContainer(Modifier.weight(0.62f)) { Text(value, style = MaterialTheme.typography.bodyMedium) }
}

/** A few amounts as bars, each with its name above and its number behind. */
@Composable
fun Bars(values: List<Pair<String, Double>>, show: (Double) -> String, onClick: ((Int) -> Unit)? = null) = Column(Modifier.padding(16.dp, 4.dp), Arrangement.spacedBy(10.dp)) {
    val most = values.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: 1.0
    val color = LocalInks.current.series[0]
    for ((i, value) in values.withIndex()) Column((if (onClick == null) Modifier else Modifier.clickable(role = Role.Button) { onClick(i) }).fillMaxWidth()) {
        Text(value.first, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { Box(Modifier.fillMaxWidth(maxOf(0.005f, (value.second / most).toFloat())).height(12.dp).background(color, RoundedCornerShape(0.dp, 4.dp, 4.dp, 0.dp))) }
            Small(show(value.second), Modifier.padding(start = 4.dp))
        }
    }
}

@DrawableRes
fun What.icon() = when (this) {
    What.TABLE -> R.drawable.ic_table_2
    What.VIEW -> R.drawable.ic_eye
    What.PROCEDURE -> R.drawable.ic_terminal
    What.FUNCTION -> R.drawable.ic_square_function
    What.TRIGGER -> R.drawable.ic_zap
    What.SYNONYM -> R.drawable.ic_link_2
    What.TYPE -> R.drawable.ic_shapes
    What.SEQUENCE -> R.drawable.ic_list_ordered
    What.COLUMN -> R.drawable.ic_columns_3
    What.KEY, What.SECRET -> R.drawable.ic_key_round
    What.CONSTRAINT -> R.drawable.ic_shield
    What.INDEX -> R.drawable.ic_hash
    What.STATISTICS -> R.drawable.ic_chart_no_axes_column
    What.USER -> R.drawable.ic_user
    What.ROLE -> R.drawable.ic_users
    What.SCHEMA -> R.drawable.ic_box
    What.FILE -> R.drawable.ic_hard_drive
    What.OTHER -> R.drawable.ic_file_badge
}

fun megabytes(value: Double) = if (value >= 1024) "%.1f GB".format(value / 1024) else "%.1f MB".format(value)

// Doing something with a thing

/** Everything that can be done with the things of one database. */
class Hands(private val app: Schemaline, private val nav: Nav, private val server: String, val link: Link, private val database: String) {
    fun query(sql: String, title: String = app.freeTitle(), run: Boolean = false) = app.run {
        val draft = app.new(title, sql, server, database)
        if (run) app.tab(draft.id).start(link, Mode.RUN, sql, 0)
        nav.open(draft)
    }

    fun write(thing: Thing, action: Action) {
        app.run { query(link.ask(database) { script(thing, action) }, app.freeTitle(thing.name), run = action == Action.SELECT) }
    }

    fun edit(thing: Thing) = nav.go(Route.Rows(server, link, database, thing))
    fun show(thing: Thing) = nav.go(Route.OfThing(server, link, database, thing))

    fun entries(thing: Thing) = thing.actions().flatMap { action ->
        val (label, icon) = when (action) {
            Action.SELECT -> R.string.show_rows to R.drawable.ic_table_2
            Action.CREATE -> R.string.script_create to R.drawable.ic_file_code
            Action.ALTER -> R.string.script_alter to R.drawable.ic_pencil
            Action.DROP -> R.string.script_drop to R.drawable.ic_trash_2
            Action.EXECUTE -> R.string.script_execute to R.drawable.ic_play
        }
        listOfNotNull(Entry(app.context.getString(label), icon) { write(thing, action) }, if (action == Action.SELECT && thing.what == What.TABLE && thing.mark != "system") Entry(app.context.getString(R.string.edit_rows), R.drawable.ic_pencil) { edit(thing) } else null)
    }.toTypedArray()
}

@Composable
fun hands(server: String, link: Link, database: String): Hands {
    val app = LocalApp.current
    val nav = LocalNav.current
    return remember(link, database) { Hands(app, nav, server, link, database) }
}

@Composable
fun ThingRow(thing: Thing, hands: Hands) {
    val entries = hands.entries(thing)
    ItemRow(
        thing.label, listOf(thing.note, thing.mark.takeIf { it == "system" }.orEmpty()).filter(String::isNotEmpty).joinToString(" · ").let { if (thing.what == What.TABLE && thing.note.isNotEmpty()) t(R.string.rows_short, plain(thing.note.toLongOrNull() ?: 0)) + if (thing.mark.isEmpty()) "" else " · ${thing.mark}" else it },
        thing.what.icon(), trailing = if (entries.isEmpty()) null else ({ Menu(*entries) }), onClick = if (entries.isEmpty()) null else ({ hands.show(thing) }),
    )
}

// Pages

@Composable
fun ServerPage(route: Route.OfServer) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val saved by app.store.saved.collectAsState()
    val server = saved.servers.find { it.id == route.server } ?: return
    val databases = ask(route.link, "", "databases") { databases() }
    var page by rememberSaveable { mutableIntStateOf(0) }
    val hands = hands(route.server, route.link, route.link.home)
    val ending = rememberEnding()
    Page(server.title, t(R.string.sql_server_version, route.link.version), actions = {
        IconAction(R.drawable.ic_refresh_cw, t(R.string.refresh)) { route.held.values.forEach { it.again() } }
        IconAction(R.drawable.ic_plus, t(R.string.new_query)) { hands.query("") }
        Menu(
            Entry(t(R.string.edit_server), R.drawable.ic_pencil) { nav.go(Route.Form(server)) },
            Entry(t(R.string.disconnect), R.drawable.ic_unplug) {
                ending(app.unfinished(server.id)) {
                    app.disconnect(server.id)
                    nav.drop(server.id::owns)
                }
            },
        )
    }) { bars ->
        Column(Modifier.padding(bars).imePadding()) {
            Tabs(listOf(t(R.string.databases), t(R.string.overview), t(R.string.security)), page) { page = it }
            when (page) {
                0 -> Answer(databases) { Databases(it) { name -> nav.go(Route.OfDatabase(route.server, route.link, name)) } }
                1 -> Scrolling {
                    val about = ask(route.link, "", "about") { about() }
                    Answer(about) { facts -> for ((label, value) in facts) Fact(t(label), value) }
                    databases.value?.let { all -> ServerInsights(all) }
                }
                else -> Folders(Folder.SERVER, route.link, emptyMap()) { nav.go(Route.OfFolder(route.server, route.link, "", it)) }
            }
        }
    }
}

@Composable
private fun Databases(all: List<Database>, onOpen: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var system by rememberSaveable { mutableStateOf(all.all { it.system }) }
    val shown = all.filter { (system || !it.system) && it.name.contains(text, true) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "search") {
            if (all.size > 8) SearchField(text, t(R.string.search_databases)) { text = it }
            Row(Modifier.padding(16.dp, 4.dp)) { FilterChip(system, { system = !system }, { Text(t(R.string.system_databases)) }) }
        }
        items(shown, { it.name }) { d ->
            ItemRow(
                d.name, listOfNotNull(if (d.online) null else d.state.lowercase().replace('_', ' '), d.megabytes?.let(::megabytes), d.backup?.let { if (it.isNotEmpty()) t(R.string.backup_at, it) else if (d.system) null else t(R.string.no_backup) }).joinToString(" · "),
                R.drawable.ic_database, color = if (d.online) androidx.compose.ui.graphics.Color.Unspecified else MaterialTheme.colorScheme.outline, onClick = if (d.online) ({ onOpen(d.name) }) else null,
            )
        }
        if (shown.isEmpty()) item(key = "none") { Empty(R.drawable.ic_database, t(R.string.nothing_found)) }
    }
}

@Composable
private fun ServerInsights(all: List<Database>) {
    val own = all.filter { !it.system }
    val told = own.filter { it.backup != null }
    if (told.isNotEmpty()) {
        Heading(t(R.string.backups))
        val day = 24 * 60
        val ages = told.mapNotNull { it.backupAge }
        val none = told.size - ages.size
        ItemRow(t(R.string.backup_day), icon = R.drawable.ic_check_check, trailing = { Text("${ages.count { it <= day }}", style = MaterialTheme.typography.titleMedium) })
        ItemRow(t(R.string.backup_week), icon = R.drawable.ic_check, trailing = { Text("${ages.count { it > day && it <= 7 * day }}", style = MaterialTheme.typography.titleMedium) })
        ItemRow(t(R.string.backup_old), icon = R.drawable.ic_history, trailing = { Text("${ages.count { it > 7 * day }}", style = MaterialTheme.typography.titleMedium) })
        ItemRow(t(R.string.backup_none), icon = R.drawable.ic_triangle_alert, color = if (none > 0) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified, trailing = { Text("$none", style = MaterialTheme.typography.titleMedium) })
    }
    val sized = own.filter { it.megabytes != null }.sortedByDescending { it.megabytes }
    if (sized.isEmpty()) return
    Heading(t(R.string.largest_databases))
    Bars(sized.take(10).map { it.name to it.megabytes!! }, ::megabytes)
}

@Composable
private fun Folders(groups: List<Pair<Int, List<Folder>>>, link: Link, counts: Map<Folder, Int>, onOpen: (Folder) -> Unit) = LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
    val major = link.version.substringBefore('.').toIntOrNull() ?: 0
    for ((title, folders) in groups) {
        item(key = title) { Heading(t(title)) }
        items(folders.filter { major >= it.since }, { it.name }) { folder -> ItemRow(t(folder.title), icon = folder.what.icon(), trailing = counts[folder]?.let { n -> { Text(plain(n.toLong()), color = MaterialTheme.colorScheme.onSurfaceVariant) } }) { onOpen(folder) } }
    }
}

@Composable
fun DatabasePage(route: Route.OfDatabase) {
    val nav = LocalNav.current
    val link = route.link
    val database = route.database
    val hands = hands(route.server, link, database)
    var page by rememberSaveable { mutableIntStateOf(0) }
    var text by rememberSaveable { mutableStateOf("") }
    var only by rememberSaveable { mutableStateOf<Folder?>(null) }
    val counts = ask(link, database, "counts") { counts() }
    Page(database, t(R.string.database), actions = {
        IconAction(R.drawable.ic_refresh_cw, t(R.string.refresh)) { route.held.values.forEach { it.again() } }
        IconAction(R.drawable.ic_plus, t(R.string.new_query)) { hands.query("") }
    }) { bars ->
        Column(Modifier.padding(bars).imePadding()) {
            Tabs(listOf(t(R.string.objects), t(R.string.overview)), page) { page = it }
            if (page == 1) return@Column Scrolling { DatabaseOverview(link, database, hands) }
            SearchField(text, t(R.string.search_objects)) { text = it }
            if (text.isBlank()) return@Column Answer(counts) { Folders(Folder.DATABASE, link, it) { folder -> nav.go(Route.OfFolder(route.server, link, database, folder)) } }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 0.dp), Arrangement.spacedBy(8.dp)) {
                for (folder in listOf(null, Folder.TABLES, Folder.VIEWS, Folder.PROCEDURES, Folder.FUNCTIONS)) FilterChip(only == folder, { only = folder }, { Text(t(folder?.title ?: R.string.all)) })
            }
            // Every letter would ask the server again.
            var asked by remember { mutableStateOf(text to only) }
            LaunchedEffect(text, only) {
                delay(300)
                asked = text to only
            }
            val (what, where) = asked
            val found = ask(link, database, "search $what $where") { search(what.trim(), where) }
            Answer(found) { things ->
                if (things.isEmpty()) Empty(R.drawable.ic_search, t(R.string.nothing_found))
                else LazyColumn(Modifier.fillMaxSize()) { items(things, { it.id }) { ThingRow(it, hands) } }
            }
        }
    }
}

@Composable
private fun ColumnScope.DatabaseOverview(link: Link, database: String, hands: Hands) {
    val facts = ask(link, "", "facts") { databases().find { it.name == database } ?: Database(database, "", false, "", "", "", "") }
    Answer(facts) { d ->
        for ((label, value) in listOf(
            R.string.recovery to d.recovery.lowercase().replace('_', ' '), R.string.last_backup to d.backup?.ifEmpty { t(R.string.never) }.orEmpty(), R.string.last_log_backup to d.logBackup?.ifEmpty { t(R.string.never) }.orEmpty(),
            R.string.compatibility to d.level, R.string.owner to d.owner, R.string.created to d.created, R.string.size to d.megabytes?.let(::megabytes).orEmpty(),
        )) if (value.isNotEmpty()) Fact(t(label), value)
    }
    val largest = ask(link, database, "largest") { unlessRefused { largest() }.orEmpty() }
    largest.value?.let { tables ->
        if (tables.isEmpty()) return@let
        Heading(t(R.string.largest_tables))
        Bars(tables, ::megabytes)
    }
    val slowest = ask(link, database, "slowest") { unlessRefused { slowest() }.orEmpty() }
    slowest.value?.let { queries ->
        Heading(t(R.string.slowest_queries))
        if (queries.isEmpty()) return@let Small(t(R.string.slowest_queries_none), Modifier.padding(16.dp, 4.dp))
        Bars(queries.map { it.sql.trim().replace(Regex("\\s+"), " ") to it.milliseconds }, { "${short(it)} ms" }) { hands.query(queries[it].sql) }
        Small(t(R.string.slowest_queries_hint), Modifier.padding(16.dp, 8.dp))
    }
}

@Composable
fun FolderPage(route: Route.OfFolder) {
    val hands = hands(route.server, route.link, route.database)
    val things = ask(route.link, route.database, "things") { list(route.folder) }
    var text by rememberSaveable { mutableStateOf("") }
    Page(t(route.folder.title), route.database.ifEmpty { null }, actions = { IconAction(R.drawable.ic_refresh_cw, t(R.string.refresh), onClick = things::again) }) { bars ->
        Column(Modifier.padding(bars).imePadding()) {
            Answer(things) { all ->
                val shown = if (text.isBlank()) all else all.filter { it.label.contains(text.trim(), true) }
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (all.size > 8) item(key = "search") { SearchField(text, t(R.string.filter)) { text = it } }
                    if (shown.isEmpty()) item(key = "none") { Empty(route.folder.what.icon(), t(if (all.isEmpty()) R.string.empty_folder else R.string.nothing_found)) }
                    // What belongs to the server has no script here.
                    items(shown) { if (route.database.isEmpty()) ItemRow(it.label, it.note, it.what.icon()) else ThingRow(it, hands) }
                }
            }
        }
    }
}

/** What a page shows about a thing: parts with a title, and the script of things that have one. */
private class Details(val parts: List<Pair<Int, List<Thing>>>, val script: String?)

private fun Connection.details(thing: Thing) = if (thing.what.rows) Details(
    listOf(R.string.columns to columns(thing.id).orGone(), R.string.keys to keys(thing.id), R.string.constraints to constraints(thing.id), R.string.indexes to indexes(thing.id), R.string.triggers to triggers(thing.id), R.string.statistics to statistics(thing.id)),
    if (thing.what == What.VIEW) script(thing, Action.CREATE) else null,
) else Details(if (thing.what.module && thing.what != What.TRIGGER) listOf(R.string.parameters to parameters(thing.id)) else emptyList(), script(thing, Action.CREATE))

@Composable
fun ThingPage(route: Route.OfThing) {
    val thing = route.thing
    val hands = hands(route.server, route.link, route.database)
    val details = ask(route.link, route.database, "details") { details(thing) }
    val nav = LocalNav.current
    val saved by LocalApp.current.store.saved.collectAsState()
    Page(thing.label, route.database, actions = {
        IconAction(R.drawable.ic_refresh_cw, t(R.string.refresh), onClick = details::again)
        Menu(*hands.entries(thing))
    }) { bars ->
        Scrolling(Modifier.padding(bars)) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(16.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
                for (entry in hands.entries(thing).take(if (thing.what.rows) 2 else 1)) FilledTonalButton(entry.action) {
                    Icon(painterResource(entry.icon!!), null, Modifier.size(18.dp))
                    Text(entry.label, Modifier.padding(start = 8.dp))
                }
            }
            Answer(details) { all ->
                for ((title, things) in all.parts) {
                    if (things.isEmpty()) continue
                    Heading(t(title))
                    for (part in things) {
                        val marks = listOfNotNull(
                            if ('P' in part.mark) t(R.string.mark_primary) else null, if ('F' in part.mark) t(R.string.mark_foreign) else null, if ('I' in part.mark) t(R.string.mark_identity) else null, if ('C' in part.mark) t(R.string.mark_computed) else null,
                        ).takeIf { part.what == What.COLUMN && part.mark != "output" }.orEmpty() + if (part.mark == "output") listOf(t(R.string.mark_output)) else emptyList()
                        ItemRow(
                            part.name.ifEmpty { t(R.string.returns) }, (listOf(part.note) + marks).filter(String::isNotEmpty).joinToString(" · "), if ('P' in part.mark && part.what == What.COLUMN) R.drawable.ic_key_round else part.what.icon(),
                            onClick = if (part.what == What.TRIGGER) ({ nav.go(Route.OfThing(route.server, route.link, route.database, part)) }) else null,
                        )
                    }
                }
                all.script?.let { script ->
                    Heading(t(R.string.script))
                    // As one text, a long script would stop the app for seconds.
                    key(script) { SqlField(remember { SqlState(script.trimEnd()) }, saved.settings, t(R.string.script), Modifier.fillMaxWidth().padding(horizontal = 4.dp), numbers = false, readOnly = true) }
                }
            }
        }
    }
}
