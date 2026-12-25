package app.schemaline.data

import app.schemaline.sql.MODULES
import app.schemaline.sql.Sort
import app.schemaline.sql.lex
import app.schemaline.sql.name
import app.schemaline.sql.quote
import app.schemaline.tds.Connection

/** What the app can write for a thing. Nothing of it runs before the user has seen it. */
enum class Action { SELECT, CREATE, ALTER, DROP, EXECUTE }

private val SCRIPTED = setOf(What.TABLE, What.VIEW, What.PROCEDURE, What.FUNCTION, What.TRIGGER, What.SYNONYM, What.TYPE, What.SEQUENCE, What.USER, What.ROLE, What.SCHEMA)

/** What makes sense for a thing in a database. System things can only be read. */
fun Thing.actions() = listOfNotNull(
    Action.SELECT.takeIf { what.rows },
    Action.EXECUTE.takeIf { what == What.PROCEDURE || what == What.FUNCTION && note != "aggregate" },
    Action.CREATE.takeIf { what in SCRIPTED && mark != "xml" && note != "extended" && "CLR" !in note && note != "aggregate" },
    Action.ALTER.takeIf { what.module && mark != "system" && "CLR" !in note && note != "extended" && note != "aggregate" },
    Action.DROP.takeIf { what in SCRIPTED && mark != "system" && mark != "xml" && note != "fixed" },
)

fun Connection.script(thing: Thing, action: Action): String = when (action) {
    Action.SELECT -> "SELECT TOP (1000)\n    ${columns(thing.id).orGone().joinToString(",\n    ") { it.quoted }}\nFROM ${thing.quoted};\n"
    Action.EXECUTE -> execute(thing)
    Action.CREATE -> create(thing)
    Action.ALTER -> definition(thing)?.let(::alter) ?: hidden(thing)
    Action.DROP -> "DROP ${if (thing.forApps) "APPLICATION ROLE" else thing.what.name} ${thing.quoted}${if (thing.what == What.TRIGGER && thing.schema.isEmpty()) " ON DATABASE" else ""};\n"
}

private fun hidden(thing: Thing) = "-- ${thing.label} is encrypted, or you do not have the right to see its script.\n"

/** Whether it is a role that an app takes on with a password, and not one with members. */
private val Thing.forApps get() = what == What.ROLE && note == "application role"

/** The script that made a view, procedure, function or trigger; null when it has none, or the user may not see it. */
private fun Connection.definition(thing: Thing) =
    rows("SELECT OBJECT_DEFINITION(object_id) FROM (SELECT object_id FROM sys.all_objects UNION SELECT object_id FROM sys.triggers) AS o WHERE object_id = CONVERT(int, @p1)", "${thing.id}")
        .orGone()[0][0]?.let { named(it, thing) }

/** Puts the name of the thing into its script. After a renaming the server keeps the old one there, and by now that can be another thing. */
internal fun named(script: String, thing: Thing): String {
    val words = lex(script).filter { it.sort != Sort.SPACE && it.sort != Sort.COMMENT }
    val first = words.indexOfFirst { word -> MODULES.any { word.isWord(script, it) } } + 1
    var last = first
    while (words.getOrNull(last + 1)?.isSign(script, '.') == true) last += 2
    if ((first..last step 2).map { words[it].name(script) } == listOf(thing.schema, thing.name).filter(String::isNotEmpty)) return script
    return script.replaceRange(words[first].start, words[last].end, thing.quoted)
}

/** Turns the first CREATE or CREATE OR ALTER of a script into ALTER. */
internal fun alter(script: String): String {
    val words = lex(script).filter { it.sort != Sort.SPACE && it.sort != Sort.COMMENT }
    val create = words.indexOfFirst { it.isWord(script, "CREATE") }
    if (create < 0) return script
    val last = if (words.getOrNull(create + 1)?.isWord(script, "OR") == true) create + 2 else create
    return script.replaceRange(words[create].start, words[last].end, "ALTER")
}

