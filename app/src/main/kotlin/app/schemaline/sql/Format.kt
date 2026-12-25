package app.schemaline.sql

private val NEW_LINE = setOf(
    "FROM", "WHERE", "GROUP", "ORDER", "HAVING", "UNION", "EXCEPT", "INTERSECT", "VALUES", "SET", "OUTPUT", "OPTION", "OFFSET", "WHEN",
) + setOf("JOIN", "INNER", "LEFT", "RIGHT", "FULL", "CROSS", "OUTER")
private val JOINS = setOf("INNER", "LEFT", "RIGHT", "FULL", "CROSS", "OUTER")
private const val INDENT = "    "

/**
 * Lays a script out again: a line for each part of a query and each column, and keywords in capitals. Only spaces and
 * the case of keywords change, so the script does the same as before. Procedures and other blocks keep their lines.
 */
fun format(sql: String): String {
    val tokens = lex(sql)
    val out = StringBuilder()
    var from = 0
    var at = 0
    for (range in statements(sql, tokens)) {
        out.append(sql, from, range.first)
        while (tokens[at].start < range.first) at++
        val begin = at
        while (at < tokens.size && tokens[at].end <= range.last + 1) at++
        val inside = tokens.subList(begin, at)
        val first = inside.first().text(sql).uppercase()
        out.append(if (first in setOf("SELECT", "INSERT", "UPDATE", "DELETE", "WITH", "MERGE")) lay(sql, inside) else inside.joinToString("") { caps(sql, it) })
        from = range.last + 1
    }
    return out.append(sql, from, sql.length).toString()
}

/** Where the place [at] of the [old] script is in the [new] one, which [format] made of it. */
fun follow(old: String, at: Int, new: String): Int {
    var signs = (0..<at).count { !old[it].isWhitespace() }
    var place = 0
    while (signs > 0) if (!new[place++].isWhitespace()) signs--
    return place
}

private fun caps(sql: String, token: Token): String {
    val text = token.text(sql)
    val upper = text.uppercase()
    return if (token.sort == Sort.WORD && upper in KEYWORDS) upper else text
}

private fun lay(sql: String, tokens: List<Token>): String {
    val out = StringBuilder()
    val real = tokens.filter { it.sort != Sort.SPACE }

    /** For every bracket that is open: how deep its lines are, whether a query is in it, and the part of that query. */
    class Level(val indent: Int, val query: Boolean, var clause: String = "", var cases: Int = 0)
    val levels = arrayListOf(Level(0, true))
    var deep = 0 // the line at hand
    fun line(extra: Int = 0) {
        out.append('\n')
        deep = levels.last().indent + extra
        repeat(deep) { out.append(INDENT) }
    }
    for ((i, token) in real.withIndex()) {
        val text = caps(sql, token)
        val word = if (token.sort == Sort.WORD) text.uppercase() else ""
        val previous = real.getOrNull(i - 1)
        val before = previous?.takeIf { it.sort == Sort.WORD }?.text(sql)?.uppercase().orEmpty()
        val next = real.getOrNull(i + 1)?.takeIf { it.sort == Sort.WORD }?.text(sql)?.uppercase().orEmpty()
        val level = levels.last()
        val quiet = !level.query || level.cases > 0
        var broke = previous == null
        fun fresh(extra: Int = 0) {
            line(extra)
            broke = true
        }
        // Nothing can follow a comment on its line, and a comment that had a line of its own keeps it.
        if (previous?.sort == Sort.COMMENT && previous.text(sql).startsWith("--") || token.sort == Sort.COMMENT && previous != null && '\n' in sql.substring(previous.end, token.start)) fresh(if (level.query) 1 else 0)
        else if (!quiet && previous != null) {
            val clause = when {
                word == "SELECT" -> true
                word in JOINS -> before !in JOINS && next !in setOf("", "(") || word == "CROSS" || word == "OUTER" && next == "APPLY"
                word == "JOIN" -> before !in JOINS
                word == "WHEN" -> level.clause == "MERGE"
                word == "SET" -> level.clause == "UPDATE"
                word == "FROM" -> before != "DELETE" && before != "DISTINCT"
                word == "ORDER" || word == "GROUP" -> next == "BY" && before != "WITHIN"
                word in setOf("INSERT", "UPDATE", "DELETE", "MERGE") -> level.clause == "WITH"
                word == "OFFSET" || word == "OPTION" || word == "OUTPUT" || word == "VALUES" -> level.clause != "SELECT" || word == "OFFSET"
                else -> word in NEW_LINE
            }
            if (clause) fresh()
            else if ((word == "AND" || word == "OR") && level.clause in setOf("WHERE", "HAVING", "ON", "JOIN")) fresh(1)
            else if (previous.isSign(sql, ',') && level.clause in setOf("SELECT", "SET", "GROUP", "ORDER", "WITH")) fresh(if (level.clause == "WITH") 0 else 1)
        }
        if (previous != null && !broke && spaced(sql, previous, token)) out.append(' ')
        out.append(text)
        if (level.query) when (word) {
            "CASE" -> level.cases++
            "END" -> level.cases = maxOf(0, level.cases - 1)
            "BETWEEN" -> if (level.cases == 0) level.clause = "BETWEEN"
            "AND" -> if (level.clause == "BETWEEN") level.clause = "WHERE"
            "SELECT", "FROM", "WHERE", "GROUP", "ORDER", "HAVING", "SET", "WITH", "UPDATE", "DELETE", "INSERT", "MERGE", "VALUES", "ON", "JOIN" -> if (level.cases == 0 && !(word == "WITH" && level.clause.isNotEmpty())) level.clause = word
        }
        if (token.isSign(sql, '(')) {
            val query = next == "SELECT"
            levels += Level(if (query) deep + 1 else deep, query)
        } else if (token.isSign(sql, ')') && levels.size > 1) {
            val closed = levels.removeAt(levels.lastIndex)
            if (closed.query) {
                out.setLength(out.length - 1)
                line(closed.indent - 1 - levels.last().indent)
                out.append(')')
            }
        }
    }
    return out.toString()
}

/** Whether a space belongs between two pieces that share a line. */
private fun spaced(sql: String, a: Token, b: Token): Boolean {
    val (x, y) = a.text(sql) to b.text(sql)
    val apart = a.end < b.start
    return when {
        y == "," || y == ";" || y == ")" || x == "(" -> false
        x == "." || y == "." || x == "::" || y == "::" -> false
        // count(*) stays together and IN (1) stays apart, as they were written.
        y == "(" -> apart || a.sort == Sort.SIGN && x != "("
        x == "," -> true
        // $action is one word, and with a space it is another.
        a.sort == Sort.SIGN && x in setOf("+", "-", "~", "$") || b.sort == Sort.SIGN && y in setOf("+", "-", "*", "%") -> apart
        else -> apart || a.sort == Sort.SIGN || b.sort == Sort.SIGN
    }
}
