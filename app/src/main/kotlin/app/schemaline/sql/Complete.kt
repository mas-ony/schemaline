package app.schemaline.sql

import app.schemaline.data.Thing
import app.schemaline.data.What

enum class Hint { COLUMN, SOURCE, OBJECT, SCHEMA, VARIABLE, FUNCTION, KEYWORD }

/** A suggestion. [text] takes the place of what was typed so far. */
class Offer(val text: String, val label: String, val note: String, val hint: Hint)

/** A table that a statement reads or writes, with the name that it goes by there. */
class Source(val alias: String, val schema: String?, val name: String)

/** What is known about a database: everything with a name in it. */
class Names(val things: List<Thing>, val schemas: List<String>, val databases: List<String>) {
    private val byName = things.groupBy { it.name.lowercase() }

    /** The table or view that a statement means. Without a schema, dbo goes first. */
    fun find(source: Source): Thing? {
        val same = byName[source.name.lowercase()].orEmpty().filter { it.what.rows || it.what == What.FUNCTION }
        return if (source.schema != null) same.find { it.schema.equals(source.schema, true) } else same.find { it.schema == "dbo" } ?: same.firstOrNull()
    }
}

/** The cursor in a script: what was [typed] of a name, from where, and what comes before it. */
class Place(val from: Int, val typed: String, val path: List<String>, val clause: String, val before: Token?, val sources: List<Source>, val tokens: List<Token>)

private val CLAUSES = setOf(
    "SELECT", "FROM", "JOIN", "APPLY", "WHERE", "ON", "BY", "HAVING", "SET", "INTO", "UPDATE", "DELETE", "INSERT", "VALUES", "EXEC", "EXECUTE", "USE", "TABLE", "VIEW", "USING", "MERGE",
    "PROCEDURE", "PROC", "FUNCTION", "REFERENCES", "DECLARE", "WITH", "TRUNCATE",
)
private val TABLES_AFTER = setOf("FROM", "JOIN", "APPLY", "INTO", "UPDATE", "TABLE", "VIEW", "USING", "MERGE", "REFERENCES", "DELETE", "TRUNCATE")
private val AFTER_TABLE = listOf("WHERE", "JOIN", "LEFT JOIN", "ORDER BY", "GROUP BY", "AS")

/** Where the cursor is; null inside a text, a comment or a number, where nothing can be suggested. */
fun placeAt(sql: String, cursor: Int): Place? {
    val tokens = lex(sql)
    val at = tokens.indexOfFirst { it.start < cursor && cursor <= it.end }
    val here = tokens.getOrNull(at)
    if (here != null && (here.sort == Sort.TEXT || here.sort == Sort.COMMENT || here.sort == Sort.NUMBER)) return null
    val word = here != null && (here.sort == Sort.WORD || here.sort == Sort.NAME || here.sort == Sort.VARIABLE)
    val from = if (word) here.start else cursor
    val real = tokens.take(if (word) at else at + 1).filter { it.sort != Sort.SPACE && it.sort != Sort.COMMENT }
    var i = real.lastIndex
    val path = ArrayList<String>()
    while (i >= 0 && real[i].isSign(sql, '.')) {
        val name = real.getOrNull(i - 1)?.takeIf { it.sort == Sort.WORD || it.sort == Sort.NAME }
        path.add(0, name?.name(sql).orEmpty())
        i -= if (name == null) 1 else 2
    }
    val before = real.getOrNull(i)
    var depth = 0
    var clause = ""
    for (token in real.take(i + 1).asReversed()) {
        if (token.isSign(sql, ')')) depth++ else if (token.isSign(sql, '(')) depth-- else if (token.isSign(sql, ';') && depth == 0) break
        // An open bracket belongs to a function, a list or a query of its own, which has its own words.
        if (depth <= 0 && token.sort == Sort.WORD) clause = token.text(sql).uppercase().takeIf { it in CLAUSES } ?: continue
        if (clause.isNotEmpty()) break
    }
    val range = statementAt(sql, cursor)
    val inside = if (range == null) emptyList() else tokens.filter { it.start in range && it.start != from && it.sort != Sort.SPACE && it.sort != Sort.COMMENT }
    return Place(from, sql.substring(from, cursor), path, clause, before, sources(sql, inside), tokens)
}

private fun sources(sql: String, tokens: List<Token>): List<Source> {
    val found = ArrayList<Source>()
    var i = 0
    var list = false
    var depth = 0
    while (i < tokens.size) {
        val token = tokens[i++]
        val word = if (token.sort == Sort.WORD) token.text(sql).uppercase() else ""
        if (token.isSign(sql, '(')) depth++ else if (token.isSign(sql, ')')) depth--
        if (word == "FROM") { list = true; depth = 0 } else if (word in CLAUSES && word != "ON" && word != "JOIN") list = false
        if (!(word in TABLES_AFTER || list && depth == 0 && token.isSign(sql, ','))) continue
        val names = ArrayList<String>()
        while (i < tokens.size && (tokens[i].sort == Sort.NAME || tokens[i].sort == Sort.WORD && tokens[i].text(sql).uppercase() !in KEYWORDS)) {
            names += tokens[i++].name(sql)
            if (tokens.getOrNull(i)?.isSign(sql, '.') == true) i++ else break
        }
        if (names.isEmpty()) continue
        if (tokens.getOrNull(i)?.isWord(sql, "AS") == true) i++
        val alias = tokens.getOrNull(i)?.takeIf { it.sort == Sort.NAME || it.sort == Sort.WORD && it.text(sql).uppercase().let { w -> w !in KEYWORDS && w !in setOf("GO", "OUTPUT", "APPLY", "OFFSET") } }
        if (alias != null) i++
        found += Source(alias?.name(sql) ?: names.last(), names.getOrNull(names.size - 2)?.ifEmpty { null }, names.last())
    }
    return found
}

