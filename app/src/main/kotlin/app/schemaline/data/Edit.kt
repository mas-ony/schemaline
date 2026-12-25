package app.schemaline.data

import app.schemaline.sql.quote
import app.schemaline.tds.Column
import app.schemaline.tds.Connection
import app.schemaline.tds.Kind
import app.schemaline.tds.Listener
import app.schemaline.tds.Message
import app.schemaline.tds.SqlError
import java.io.IOException

/** A column of a table that is edited. [type] is the plain type of the server, and [fixed] columns fill themselves. */
class Field(val name: String, val type: String, val collation: String?, val nullable: Boolean, val fixed: Boolean, val automatic: Boolean, val key: Boolean) {
    private val base get() = type.substringBefore('(')
    val long get() = "max" in type || base == "xml" || base == "text" || base == "ntext"
    val bit get() = type == "bit"
    val kind get() = when (base) {
        "bit", "tinyint", "smallint", "int", "bigint", "decimal", "numeric", "money", "smallmoney", "float", "real" -> Kind.NUMBER
        "date", "time", "datetime", "datetime2", "smalldatetime", "datetimeoffset" -> Kind.DATE
        "binary", "varbinary", "image" -> Kind.BINARY
        else -> Kind.TEXT
    }

    /** The parameter as a value of this column. [exact] is for finding a row; a new text goes in as it is, so that the server refuses one that is too long. */
    fun value(parameter: String, exact: Boolean = false) = when {
        base == "text" || base == "ntext" -> parameter
        // The alphabet of the column counts here, and not the one of the database.
        kind == Kind.TEXT -> if (exact || base == "uniqueidentifier" || base == "xml") "CONVERT($type, $parameter${collation?.let { " COLLATE $it" }.orEmpty()})" else parameter
        base == "image" -> "CONVERT(varbinary(max), $parameter, 1)"
        kind == Kind.BINARY -> if (exact) "CONVERT($type, $parameter, 1)" else "CONVERT(varbinary(max), $parameter, 1)"
        // An emptied field is NULL. The server alone would make 0 of it, or the year 1900.
        kind == Kind.DATE -> "CONVERT($type, NULLIF($parameter, N''), 121)"
        // Straight to money, 12,50 would become 1250.
        base == "money" || base == "smallmoney" -> "CONVERT($type, CONVERT(decimal(19, 4), NULLIF($parameter, N'')))"
        else -> "CONVERT($type, NULLIF($parameter, N''))"
    }
}

/** A table that can be edited, with the columns that tell its rows apart. Without such a key it can only be read. */
class Sheet(val thing: Thing, val fields: List<Field>) {
    val key = fields.indices.filter { fields[it].key }
    val editable get() = key.isNotEmpty()
}

/** Somebody else deleted the row or changed its key. */
class RowGone : IOException()

fun Connection.sheet(thing: Thing): Sheet {
    val rows = rows(
        """
        SELECT c.name, CASE WHEN t.name IS NULL OR b.name IN ('sql_variant', 'timestamp') THEN '' ELSE ${TYPE.replace("t.is_user_defined = 1", "1 = 0").replace("t.name", "b.name")} END, c.is_nullable,
            CASE WHEN c.is_identity = 1 OR c.is_computed = 1 OR COLUMNPROPERTY(c.object_id, c.name, 'GeneratedAlwaysType') <> 0 OR c.name LIKE '${'$'}node[_]id[_]%' OR c.name LIKE '${'$'}edge[_]id[_]%' THEN 1 ELSE 0 END, CASE WHEN c.default_object_id <> 0 THEN 1 ELSE 0 END,
            CASE WHEN EXISTS (SELECT 1 FROM sys.index_columns AS k WHERE k.object_id = c.object_id AND k.column_id = c.column_id AND k.is_included_column = 0 AND k.index_id = (
                SELECT TOP (1) i.index_id FROM sys.indexes AS i WHERE i.object_id = c.object_id AND i.is_unique = 1 AND i.has_filter = 0 AND i.is_disabled = 0
                    AND NOT EXISTS (SELECT 1 FROM sys.index_columns AS n JOIN sys.columns AS x ON x.object_id = n.object_id AND x.column_id = n.column_id WHERE n.object_id = i.object_id AND n.index_id = i.index_id AND n.is_included_column = 0 AND x.is_nullable = 1)
                ORDER BY i.is_primary_key DESC, i.index_id)) THEN 1 ELSE 0 END, c.collation_name
        FROM sys.columns AS c JOIN sys.types AS t ON t.user_type_id = c.user_type_id
        LEFT JOIN sys.types AS b ON b.user_type_id = CASE WHEN t.name = 'vector' THEN c.user_type_id ELSE c.system_type_id END
        WHERE c.object_id = CONVERT(int, @p1) AND NOT $INTERNAL ORDER BY c.column_id
        """,
        "${thing.id}",
    ).orGone()
    return Sheet(thing, rows.map { Field(it[0]!!, it[1].orEmpty(), it[6], it[2] == "1", it[3] == "1" || it[1].isNullOrEmpty(), it[4] == "1", it[5] == "1" && !it[1].isNullOrEmpty()) })
}