private fun Connection.execute(thing: Thing): String {
    val all = parameters(thing.id)
    val given = all.filter { it.name.isNotEmpty() }
    // A value in angle brackets is not SQL, so nothing can run before the user has put a real one there.
    if (thing.what == What.FUNCTION) {
        val call = "${thing.quoted}(${given.joinToString { "<${it.name.drop(1)} ${it.note}>" }})"
        return if (thing.note.startsWith("table")) "SELECT *\nFROM $call;\n" else "SELECT $call AS result;\n"
    }
    val back = given.filter { it.mark == "output" }
    return buildString {
        for (p in back) append("DECLARE ${p.name} ${p.note};\n")
        if (back.isNotEmpty()) append('\n')
        append("EXECUTE ${thing.quoted}")
        append(given.joinToString(",") { "\n    ${it.name} = " + if (it.mark == "output") "${it.name} OUTPUT" else "<${it.note}>" })
        append(";\n")
        if (back.isNotEmpty()) append("\nSELECT ${back.joinToString { "${it.name} AS ${quote(it.name.drop(1))}" }};\n")
    }
}

private fun Connection.create(thing: Thing): String = when (thing.what) {
    What.TABLE -> table(thing)
    What.SYNONYM -> "CREATE SYNONYM ${thing.quoted} FOR ${thing.note};\n"
    What.SEQUENCE -> rows(
        """
        SELECT TYPE_NAME(user_type_id), CONVERT(varchar(40), start_value), CONVERT(varchar(40), increment), CONVERT(varchar(40), minimum_value), CONVERT(varchar(40), maximum_value), is_cycling,
            CASE WHEN is_cached = 0 THEN 'NO CACHE' ELSE 'CACHE' + ISNULL(' ' + CONVERT(varchar(10), cache_size), '') END
        FROM sys.sequences WHERE object_id = CONVERT(int, @p1)
        """,
        "${thing.id}",
    ).orGone()[0].let { "CREATE SEQUENCE ${thing.quoted} AS ${it[0]}\n    START WITH ${it[1]}\n    INCREMENT BY ${it[2]}\n    MINVALUE ${it[3]}\n    MAXVALUE ${it[4]}\n    ${if (it[5] == "1") "CYCLE" else "NO CYCLE"}\n    ${it[6]};\n" }
    What.TYPE -> if (thing.mark == "table") {
        val id = rows("SELECT type_table_object_id FROM sys.table_types WHERE user_type_id = CONVERT(int, @p1)", "${thing.id}").orGone()[0][0]!!.toInt()
        "CREATE TYPE ${thing.quoted} AS TABLE (\n    ${(columnLines(id, named = false) + ruleLines(id, named = false)).joinToString(",\n    ")}\n);\n"
    } else {
        val (type, nullable) = rows("SELECT ${TYPE.replace("t.is_user_defined = 1", "1 = 0")}, c.is_nullable FROM sys.types AS c JOIN sys.types AS t ON t.user_type_id = c.system_type_id WHERE c.user_type_id = CONVERT(int, @p1)", "${thing.id}").orGone()[0]
        "CREATE TYPE ${thing.quoted} FROM $type ${if (nullable == "1") "NULL" else "NOT NULL"};\n"
    }
    What.USER -> rows("SELECT SUSER_SNAME(sid), default_schema_name, type, authentication_type FROM sys.database_principals WHERE principal_id = CONVERT(int, @p1)", "${thing.id}").orGone()[0]
        .let { (login, schema, type, how) ->
            val source = when {
                type == "E" || type == "X" -> " FROM EXTERNAL PROVIDER"
                how == "2" -> " WITH PASSWORD = N'<password>'"
                how == "0" || login == null -> " WITHOUT LOGIN"
                else -> " FOR LOGIN ${quote(login)}"
            }
            "CREATE USER ${thing.quoted}$source${schema?.let { (if ("WITH P" in source) ", " else " WITH ") + "DEFAULT_SCHEMA = ${quote(it)}" }.orEmpty()};\n"
        }
    What.ROLE -> if (thing.forApps) {
        val schema = rows("SELECT default_schema_name FROM sys.database_principals WHERE principal_id = CONVERT(int, @p1)", "${thing.id}").orGone()[0][0]
        "CREATE APPLICATION ROLE ${thing.quoted} WITH PASSWORD = N'<password>'${schema?.let { ", DEFAULT_SCHEMA = ${quote(it)}" }.orEmpty()};\n"
    } else {
        val members = rows("SELECT USER_NAME(member_principal_id) FROM sys.database_role_members WHERE role_principal_id = CONVERT(int, @p1) ORDER BY 1", "${thing.id}")
        "CREATE ROLE ${thing.quoted};\n" + members.joinToString("") { "ALTER ROLE ${thing.quoted} ADD MEMBER ${quote(it[0]!!)};\n" }
    }
    What.SCHEMA -> "CREATE SCHEMA ${thing.quoted} AUTHORIZATION ${quote(thing.note)};\n"
    else -> definition(thing)?.let { it.trimEnd() + "\n" } ?: hidden(thing)
}

