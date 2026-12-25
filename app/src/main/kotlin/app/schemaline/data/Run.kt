package app.schemaline.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.schemaline.sql.PLAN_COLUMN
import app.schemaline.sql.Plan
import app.schemaline.sql.Sort
import app.schemaline.sql.batches
import app.schemaline.sql.lex
import app.schemaline.sql.plans
import app.schemaline.tds.Column
import app.schemaline.tds.Connection
import app.schemaline.tds.Listener
import app.schemaline.tds.Message
import java.io.File
import java.io.IOException

enum class Mode { RUN, RUN_WITH_PLAN, PLAN_ONLY, CHECK }

/** Something that the server said. [line] counts from 0 in the whole script; null when it does not belong to one. */
class Said(val text: String, val error: Boolean = false, val line: Int? = null, val head: String = "")

/** The number of rows that a statement changed, or sent when they are a [table]. */
class Counted(val rows: Long, val table: Boolean)

private const val MOST_SAID = 5000

/** As many as SQL Server's own tools show. Each one needs memory, and a loop can send thousands. */
private const val MOST_RESULTS = 100

// shortcut: the place of every row is in the memory, with 8 bytes, and the smallest phones have 128 MB for all of an app; keep the places in the file, too, when somebody needs more rows.
private const val MOST_ROWS = 10_000_000

/** One run of a script and everything that came of it. It fills while the server answers, and the pages watch it. */
class Run(private val folder: File, val mode: Mode, private val now: () -> Long = System::currentTimeMillis) {
    private val began = now()
    val tables = mutableStateListOf<Rows>()

    /** In the order in which it came: [Said] and [Counted]. */
    val said = mutableStateListOf<Any>()
    val plans = mutableStateListOf<Plan>()

    /** Grows with the rows, a few times a second, so that the pages know when to look again. */
    var beat by mutableIntStateOf(0)
        private set
    var going by mutableStateOf(true)
        private set
    var stopped by mutableStateOf(false)
        private set
    var errors by mutableIntStateOf(0)
        private set
    var milliseconds by mutableStateOf(0L)
        private set
    private var beaten = 0L

    /** How many came of a sort after there were enough of it. */
    private val left = LinkedHashMap<String, Int>()

    /** The user wants no more of it. What the server does at the moment is stopped through the connection. */
    @Volatile var unwanted = false

    /** Whether the user has heard how it ended. */
    var told = false

    /** Whether the script may have made, renamed or deleted something in the database. */
    var changes = false
        private set

    private fun beat(always: Boolean = false) {
        val time = now()
        if (!always && time - beaten < 150) return
        beaten = time
        milliseconds = time - began
        beat++
    }

    fun say(said: Any) {
        val error = said is Said && said.error
        if (error) errors++
        // An error finds room behind all the others, because it tells why the script ended.
        if (this.said.size < if (error) MOST_SAID * 2 else MOST_SAID) this.said += said else leave("$MOST_SAID messages", 1)
    }

    private fun leave(what: String, count: Int) { if (count > 0) left.merge(what, count, Int::plus) }

    private fun end() {
        for ((what, count) in left) said += Said("Only the first $what are kept. Left out: $count")
        left.clear()
        beat(true)
        going = false
    }

    /** Runs the script, which starts in line [offset] of the text that the user sees. Blocks until the end. */
    fun work(connection: Connection, sql: String, offset: Int) {
        val quiet = object : Listener {}
        val (on, off) = when (mode) {
            Mode.RUN -> null to null
            Mode.RUN_WITH_PLAN -> "SET STATISTICS XML ON" to "SET STATISTICS XML OFF"
            Mode.PLAN_ONLY -> "SET SHOWPLAN_XML ON" to "SET SHOWPLAN_XML OFF"
            Mode.CHECK -> "SET PARSEONLY ON" to "SET PARSEONLY OFF"
        }
        try {
            if (unwanted) {
                stopped = true
                return
            }
            val tokens = lex(sql)
            val words = tokens.filter { it.sort == Sort.WORD }.map { it.text(sql).uppercase() }
            if (mode == Mode.PLAN_ONLY || mode == Mode.CHECK) {
                // The server obeys these even now, and what follows them would run for real.
                if ("SHOWPLAN_XML" in words || "PARSEONLY" in words) return say(Said("SET SHOWPLAN_XML and SET PARSEONLY in the script would let it run for real. Take them out first.", error = true))
            } else changes = words.any { it in MAKERS } || words.zipWithNext().any { (before, word) -> word == "INTO" && before != "INSERT" }
            connection.patience = 0
            on?.let { connection.execute(it, quiet) }
            loop@ for (batch in batches(sql, tokens)) repeat(batch.times) {
                if (unwanted || !connection.execute(batch.text, Ear(connection, offset + batch.line))) {
                    stopped = true
                    break@loop
                }
            }
            off?.let { connection.execute(it, quiet) }
        } finally {
            end()
        }
    }

    /** For a failure outside the script, such as a lost connection. */
    fun fail(text: String) {
        say(Said(text, error = true))
        end()
    }

    private inner class Ear(private val connection: Connection, private val line: Int) : Listener {
        private var rows: Rows? = null
        private var table = false
        private var plan = false
        private var full = false

        override fun columns(columns: List<Column>) {
            plan = columns.singleOrNull()?.name == PLAN_COLUMN
            table = !plan
            rows = if (plan || tables.size == MOST_RESULTS) null else Rows(File(folder, java.util.UUID.randomUUID().toString()), columns).also { tables += it }
            if (table && rows == null) leave("$MOST_RESULTS results", 1)
        }

        override fun row(values: Array<String?>) {
            if (plan) {
                val new = values[0]?.let { runCatching { plans(it) }.getOrNull() }.orEmpty()
                val room = MOST_RESULTS - plans.size
                plans += new.take(room)
                leave("$MOST_RESULTS plans", new.size - room)
                return
            }
            if (full) return
            try {
                val rows = rows ?: return
                rows.add(values)
                if (rows.size % 4096 == 0) {
                    if (folder.usableSpace < SPARE) throw IOException("The phone has no room for more rows")
                    if (tables.sumOf { it.size } >= MOST_ROWS) throw IOException("A run ends at 10 million rows")
                }
                beat()
            } catch (e: IOException) {
                full = true
                say(Said(e.message.orEmpty(), error = true))
                connection.cancel()
            }
        }

        override fun done(count: Long?) {
            if (count != null && !plan) say(Counted(count, table))
            rows = null
            table = false
            plan = false
        }

        override fun message(message: Message) {
            // 5701 and 5703 only repeat what USE and SET LANGUAGE did.
            if (message.number == 5701 || message.number == 5703) return
            val inside = message.procedure.isNotEmpty()
            val at = if (message.error || message.level > 0) line + maxOf(0, message.line - 1) else null
            val head = if (!message.error && message.number < 50000 || message.number == 0) "" else "${message.number}, ${message.level}, ${message.state}" + if (inside) ", ${message.procedure} ${message.line}" else ""
            say(Said(message.text, message.error, if (inside) null else at, head))
        }

        override fun cut() { if (plan) say(Said("A plan was longer than 4 MB and is left out", error = true)) else rows?.cut = true }
    }

    fun close() = tables.forEach { it.close() }

    private companion object {
        /** What stays free on the phone. */
        const val SPARE = 200L * 1024 * 1024

        val MAKERS = setOf("CREATE", "ALTER", "DROP", "SP_RENAME")
    }
}