/** The query that shows a table for editing. [where] and [order] are what the user wrote, in SQL. */
fun Sheet.query(most: Int, where: String, order: String) = buildString {
    append("SELECT TOP ($most) ${fields.joinToString { quote(it.name) }}\nFROM ${thing.quoted}")
    if (where.isNotBlank()) append("\nWHERE $where")
    val by = order.ifBlank { key.joinToString { quote(fields[it].name) } }
    if (by.isNotEmpty()) append("\nORDER BY $by")
}

/** Collects the values and gives each its name. */
private class Parameters {
    val values = ArrayList<String?>()
    fun add(value: String?): String {
        values += value
        return "@p${values.size}"
    }
}

private fun Sheet.isRow(row: Array<String?>, parameters: Parameters) = key.joinToString(" AND ") { "${quote(fields[it].name)} = ${fields[it].value(parameters.add(row[it]), exact = true)}" }

/** Runs a change and gives the row as it is afterwards, because triggers and defaults may have had their say. */
private fun Connection.changed(sheet: Sheet, parameters: Parameters, change: (output: String) -> String): Array<String?> {
    val keys = sheet.key.map { sheet.fields[it] }
    val sql = """
        SET NOCOUNT ON; SET XACT_ABORT ON;
        DECLARE @changed TABLE (${keys.indices.joinToString { "k$it ${keys[it].type}" + keys[it].collation?.let { c -> " COLLATE $c" }.orEmpty() }});
        ${change("OUTPUT ${keys.joinToString { "inserted." + quote(it.name) }} INTO @changed")};
        SELECT ${sheet.fields.joinToString { "t." + quote(it.name) }} FROM ${sheet.thing.quoted} AS t JOIN @changed AS c ON ${keys.indices.joinToString(" AND ") { "t.${quote(keys[it].name)} = c.k$it" }};
    """
    // With a trigger the answer can hold other results, too. The row is in the last one.
    return rows(sql, *parameters.values.toTypedArray()).lastOrNull { it.size == sheet.fields.size } ?: throw RowGone()
}

/** Changes the cells in [values], which are given by the number of their column, and gives the new row. */
fun Connection.update(sheet: Sheet, row: Array<String?>, values: Map<Int, String?>): Array<String?> {
    val parameters = Parameters()
    val set = values.entries.joinToString { (i, value) -> "${quote(sheet.fields[i].name)} = ${sheet.fields[i].value(parameters.add(value))}" }
    return changed(sheet, parameters) { output -> "UPDATE ${sheet.thing.quoted} SET $set $output WHERE ${sheet.isRow(row, parameters)}" }
}

/** Adds a row. Columns that are not in [values] get their default. */
fun Connection.insert(sheet: Sheet, values: Map<Int, String?>): Array<String?> {
    val parameters = Parameters()
    val names = values.keys.joinToString { quote(sheet.fields[it].name) }
    val given = values.entries.joinToString { (i, value) -> sheet.fields[i].value(parameters.add(value)) }
    return changed(sheet, parameters) { output -> if (values.isEmpty()) "INSERT ${sheet.thing.quoted} $output DEFAULT VALUES" else "INSERT ${sheet.thing.quoted} ($names) $output VALUES ($given)" }
}

fun Connection.delete(sheet: Sheet, row: Array<String?>) {
    val parameters = Parameters()
    val gone = rows("SET NOCOUNT ON; DELETE FROM ${sheet.thing.quoted} WHERE ${sheet.isRow(row, parameters)}; SELECT @@ROWCOUNT", *parameters.values.toTypedArray())
    if (gone.last()[0] == "0") throw RowGone()
}

/** Fills [rows] with what a query gives, and throws the first error. */
fun Connection.fill(sql: String, open: (List<Column>) -> Rows): Rows {
    var rows: Rows? = null
    var error: Message? = null
    execute(sql, object : Listener {
        override fun columns(columns: List<Column>) { if (rows == null) rows = open(columns) }
        override fun row(values: Array<String?>) { rows?.add(values) }
        override fun message(message: Message) { if (message.error && error == null) error = message }
        override fun cut() { rows?.cut = true }
    })
    error?.let {
        rows?.close()
        throw SqlError(it)
    }
    return rows ?: throw IOException("The server sent no rows")
}