/**
 * What could stand at this place, the likeliest first. [columns] gives those of a table when they are known, and
 * null while they are not: then the caller reads them and asks again.
 */
fun offers(sql: String, place: Place, names: Names, most: Int = 40, columns: (Thing) -> List<Thing>?): List<Offer> {
    val found = ArrayList<Offer>()
    val typed = place.typed.trimStart('[', '"')
    fun columnsOf(source: Source) = names.find(source)?.let(columns).orEmpty().map { Offer(quoteIfNeeded(it.name), it.name, it.note.substringBefore(","), Hint.COLUMN) }
    fun things(schema: String?, wanted: (Thing) -> Boolean) = names.things.filter { wanted(it) && (schema == null || it.schema.equals(schema, true)) }.map {
        val name = quoteIfNeeded(it.name) + if (it.what == What.FUNCTION) "(" else ""
        Offer(if (schema == null) quoteIfNeeded(it.schema) + "." + name else name, it.name, it.schema, Hint.OBJECT)
    }
    val tables = place.clause in TABLES_AFTER
    val runs = place.clause == "EXEC" || place.clause == "EXECUTE"
    fun wanted(thing: Thing) = when {
        runs -> thing.what == What.PROCEDURE
        tables -> thing.what.rows || thing.what == What.FUNCTION && thing.note.startsWith("table") || thing.what == What.SYNONYM
        place.clause in setOf("PROCEDURE", "PROC") -> thing.what == What.PROCEDURE
        else -> thing.what == What.FUNCTION && !thing.note.startsWith("table")
    }
    val before = place.before
    val startsName = before == null || before.sort == Sort.SIGN || before.sort == Sort.WORD && before.text(sql).uppercase().let { it in KEYWORDS || it == "APPLY" }
    if (place.path.isNotEmpty()) {
        val owner = place.path.last()
        place.sources.find { it.alias.equals(owner, true) }?.let { found += columnsOf(it) }
        if (names.schemas.any { it.equals(owner, true) }) found += things(owner) { wanted(it) || !tables && !runs && it.what.rows }
    } else if (typed.startsWith("@")) {
        val variables = place.tokens.filter { it.sort == Sort.VARIABLE && it.start != place.from }.map { it.text(sql) }.distinctBy { it.lowercase() }.filter { !it.startsWith("@@") }
        found += (variables + GLOBALS).map { Offer(it, it, "", Hint.VARIABLE) }
    } else if (place.clause == "USE") {
        found += names.databases.map { Offer(quoteIfNeeded(it), it, "", Hint.SCHEMA) }
    } else if (!startsName) {
        // After a name comes a word: FROM shop.Bikes |
        if (tables) found += AFTER_TABLE.map { Offer(it, it, "", Hint.KEYWORD) }
    } else if (tables || runs) {
        val made = place.tokens.filter { it.sort == Sort.WORD && it.start != place.from && sql[it.start] == '#' }.map { it.text(sql) }.distinct() + if (runs) emptyList() else common(sql, place.tokens)
        found += made.map { Offer(it, it, "", Hint.SOURCE) }
        found += things(null, ::wanted)
        found += names.schemas.map { Offer(quoteIfNeeded(it) + ".", it, "", Hint.SCHEMA) }
    } else if (place.clause.isNotEmpty()) {
        found += place.sources.flatMap(::columnsOf).distinctBy { it.text }
        if (place.sources.size > 1) found += place.sources.map { Offer(quoteIfNeeded(it.alias) + ".", it.alias, it.name, Hint.SOURCE) }
        if (typed.isNotEmpty()) found += things(null, ::wanted) + FUNCTIONS.map { Offer("$it(", it, "", Hint.FUNCTION) }
    }
    if (place.path.isEmpty() && typed.isNotEmpty() && !typed.startsWith("@")) found += (KEYWORDS + SOFT_WORDS + TYPES).map { Offer(it, it, "", Hint.KEYWORD) }
    return found.mapNotNull { offer -> fit(offer.label, typed)?.let { offer to it } }
        .filter { (offer, _) -> !offer.label.equals(typed, true) || offer.text != place.typed && offer.hint < Hint.VARIABLE }
        .sortedWith(compareBy({ it.second }, { it.first.hint })).map { it.first }.distinctBy { it.text }.take(most)
}

/** The names that WITH gives to queries. */
private fun common(sql: String, tokens: List<Token>): List<String> {
    val real = tokens.filter { it.sort != Sort.SPACE && it.sort != Sort.COMMENT }
    return real.indices.filter { i ->
        if (!real[i].isWord(sql, "WITH") && !real[i].isSign(sql, ',')) return@filter false
        var at = i + 2
        // The names of its columns can stand in between.
        if (real.getOrNull(at)?.isSign(sql, '(') == true) {
            while (at < real.size && !real[at].isSign(sql, ')')) at++
            at++
        }
        real.getOrNull(at)?.isWord(sql, "AS") == true && real.getOrNull(at + 1)?.isSign(sql, '(') == true
    }
        .map { real[it + 1] }.filter { it.sort == Sort.WORD || it.sort == Sort.NAME }.map { it.text(sql) }
}

/** How well a name fits what was typed: 0 at its beginning, 1 at the beginning of a word in it, 2 anywhere; null not at all. */
private fun fit(name: String, typed: String): Int? {
    var at = name.indexOf(typed, ignoreCase = true)
    if (at <= 0) return if (at == 0) 0 else null
    while (at > 0) {
        if (name[at - 1] == '_' || name[at].isUpperCase() && name[at - 1].isLowerCase()) return 1
        at = name.indexOf(typed, at + 1, ignoreCase = true)
    }
    return if (typed.length > 1) 2 else null
}
