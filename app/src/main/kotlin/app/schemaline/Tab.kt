package app.schemaline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.schemaline.data.Choice
import app.schemaline.data.Draft
import app.schemaline.data.Folder
import app.schemaline.data.Link
import app.schemaline.data.Mode
import app.schemaline.data.Run
import app.schemaline.data.Said
import app.schemaline.data.Table
import app.schemaline.data.Thing
import app.schemaline.data.alive
import app.schemaline.data.columns
import app.schemaline.data.databases
import app.schemaline.data.list
import app.schemaline.data.move
import app.schemaline.data.open
import app.schemaline.data.unlessRefused
import app.schemaline.sql.Names
import app.schemaline.tds.Connection
import app.schemaline.ui.GridState
import app.schemaline.ui.SqlState
import app.schemaline.ui.plain
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** After this long without obeying a stop, the connection is cut. */
private const val STOP_MS = 10_000L

/** An open query or notebook with its connection, which keeps temporary tables and transactions between runs. */
class Tab(private val app: Schemaline, private val id: String) {
    val draft: Draft? get() = app.store.saved.value.drafts.find { it.id == id }
    val sql = SqlState(app.store.read(id)) { save() }
    @Volatile private var connection: Connection? = null
    private var saving: Job? = null
    var run by mutableStateOf<Run?>(null)
        private set

    private val grids = HashMap<Table, GridState>()

    /** How the user left a result, for when its page comes back. */
    fun grid(table: Table) = grids.getOrPut(table) { GridState(table) }

    /** Which of several results is shown. */
    var chosen by mutableStateOf(0)

    /** The charts that the user made, by the names of the columns, so that they stay when the script runs again. */
    val charts = mutableStateMapOf<List<String>, Choice>()

    /** The cells, when this is a notebook. */
    val pad by lazy { Pad(sql.text, { app.context.resources.getQuantityString(R.plurals.rows, it.toInt(), plain(it)) }) { save() } }

    /** Whether the plan comes along when the script runs. */
    var plan by mutableStateOf(false)

    /** Whether a transaction is open that a closed tab would undo. */
    val unfinished get() = connection?.let { it.inTransaction && !it.closed } == true

    /** Whether the text is what the file has, or nothing that somebody would miss. */
    fun isSafe(draft: Draft) = written().let { it.isBlank() || it.hashCode() == draft.saved } || draft.notebook && pad.blank

    /** What the suggestions know about the database. */
    var names by mutableStateOf<Names?>(null)
        private set
    val columns = mutableStateMapOf<Int, List<Thing>>()
    private var known: String? = null

    /** Grows when a script may have changed what the suggestions know. */
    var age by mutableIntStateOf(0)
        private set
    private var changed = false

    /** Keeps the text a moment after the last key. */
    private fun save() {
        saving?.cancel()
        saving = app.run {
            delay(400)
            keep()
        }
    }

    private fun content(): () -> String = if (draft?.notebook == true) pad.content() else sql.text.let { text -> { text } }

    /** What belongs in the file. */
    fun written() = content()()

    /** Takes what the file has now. */
    fun put(text: String) = if (draft?.notebook == true) pad.load(text).also { save() } else sql.replace(0, sql.text.length, text)

    /** One text after the other, so that the last one stays. */
    private val writer = Dispatchers.IO.limitedParallelism(1)

    private suspend fun keep() {
        val content = content()
        withContext(writer) {
            val text = content()
            if (draft != null) app.store.write(id, text)
        }
    }

    /** Reads what the suggestions need, once for each database. */
    suspend fun learn(link: Link) {
        val database = draft?.database.orEmpty()
        if (known == database && names != null) return
        columns.clear()
        val read = link.ask(database) {
            // A user may see some of this and not the rest.
            val things = listOf(Folder.TABLES, Folder.VIEWS, Folder.SYNONYMS, Folder.FUNCTIONS, Folder.PROCEDURES, Folder.SYSTEM_VIEWS).flatMap { unlessRefused { list(it) }.orEmpty() }
            Names(things, unlessRefused { list(Folder.SCHEMAS) }.orEmpty().map { it.name }, unlessRefused { databases() }.orEmpty().map { it.name })
        }
        known = database
        names = read
    }

    suspend fun learn(link: Link, table: Thing) {
        if (table.id !in columns) columns[table.id] = link.ask(draft?.database.orEmpty()) { unlessRefused { columns(table.id) }.orEmpty() }
    }

    /** Makes room for a new run. Another one must not be going on. */
    fun begin(mode: Mode): Run {
        run?.close()
        grids.clear()
        chosen = 0
        return Run(app.results, mode).also { run = it }
    }

    /** Runs a script that starts in line [line] of the text. */
    fun start(link: Link, mode: Mode, script: String, line: Int) {
        val new = begin(mode)
        work(link, new) { new.work(it, script, line) }
    }

    // shortcut: Android may close the app while a long query runs behind other apps; a foreground service would prevent that when it hurts.
    /** Lends the connection of this tab to [work], which reports to [run]. */
    fun work(link: Link, run: Run, work: (Connection) -> Unit) = app.scope.launch {
        val database = draft?.database.orEmpty()
        withContext(Dispatchers.IO) {
            try {
                val old = connection
                val lost = old != null && !old.alive()
                if (lost && old.inTransaction) {
                    // This script belongs to the transaction that is gone. Run alone, it would stay.
                    connection = null
                    throw IOException(app.context.getString(R.string.transaction_lost))
                }
                val ready = if (old == null || lost) link.login.open(database) else if (database.isEmpty()) old else link.login.move(old, database)
                if (lost) run.say(Said(app.context.getString(R.string.connected_again)))
                if (ready !== old) {
                    connection = ready
                    // The user may have closed or disconnected this meanwhile, and nobody else would end the new connection.
                    if (run.unwanted) {
                        connection = null
                        ready.close()
                    }
                }
                work(ready)
            } catch (e: IOException) {
                run.fail(app.why(e))
            }
        }
        // USE in the script moves the tab, as people expect. A database that they picked meanwhile counts more.
        val now = connection?.database.orEmpty()
        val draft = draft
        if (draft != null && now.isNotEmpty() && now != database && draft.database == database && connection?.closed == false) app.store.change(draft.copy(database = now))
        // While a transaction is open, others have to wait for what it has changed.
        changed = changed || run.changes
        if (changed && connection?.inTransaction != true) {
            changed = false
            known = null
            age++
        }
    }

    fun stop() {
        val run = run ?: return
        run.unwanted = true
        val stopping = connection ?: return
        app.scope.launch(Dispatchers.IO) {
            // On a dead line this waits, too, while the script is still on its way out.
            launch { runCatching { stopping.cancel() } }
            delay(STOP_MS)
            // A dead line never answers.
            if (run.going && run === this@Tab.run) stopping.close()
        }
    }

    fun disconnect() {
        // A run that is still connecting must not begin any more.
        run?.unwanted = true
        connection?.let { app.scope.launch(Dispatchers.IO) { it.close() } }
        connection = null
        names = null
    }

    fun close() {
        saving?.cancel()
        disconnect()
        run?.close()
    }
}