/** The lines that make the columns of a table or table type. */
private fun Connection.columnLines(id: Int, named: Boolean) = rows(
    """
    SELECT c.name, $TYPE, c.is_nullable, CONVERT(varchar(40), n.seed_value), CONVERT(varchar(40), n.increment_value), m.definition, m.is_persisted, d.name, d.definition,
        CASE WHEN c.collation_name <> CONVERT(nvarchar(128), DATABASEPROPERTYEX(DB_NAME(), 'Collation')) AND t.is_user_defined = 0 THEN c.collation_name END, c.is_rowguidcol, c.is_sparse
    FROM sys.columns AS c JOIN sys.types AS t ON t.user_type_id = c.user_type_id
    LEFT JOIN sys.identity_columns AS n ON n.object_id = c.object_id AND n.column_id = c.column_id
    LEFT JOIN sys.computed_columns AS m ON m.object_id = c.object_id AND m.column_id = c.column_id
    LEFT JOIN sys.default_constraints AS d ON d.object_id = c.default_object_id
    WHERE c.object_id = CONVERT(int, @p1) ORDER BY c.column_id
    """,
    "$id",
).orGone().map { c ->
    buildString {
        append(quote(c[0]!!))
        if (c[5] != null) append(" AS ${c[5]}${if (c[6] == "1") " PERSISTED" else ""}")
        else {
            append(" ${c[1]}")
            c[9]?.let { append(" COLLATE $it") }
            if (c[11] == "1") append(" SPARSE")
            if (c[3] != null) append(" IDENTITY(${c[3]}, ${c[4]})")
            if (c[10] == "1") append(" ROWGUIDCOL")
            append(if (c[2] == "1") " NULL" else " NOT NULL")
            c[8]?.let { append(if (named) " CONSTRAINT ${quote(c[7]!!)} DEFAULT $it" else " DEFAULT $it") }
        }
    }
}

/** An index or key with its columns: name, kind, uniqueness, key columns, included columns and filter. */
private class Index(val name: String, val type: String, val primary: Boolean, val constraint: Boolean, val unique: Boolean, val filter: String?, val columns: MutableList<String> = ArrayList(), val included: MutableList<String> = ArrayList())

private fun Connection.indexesOf(id: Int): List<Index> {
    val found = LinkedHashMap<String, Index>()
    for (r in rows(
        """
        SELECT i.index_id, i.name, i.type_desc, i.is_primary_key, i.is_unique_constraint, i.is_unique, i.filter_definition, c.name, ic.is_descending_key, ic.is_included_column
        FROM sys.indexes AS i JOIN sys.index_columns AS ic ON ic.object_id = i.object_id AND ic.index_id = i.index_id
        JOIN sys.columns AS c ON c.object_id = ic.object_id AND c.column_id = ic.column_id
        WHERE i.object_id = CONVERT(int, @p1) AND i.type > 0 AND i.is_hypothetical = 0 AND $CHOSEN ORDER BY i.index_id, ic.key_ordinal, ic.index_column_id
        """,
        "$id",
    )) {
        val index = found.getOrPut(r[0]!!) { Index(r[1]!!, r[2]!!, r[3] == "1", r[4] == "1", r[5] == "1", r[6]) }
        if (r[9] == "1") index.included += quote(r[7]!!) else index.columns += quote(r[7]!!) + if (r[8] == "1") " DESC" else ""
    }
    return found.values.toList()
}

