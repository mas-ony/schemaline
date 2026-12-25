package app.schemaline

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.schemaline.data.Cell
import app.schemaline.data.Counted
import app.schemaline.data.Lines
import app.schemaline.data.Link
import app.schemaline.data.Mode
import app.schemaline.data.Notebook
import app.schemaline.data.Output
import app.schemaline.data.Run
import app.schemaline.data.Said
import app.schemaline.data.TableOutput
import app.schemaline.data.TextOutput
import app.schemaline.ui.SqlState
import java.io.IOException
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A cell on the page. */
class Block(cell: Cell, private val changed: () -> Unit) {
    val id = UUID.randomUUID().toString()
    val code = cell.code
    val extra = cell.extra
    val text = SqlState(cell.text) { changed() }
    var outputs by mutableStateOf(cell.outputs)
    var run by mutableStateOf<Run?>(null)

    /** Whether the text of a text cell is open for writing. */
    var writing by mutableStateOf(!cell.code && cell.text.isEmpty())
    fun cell() = Cell(code, text.text, outputs, extra)
}

/** The cells of an open notebook. */
class Pad(json: String, private val rows: (Long) -> String, private val changed: () -> Unit) {
    private var book = Notebook(emptyList())
    val blocks = mutableStateListOf<Block>()

    /** Why the text is not a notebook. It is then kept as it is. */
    var broken: String? = null
        private set
    private var before = ""

    init { load(json) }

    fun load(json: String) {
        before = json
        blocks.clear()
        broken = try {
            book = if (json.isBlank()) Notebook(listOf(Cell(true, ""))) else Notebook.read(json)
            blocks += book.cells.map { Block(it, changed) }
            null
        } catch (e: IOException) {
            e.message
        }
    }

    /** Whether there is nothing in it that somebody would miss. */
    val blank get() = broken == null && blocks.all { it.text.text.isBlank() && it.outputs.isEmpty() }
    val busy get() = blocks.any { it.run?.going == true }

    /** Takes the cells as they are now. Writing them out takes a while when they hold much, and may happen on another thread. */
    fun content(): () -> String = if (broken == null) Notebook(blocks.map { it.cell() }, book.extra)::write else before.let { text -> { text } }
    fun write() = content()()

    /** All cells as one script. Text becomes comments, and every cell is a batch of its own. */
    fun script() = blocks.joinToString("\nGO\n\n", postfix = "\n") {
        val text = it.text.text.trimEnd()
        // Comments can hold others, so a text that opened one would hide the rest of the script.
        if (it.code) text else "/*\n${text.replace("/*", "/ *").replace("*/", "* /")}\n*/"
    }

    fun add(at: Int, code: Boolean, text: String = "") {
        val extra = if (book.ids) mapOf("id" to JsonPrimitive(UUID.randomUUID().toString())) else emptyMap()
        blocks.add(at, Block(Cell(code, text, extra = JsonObject(extra)), changed))
        changed()
    }

    fun remove(block: Block) {
        blocks.remove(block)
        changed()
    }

    fun move(block: Block, by: Int) {
        val at = blocks.indexOf(block)
        if (at + by !in blocks.indices) return
        blocks.add(at + by, blocks.removeAt(at))
        changed()
    }

    /** Makes SQL out of a text, or a text out of SQL. */
    fun turn(block: Block) {
        blocks[blocks.indexOf(block)] = Block(Cell(!block.code, block.text.text, extra = block.extra), changed)
        changed()
    }

    fun clear() {
        for (block in blocks) if (block.run?.going != true) block.outputs = emptyList()
        changed()
    }

    /** Runs some cells after each other. One that fails ends it, because the next ones may build on it. */
    suspend fun run(tab: Tab, link: Link, some: List<Block>) {
        for (block in some) {
            if (!block.code || block.text.text.isBlank()) continue
            block.outputs = emptyList()
            val run = tab.begin(Mode.RUN)
            block.run = run
            tab.work(link, run) { run.work(it, block.text.text, 0) }.join()
            block.outputs = outputs(run)
            block.run = null
            run.close()
            changed()
            if (run.errors > 0 || run.unwanted) return
        }
    }

    private fun outputs(run: Run): List<Output> {
        // Each result gets at most a quarter of the room that is left, so that later ones find some, too.
        var left = MOST - blocks.sumOf { block -> block.outputs.sumOf { it.bytes } }
        val tables = run.tables.flatMap { rows ->
            var room = maxOf(left / 4, LEAST)
            val kept = (0..<minOf(rows.size, Notebook.ROWS)).asSequence().map { rows.get(it, CELL) }.takeWhile { room -= Notebook.bytes(rows.columns, it); room >= 0 }.toList()
            val table = TableOutput(Lines(rows.columns, kept))
            left -= table.bytes
            listOfNotNull(table, if (kept.size < rows.size) TextOutput("Only the first ${kept.size} rows are kept. Left out: ${rows.size - kept.size}") else null)
        }
        // Neighbours of the same sort share an output, as they share a paragraph on the page.
        val said = ArrayList<TextOutput>()
        for (one in run.said) {
            val text = when (one) {
                is Said -> TextOutput(listOfNotNull(one.head.ifEmpty { null }?.let { "[$it]" }, one.text).joinToString(" "), one.error)
                is Counted -> if (one.table) continue else TextOutput(rows(one.rows))
                else -> continue
            }
            val last = said.lastOrNull()
            if (last?.error == text.error) said[said.lastIndex] = TextOutput(last.text + "\n" + text.text, text.error) else said += text
        }
        return tables + said
    }

    private companion object {
        /** The most bytes of a value that a notebook keeps. */
        const val CELL = 65_535

        // shortcut: messages take room but are not cut, because a run keeps only 5,000 of them; cut them, too, when notebooks still become too large.
        /** About how many bytes all results of a notebook may take in its file, so that the app can open it again. */
        val MOST = Notebook.LARGEST / 2

        /** What a result gets even when there is no room left. */
        const val LEAST = 100_000
    }
}
