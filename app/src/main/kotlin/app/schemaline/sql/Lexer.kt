package app.schemaline.sql

enum class Sort { SPACE, COMMENT, TEXT, NAME, VARIABLE, NUMBER, WORD, SIGN }

/** A piece of T-SQL. NAME is one in brackets or quotes; a WORD can be a keyword or a plain name. */
class Token(val sort: Sort, val start: Int, val end: Int) {
    fun text(sql: CharSequence) = sql.substring(start, end)
    fun isWord(sql: CharSequence, word: String) = sort == Sort.WORD && end - start == word.length && sql.startsWith(word, start, ignoreCase = true)
    fun isSign(sql: CharSequence, sign: Char) = sort == Sort.SIGN && end - start == 1 && sql[start] == sign
}

private val PAIRS = setOf("<=", ">=", "<>", "!=", "!<", "!>", "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "::", "||")

/** A variable of sqlcmd, which puts its value there before the server gets the script. It can be a part of a name. */
private val SQLCMD = Regex("""\$\([\w.-]+\)""")

private fun Char.starts() = isLetter() || this == '_' || this == '#'
private fun Char.goesOn() = isLetterOrDigit() || this == '_' || this == '#' || this == '@' || this == '$'

/** Cuts T-SQL into pieces without gaps. A comment or text that nobody closed goes on until the end. */
fun lex(sql: CharSequence): List<Token> {
    val tokens = ArrayList<Token>()
    val size = sql.length
    var at = 0
    fun quoted(from: Int, close: Char): Int {
        var i = from
        while (i < size) {
            if (sql[i] == close) {
                if (i + 1 < size && sql[i + 1] == close) i++ else return i + 1
            }
            i++
        }
        return size
    }
    fun variable(from: Int) = if (sql[from] == '$') SQLCMD.matchAt(sql, from)?.run { range.last + 1 } else null
    fun name(from: Int): Int {
        var i = from
        while (i < size && sql[i].goesOn()) i = variable(i) ?: (i + 1)
        return i
    }
    while (at < size) {
        val c = sql[at]
        val next = if (at + 1 < size) sql[at + 1] else ' '
        var end = at + 1
        val sort = when {
            c.isWhitespace() -> {
                while (end < size && sql[end].isWhitespace()) end++
                Sort.SPACE
            }
            c == '-' && next == '-' -> {
                while (end < size && sql[end] != '\n') end++
                Sort.COMMENT
            }
            c == '/' && next == '*' -> { // comments can hold other comments
                var depth = 1
                end = at + 2
                while (end < size && depth > 0) {
                    if (sql.startsWith("*/", end)) { depth--; end++ } else if (sql.startsWith("/*", end)) { depth++; end++ }
                    end++
                }
                end = minOf(end, size)
                Sort.COMMENT
            }
            c == '\'' -> { end = quoted(at + 1, '\''); Sort.TEXT }
            (c == 'N' || c == 'n') && next == '\'' -> { end = quoted(at + 2, '\''); Sort.TEXT }
            c == '[' -> { end = quoted(at + 1, ']'); Sort.NAME }
            c == '"' -> { end = quoted(at + 1, '"'); Sort.NAME }
            c == '@' || variable(at) != null -> { end = name(at); Sort.VARIABLE }
            c.isDigit() || c == '.' && next.isDigit() -> {
                val hex = c == '0' && (next == 'x' || next == 'X')
                while (end < size) {
                    val d = sql[end]
                    val sign = !hex && (d == '+' || d == '-') && (sql[end - 1] == 'e' || sql[end - 1] == 'E')
                    if (!(d.isLetterOrDigit() || d == '.' && !hex || sign)) break
                    end++
                }
                Sort.NUMBER
            }
            c.starts() -> { end = name(at); Sort.WORD }
            else -> {
                if (at + 1 < size && sql.substring(at, at + 2) in PAIRS) end++
                Sort.SIGN
            }
        }
        tokens += Token(sort, at, end)
        at = end
    }
    return tokens
}

/** The name that a token stands for, without its brackets or quotes. */
fun Token.name(sql: CharSequence): String {
    val text = text(sql)
    return when {
        sort != Sort.NAME -> text
        text[0] == '[' -> text.drop(1).removeSuffix("]").replace("]]", "]")
        else -> text.drop(1).removeSuffix("\"").replace("\"\"", "\"")
    }
}

/** A name in brackets, as SQL Server always understands it. */
fun quote(name: String) = "[" + name.replace("]", "]]") + "]"

private val PLAIN = Regex("[A-Za-z_][A-Za-z0-9_@$#]*")

/** A name as people write it: in brackets only when it needs them. */
fun quoteIfNeeded(name: String) = if (PLAIN.matches(name) && name.uppercase() !in KEYWORDS) name else quote(name)

/** What the server gets at once: a script is sent in parts, with a line that says GO between them. */
class Batch(val text: String, val start: Int, val line: Int, val times: Int = 1)

fun batches(sql: String, tokens: List<Token> = lex(sql)): List<Batch> {
    val found = ArrayList<Batch>()
    var from = 0
    var line = 0
    var empty = true // only spaces and comments so far
    fun add(to: Int, times: Int) {
        val text = sql.substring(from, to)
        if (!empty) found += Batch(text, from, line, times)
        line += text.count { it == '\n' }
        empty = true
    }
    for ((i, token) in tokens.withIndex()) {
        if (token.start < from || token.sort == Sort.SPACE || token.sort == Sort.COMMENT) continue
        val times = goAt(sql, tokens, i)
        if (times == null) {
            empty = false
            continue
        }
        add(token.start, times)
        val end = sql.indexOf('\n', token.start).let { if (it < 0) sql.length else it + 1 }
        if (end > 0 && sql[end - 1] == '\n') line++
        from = end
    }
    add(sql.length, 1)
    return found
}

/** How often the batch before this token is to run, when the token is a GO that stands alone on its line. */
private fun goAt(sql: String, tokens: List<Token>, i: Int): Int? {
    if (!tokens[i].isWord(sql, "GO")) return null
    val before = tokens.getOrNull(i - 1)
    if (before != null && !(before.sort == Sort.SPACE && '\n' in before.text(sql) || before.start == 0 && before.sort == Sort.SPACE)) return null
    var times = 1
    for (at in i + 1 until tokens.size) {
        val token = tokens[at]
        when {
            token.sort == Sort.SPACE -> if ('\n' in token.text(sql)) return times
            token.sort == Sort.NUMBER && times == 1 -> times = token.text(sql).toIntOrNull()?.takeIf { it > 0 } ?: return null
            token.sort == Sort.COMMENT && token.text(sql).startsWith("--") || token.isSign(sql, ';') -> Unit
            else -> return null
        }
    }
    return times
}

private val STARTERS = setOf(
    "SELECT", "INSERT", "UPDATE", "DELETE", "MERGE", "EXEC", "EXECUTE", "CREATE", "ALTER", "DROP", "TRUNCATE", "DECLARE", "SET", "IF", "WHILE", "BEGIN",
    "PRINT", "USE", "GRANT", "REVOKE", "DENY", "BACKUP", "RESTORE", "RAISERROR", "THROW", "WAITFOR", "COMMIT", "ROLLBACK", "OPEN", "FETCH", "CLOSE",
    "DEALLOCATE", "DBCC", "KILL", "CHECKPOINT", "RECONFIGURE", "ENABLE", "DISABLE", "BULK", "RETURN", "GOTO", "BREAK", "CONTINUE", "SAVE", "REVERT", "SHUTDOWN",
)
internal val MODULES = setOf("PROC", "PROCEDURE", "FUNCTION", "TRIGGER", "VIEW")

/** Words that are never the last of a statement. */
private val NOT_AFTER = setOf("UNION", "EXCEPT", "INTERSECT", "AS", "FOR", "THEN", "AFTER", "OF", "NOT", "TO", "WITH", "BULK")

/**
 * Where each statement of the script begins and ends. T-SQL needs no sign between statements, so this goes by the
 * words that begin one. A block of BEGIN and END is one statement, and so is the script of a procedure.
 */
fun statements(sql: String, tokens: List<Token> = lex(sql)): List<IntRange> {
    val found = ArrayList<IntRange>()
    val real = tokens.withIndex().filter { it.value.sort != Sort.SPACE && it.value.sort != Sort.COMMENT }
    var start = -1
    var last = 0
    var first = ""
    var depth = 0
    var blocks = 0
    var skipTo = 0
    fun end() {
        if (start >= 0) found += start until last
        start = -1
        first = ""
        blocks = 0
    }
    for ((n, entry) in real.withIndex()) {
        val (i, token) = entry
        if (token.start < skipTo) continue
        if (goAt(sql, tokens, i) != null) {
            end()
            depth = 0
            skipTo = sql.indexOf('\n', token.start).let { if (it < 0) sql.length else it }
            continue
        }
        fun word(at: Int) = real.getOrNull(at)?.value?.takeIf { it.sort == Sort.WORD }?.text(sql)?.uppercase()
        if (token.isSign(sql, '(')) depth++
        if (token.isSign(sql, ')')) depth = maxOf(0, depth - 1)
        if (depth == 0) {
            val word = word(n)
            if (start >= 0 && word in STARTERS && blocks == 0) {
                val next = word(n + 1)
                val previous = word(n - 1)
                val part = when {
                    first == "MODULE" || first == "MERGE" -> true
                    first == "IF" || first == "WHILE" || first == "WITH" || previous == "ELSE" -> true.also { first = word!! }
                    // These two are no keywords, so they can be names of columns.
                    word == "ENABLE" || word == "DISABLE" -> first == "ALTER" || next != "TRIGGER"
                    word == "MERGE" && (next == "JOIN" || next == "RANGE") -> true
                    word == "IF" && next == "EXISTS" && (first == "DROP" || first == "ALTER") && real.getOrNull(n + 2)?.value?.isSign(sql, '(') != true -> true
                    // A statement can end with these, like SET NOCOUNT ON. What runs on after them is little.
                    previous == "ON" -> (word == "DELETE" || word == "UPDATE") && (next == "NO" || next == "CASCADE" || next == "SET")
                    previous == "ROWS" || previous == "ROW" -> word == "FETCH"
                    previous == "ALL" -> word(n - 2) == "UNION"
                    previous in NOT_AFTER || real[n - 1].value.isSign(sql, ',') || real[n - 1].value.isSign(sql, '.') -> true
                    first == "INSERT" && (word == "SELECT" || word!!.startsWith("EXEC")) -> true.also { first = word }
                    first == "UPDATE" && word == "SET" -> true.also { first = "SET" }
                    first == "ALTER" && (word == "SET" || next == "COLUMN" || next == "CONSTRAINT" || next == "MEMBER") -> true
                    (first == "GRANT" || first == "REVOKE" || first == "DENY") && n > 0 && previous == first -> true
                    word == "BEGIN" && next == "CATCH" -> true
                    else -> false
                }
                if (!part) end()
            }
            if (start < 0 && !token.isSign(sql, ';')) {
                start = token.start
                first = word.orEmpty()
                if ((first == "CREATE" || first == "ALTER") && (word(n + 1) in MODULES || word(n + 1) == "OR")) first = "MODULE"
            }
            if (word == "CASE" || word == "BEGIN" && word(n + 1) !in setOf("TRAN", "TRANSACTION", "DISTRIBUTED")) blocks++
            if (word == "END" && blocks > 0) blocks--
            // No query can follow in this INSERT any more.
            if (word == "VALUES" && first == "INSERT") first = "VALUES"
            if (token.isSign(sql, ';') && blocks == 0 && first != "MODULE" && word(n + 1) != "ELSE") {
                if (start >= 0) last = token.end
                end()
                continue
            }
        }
        last = token.end
    }
    end()
    return found
}

/** The statement at the cursor: the one around it, or else the one that ended last before it. */
fun statementAt(sql: String, at: Int): IntRange? = statements(sql).let { all -> all.lastOrNull { it.first <= at } ?: all.firstOrNull() }