private fun Connection.ruleLines(id: Int, named: Boolean, indexes: List<Index> = indexesOf(id)): List<String> {
    fun start(name: String) = if (named) "CONSTRAINT ${quote(name)} " else ""
    return indexes.filter { it.primary || it.constraint }.map { "${start(it.name)}${if (it.primary) "PRIMARY KEY" else "UNIQUE"} ${it.type} (${it.columns.joinToString()})" } +
        rows("SELECT name, definition FROM sys.check_constraints WHERE parent_object_id = CONVERT(int, @p1) ORDER BY name", "$id").map { "${start(it[0]!!)}CHECK ${it[1]}" }
}

private fun Connection.table(thing: Thing): String {
    val id = thing.id
    // shortcut: these options need settings that the script does not know; add them when somebody needs such tables.
    val special = unlessRefused { rows("SELECT is_memory_optimized, temporal_type, (SELECT COUNT(*) FROM sys.columns AS c WHERE c.object_id = t.object_id AND $INTERNAL) FROM sys.tables AS t WHERE object_id = CONVERT(int, @p1)", "$id") }?.firstOrNull()
    if (special != null && special[2] != "0") return "-- ${thing.label} belongs to a graph. This app cannot write its script.\n"
    val indexes = indexesOf(id)
    return buildString {
        if (special != null && (special[0] == "1" || special[1] != "0")) append("-- This table lives in memory or keeps its history. The script leaves that out.\n")
        append("CREATE TABLE ${thing.quoted} (\n    ")
        append((columnLines(id, named = true) + ruleLines(id, named = true, indexes)).joinToString(",\n    "))
        append("\n);\n")
        for (f in rows(
            """
            SELECT f.name, OBJECT_SCHEMA_NAME(f.referenced_object_id), OBJECT_NAME(f.referenced_object_id), f.delete_referential_action_desc, f.update_referential_action_desc,
                STUFF((SELECT ', ' + QUOTENAME(COL_NAME(c.parent_object_id, c.parent_column_id)) FROM sys.foreign_key_columns AS c WHERE c.constraint_object_id = f.object_id ORDER BY c.constraint_column_id FOR XML PATH(''), TYPE).value('.', 'nvarchar(max)'), 1, 2, ''),
                STUFF((SELECT ', ' + QUOTENAME(COL_NAME(c.referenced_object_id, c.referenced_column_id)) FROM sys.foreign_key_columns AS c WHERE c.constraint_object_id = f.object_id ORDER BY c.constraint_column_id FOR XML PATH(''), TYPE).value('.', 'nvarchar(max)'), 1, 2, '')
            FROM sys.foreign_keys AS f WHERE f.parent_object_id = CONVERT(int, @p1) ORDER BY f.name
            """,
            "$id",
        )) {
            append("GO\nALTER TABLE ${thing.quoted} ADD CONSTRAINT ${quote(f[0]!!)} FOREIGN KEY (${f[5]})\n    REFERENCES ${quote(f[1]!!)}.${quote(f[2]!!)} (${f[6]})")
            if (f[3] != "NO_ACTION") append(" ON DELETE ${f[3]!!.replace('_', ' ')}")
            if (f[4] != "NO_ACTION") append(" ON UPDATE ${f[4]!!.replace('_', ' ')}")
            append(";\n")
        }
        for (i in indexes) if (!i.primary && !i.constraint) {
            append("GO\n")
            when (i.type) {
                "CLUSTERED COLUMNSTORE" -> append("CREATE CLUSTERED COLUMNSTORE INDEX ${quote(i.name)} ON ${thing.quoted};\n")
                "NONCLUSTERED COLUMNSTORE" -> append("CREATE NONCLUSTERED COLUMNSTORE INDEX ${quote(i.name)} ON ${thing.quoted} (${(i.columns + i.included).joinToString()})${i.filter?.let { " WHERE $it" }.orEmpty()};\n")
                "CLUSTERED", "NONCLUSTERED" -> {
                    append("CREATE ${if (i.unique) "UNIQUE " else ""}${i.type} INDEX ${quote(i.name)} ON ${thing.quoted} (${i.columns.joinToString()})")
                    if (i.included.isNotEmpty()) append(" INCLUDE (${i.included.joinToString()})")
                    i.filter?.let { append(" WHERE $it") }
                    append(";\n")
                }
                else -> append("-- The index ${quote(i.name)} is left out, because it is of the kind ${i.type}.\n")
            }
        }
    }
}
