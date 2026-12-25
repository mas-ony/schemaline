package app.schemaline.data

import app.schemaline.tds.Column
import java.io.IOException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** What a cell of SQL answered: a result, or something that was said. [json] is what its file has for it, which can be more than the app shows. */
sealed class Output(val json: JsonObject?) {
    /** About how many bytes it takes in the file. */
    abstract val bytes: Int
}
class TableOutput(val table: Lines, json: JsonObject? = null) : Output(json) {
    override val bytes by lazy { table.rows.sumOf { Notebook.bytes(table.columns, it) } }
}
class TextOutput(val text: String, val error: Boolean = false, json: JsonObject? = null) : Output(json) {
    override val bytes get() = text.length
}

/** A cell of SQL, or of text in Markdown. [extra] is what its file has for it besides the text and the outputs. */
class Cell(val code: Boolean, val text: String, val outputs: List<Output> = emptyList(), val extra: JsonObject = JsonObject(emptyMap()))

/**
 * Cells of SQL and text in the .ipynb format, which Jupyter made and which other SQL tools read, too. [extra] is what
 * its file has besides the cells.
 */
class Notebook(val cells: List<Cell>, val extra: JsonObject = JsonObject(emptyMap())) {
    /** Whether every cell must have an id, as it is since version 4.5 of the format. */
    val ids get() = (extra["nbformat_minor"].text().toIntOrNull() ?: 0) >= 5

    fun write(): String {
        val root = JsonObject(extra + buildJsonObject {
            put("metadata", JsonObject(JsonObject(mapOf(
                "kernelspec" to buildJsonObject { put("name", "SQL"); put("display_name", "SQL"); put("language", "sql") },
                "language_info" to buildJsonObject { put("name", "sql"); put("version", "") },
            )) + extra.obj("metadata")))
            put("nbformat_minor", extra["nbformat_minor"] ?: JsonPrimitive(2))
            put("nbformat", 4)
            put("cells", JsonArray(cells.map(::write)))
        })
        return FORM.encodeToString(JsonElement.serializer(), root) + "\n"
    }

    private fun write(cell: Cell) = buildJsonObject {
        put("cell_type", if (cell.code) "code" else if (cell.extra["cell_type"].text() == "raw") "raw" else "markdown")
        put("source", lines(cell.text))
        put("metadata", cell.extra.obj("metadata"))
        // The rest stays as the file had it, such as pictures. Not every sort of cell may have all of it.
        for ((name, value) in cell.extra) when (name) {
            "cell_type", "metadata", "execution_count" -> Unit
            "attachments" -> if (!cell.code) put(name, value)
            else -> put(name, value)
        }
        if (!cell.code) return@buildJsonObject
        put("execution_count", cell.extra["execution_count"]?.takeIf { cell.outputs.all { it.json != null } } ?: JsonNull)
        put("outputs", JsonArray(cell.outputs.map { it.json ?: write(it) }))
    }

    private fun write(output: Output) = buildJsonObject {
        when (output) {
            is TextOutput -> if (output.error) {
                put("output_type", "error")
                put("ename", "")
                put("evalue", output.text)
                put("traceback", JsonArray(emptyList()))
            } else {
                put("output_type", "stream")
                put("name", "stdout")
                put("text", lines(output.text + "\n"))
            }
            is TableOutput -> {
                put("output_type", "execute_result")
                put("metadata", JsonObject(emptyMap()))
                put("execution_count", JsonNull)
                put("data", buildJsonObject {
                    put(RESOURCE, resource(output.table))
                    put("text/html", html(output.table))
                })
            }
        }
    }

    private fun resource(table: Lines): JsonObject {
        val names = table.columns.titles()
        return buildJsonObject {
            put("schema", buildJsonObject { put("fields", JsonArray(names.map { buildJsonObject { put("name", it) } })) })
            put("data", JsonArray(table.rows.map { row -> JsonObject(names.indices.associate { names[it] to JsonPrimitive(row[it]) }) }))
        }
    }

    private fun html(table: Lines): JsonArray {
        fun row(tag: String, values: List<String?>) = JsonPrimitive(values.joinToString("", "<tr>", "</tr>") { "<$tag>${(it ?: "NULL").replace("&", "&amp;").replace("<", "&lt;")}</$tag>" })
        return JsonArray(listOf(JsonPrimitive("<table>"), row("th", table.columns.titles())) + table.rows.map { row("td", it.asList()) } + JsonPrimitive("</table>"))
    }

    companion object {
        private const val RESOURCE = "application/vnd.dataresource+json"
        private val FORM = Json { prettyPrint = true; prettyPrintIndent = "  " }

        /** The most rows of a result that stay in a notebook. */
        const val ROWS = 1000

        /** The most bytes of a file that this phone can open. While a notebook is written out, it needs about twelve times its size in the memory. */
        val LARGEST = minOf(16_000_000L, Runtime.getRuntime().maxMemory() / 20).toInt()

        /** About how many bytes a row takes in the file. It stands there twice: with the names of the columns, and as a table for other programs. */
        fun bytes(columns: List<Column>, row: Array<String?>) = row.indices.sumOf { 40 + columns[it].name.length + 2 * JsonPrimitive(row[it]).toString().toByteArray().size }

        private fun lines(text: String) = JsonArray(Regex("[^\n]*\n|[^\n]+$").findAll(text).map { JsonPrimitive(it.value) }.toList())
        private fun JsonElement?.text(): String = when (this) {
            is JsonArray -> joinToString("") { it.text() }
            is JsonPrimitive -> contentOrNull.orEmpty()
            else -> ""
        }
        private fun JsonObject.obj(name: String) = get(name) as? JsonObject ?: JsonObject(emptyMap())

        fun read(json: String): Notebook = try {
            val root = Json.parseToJsonElement(json) as JsonObject
            Notebook((root["cells"] as JsonArray).map { cell(it as JsonObject) }, JsonObject(root - "cells"))
        } catch (e: Exception) {
            throw IOException("This is not a notebook", e)
        }

        private fun cell(cell: JsonObject): Cell {
            val outputs = (cell["outputs"] as? JsonArray).orEmpty().map { it as JsonObject }.map { output ->
                val data = output.obj("data")
                val table = data[RESOURCE] as? JsonObject
                when {
                    table != null -> TableOutput(table(table), output)
                    output["output_type"].text() == "error" -> TextOutput(output["evalue"].text(), true, output)
                    else -> TextOutput((output["text"].text() + data["text/plain"].text().ifEmpty { data["text/html"].text().replace(Regex("<[^>]*>"), "") }).trimEnd('\n'), json = output)
                }
            }
            return Cell(cell["cell_type"].text() == "code", cell["source"].text(), outputs, JsonObject(cell - "source" - "outputs"))
        }

        private fun table(resource: JsonObject): Lines {
            val names = (resource.obj("schema")["fields"] as? JsonArray).orEmpty().map { (it as JsonObject)["name"].text() }
            // Older files number the values, newer ones name them.
            return Lines(names.map { Column(it, "") }, (resource["data"] as? JsonArray).orEmpty().map { row ->
                Array(names.size) { i -> ((row as JsonObject)[names[i]] ?: row["$i"])?.let { (it as? JsonPrimitive)?.contentOrNull } }
            })
        }
    }
}
