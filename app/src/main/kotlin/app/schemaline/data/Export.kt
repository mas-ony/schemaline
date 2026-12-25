package app.schemaline.data

import app.schemaline.tds.Column
import app.schemaline.tds.Kind
import java.io.IOException
import java.io.OutputStream
import java.io.Writer
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.serialization.json.JsonPrimitive

enum class Format(val extension: String, val mime: String) {
    CSV("csv", "text/csv"),
    EXCEL("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
    JSON("json", "application/json"),
    MARKDOWN("md", "text/markdown"),
    XML("xml", "application/xml"),
}

/** What Excel can hold in a sheet and in a cell. */
const val EXCEL_ROWS = 1_048_575
private const val EXCEL_CELL = 32_767

/** Names for the columns that are all different and never empty, as JSON and tables need them. */
fun List<Column>.titles(): List<String> {
    val taken = HashSet<String>()
    return mapIndexed { i, column ->
        val name = column.name.ifEmpty { "Column${i + 1}" }
        generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name ($it)" }.first { taken.add(it) }
    }
}

/** Writes a result to a file of another program. [rows] says which rows and in what order; null means all. */
fun Table.export(format: Format, out: OutputStream, rows: IntArray? = null) {
    // Without this a file could end in rows of NULL.
    fun row(i: Int) = get(i).also { if (closed) throw IOException("A new result took the place of this one before all of it was written") }
    val all = sequence { if (rows == null) for (i in 0 until size) yield(row(i)) else for (i in rows) yield(row(i)) }
    if (format == Format.EXCEL) return excel(all, out)
    val writer = out.bufferedWriter()
    when (format) {
        Format.CSV -> csv(all, writer)
        Format.JSON -> json(all, writer)
        Format.MARKDOWN -> markdown(all, writer)
        else -> xml(all, writer)
    }
    writer.flush()
}

private fun Table.csv(rows: Sequence<Array<String?>>, out: Writer) {
    fun line(values: List<String?>) = out.write(values.joinToString(",", postfix = "\r\n") { v ->
        if (v == null) "" else if (v.isEmpty() || v.any { it == ',' || it == '"' || it == '\n' || it == '\r' } || v[0] == ' ' || v.last() == ' ') "\"" + v.replace("\"", "\"\"") + "\"" else v
    })
    line(columns.map { it.name })
    for (row in rows) line(row.asList())
}

/** The value as JSON: numbers and bits without quotes. */
fun Column.json(value: String?): String = when {
    value == null -> "null"
    type == "bit" -> if (value == "1") "true" else "false"
    kind == Kind.NUMBER && (value.toDoubleOrNull()?.isFinite() == true) -> value
    else -> JsonPrimitive(value).toString()
}

private fun Table.json(rows: Sequence<Array<String?>>, out: Writer) {
    val names = columns.titles().map { JsonPrimitive(it).toString() }
    out.write("[")
    var first = true
    for (row in rows) {
        out.write(if (first) "\n  {" else ",\n  {")
        first = false
        out.write(row.indices.joinToString(", ") { "${names[it]}: ${columns[it].json(row[it])}" })
        out.write("}")
    }
    out.write("\n]\n")
}

private fun Table.markdown(rows: Sequence<Array<String?>>, out: Writer) {
    fun line(values: List<String>) = out.write(values.joinToString(" | ", "| ", " |\n"))
    fun safe(value: String?) = (value ?: "NULL").replace("\\", "\\\\").replace("|", "\\|").replace(Regex("\r\n|\r|\n"), "<br>")
    line(columns.titles().map(::safe))
    line(columns.map { if (it.kind == Kind.NUMBER) "---:" else "---" })
    for (row in rows) line(row.map(::safe))
}

/** Without the characters that XML cannot have. */
private fun escaped(text: String) = buildString(text.length + 8) {
    for (c in text) when {
        c == '&' -> append("&amp;")
        c == '<' -> append("&lt;")
        c == '>' -> append("&gt;")
        c == '"' -> append("&quot;")
        c == '\r' -> append("&#13;")
        c < ' ' && c != '\n' && c != '\t' || c == '\uFFFE' || c == '\uFFFF' -> Unit
        else -> append(c)
    }
}

private fun Table.xml(rows: Sequence<Array<String?>>, out: Writer) {
    val names = columns.titles().map(::escaped)
    out.write("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<rows>\n")
    for (row in rows) {
        out.write("  <row>\n")
        for (i in row.indices) out.write("    <column name=\"${names[i]}\"" + (row[i]?.let { ">${escaped(it)}</column>\n" } ?: " null=\"true\" />\n"))
        out.write("  </row>\n")
    }
    out.write("</rows>\n")
}

/** A workbook with one sheet: numbers and dates are real ones, and the names of the columns stay in view. */
private fun Table.excel(rows: Sequence<Array<String?>>, out: OutputStream) {
    val zip = ZipOutputStream(out)
    fun file(name: String, text: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n$text").toByteArray())
        zip.closeEntry()
    }
    val main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
    val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    val package_ = "http://schemas.openxmlformats.org/package/2006"
    file("[Content_Types].xml", "<Types xmlns=\"$package_/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/></Types>")
    file("_rels/.rels", "<Relationships xmlns=\"$package_/relationships\"><Relationship Id=\"rId1\" Type=\"$office/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>")
    file("xl/workbook.xml", "<workbook xmlns=\"$main\" xmlns:r=\"$office\"><sheets><sheet name=\"Result\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>")
    file("xl/_rels/workbook.xml.rels", "<Relationships xmlns=\"$package_/relationships\"><Relationship Id=\"rId1\" Type=\"$office/worksheet\" Target=\"worksheets/sheet1.xml\"/><Relationship Id=\"rId2\" Type=\"$office/styles\" Target=\"styles.xml\"/></Relationships>")
    file("xl/styles.xml", "<styleSheet xmlns=\"$main\"><numFmts count=\"2\"><numFmt numFmtId=\"164\" formatCode=\"yyyy\\-mm\\-dd\"/><numFmt numFmtId=\"165\" formatCode=\"yyyy\\-mm\\-dd\\ hh:mm:ss\"/></numFmts><fonts count=\"2\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font></fonts><fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills><borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs><cellXfs count=\"4\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/><xf numFmtId=\"0\" fontId=\"1\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyFont=\"1\"/><xf numFmtId=\"164\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/><xf numFmtId=\"165\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/></cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>")
    zip.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
    val sheet = zip.bufferedWriter()
    fun text(value: String, style: Int = 0) = sheet.write("<c t=\"inlineStr\"${if (style > 0) " s=\"$style\"" else ""}><is><t xml:space=\"preserve\">${escaped(value.take(EXCEL_CELL))}</t></is></c>")
    sheet.write("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<worksheet xmlns=\"$main\"><sheetViews><sheetView workbookViewId=\"0\"><pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/></sheetView></sheetViews><sheetData><row>")
    for (title in columns.titles()) text(title, 1)
    sheet.write("</row>")
    for (row in rows.take(EXCEL_ROWS)) {
        sheet.write("<row>")
        for (i in row.indices) {
            val value = row[i]
            val day = if (value != null && columns[i].kind == Kind.DATE) serial(value) else null
            when {
                value == null -> sheet.write("<c/>")
                day != null -> sheet.write("<c s=\"${if (value.length == 10) 2 else 3}\"><v>$day</v></c>")
                // Excel keeps 15 digits. A longer number stays complete as a text.
                columns[i].kind == Kind.NUMBER && value.count(Char::isDigit) <= 15 && value.toDoubleOrNull()?.isFinite() == true -> sheet.write("<c><v>$value</v></c>")
                else -> text(value)
            }
        }
        sheet.write("</row>")
    }
    sheet.write("</sheetData></worksheet>")
    sheet.flush()
    zip.closeEntry()
    zip.finish()
}

/** A day as Excel counts it, or null when it cannot: before March 1900, with an offset, or a time alone. */
private fun serial(value: String): String? {
    if (value.length < 10 || value[4] != '-' || value.length !in setOf(10, 19) && !(value.length in 20..27 && value[19] == '.')) return null
    val time = if (value.length == 10) LocalDate.parse(value).atStartOfDay() else LocalDateTime.parse(value.replace(' ', 'T'))
    if (time.year < 1901) return null
    val days = ChronoUnit.DAYS.between(LocalDate.of(1899, 12, 30), time.toLocalDate())
    return if (value.length == 10) "$days" else (days + time.toLocalTime().toNanoOfDay() / 86_400e9).toString()
}
