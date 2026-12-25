package app.schemaline.data

import app.schemaline.tds.Column
import app.schemaline.tds.Kind
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.math.BigDecimal
import java.util.UUID

/** How many rows find their place in the file with one array. A single one for all would have to be copied whenever it is full. */
private const val BLOCK = 4096

/** The longest text of a cell that a table shows. */
const val SHORT = 300

/** A result: columns, and rows that are read one by one. */
interface Table {
    val columns: List<Column>
    val size: Int

    /** Whether the values are gone, because something new took their place. All of them read as NULL then. */
    val closed: Boolean get() = false

    /** The values of a row; longer ones end after [most] bytes with a sign that there is more. */
    fun get(row: Int, most: Int = Int.MAX_VALUE): Array<String?>
}

/** A small result that is in the memory, such as one that a notebook keeps. */
class Lines(override val columns: List<Column>, val rows: List<Array<String?>>) : Table {
    override val size get() = rows.size
    override fun get(row: Int, most: Int) = rows[row]
}

/**
 * The rows of one result. They are kept in a file, because there can be more than the memory holds. One thread adds
 * rows while others read them.
 */
class Rows(file: File, override val columns: List<Column>) : Table, Closeable {
    // Without a name the file is gone as soon as nobody reads it any more, even when the app ends before that.
    private val storage = RandomAccessFile(file.apply { parentFile?.mkdirs() }, "rw").also { file.delete() }
    private val starts = ArrayList<LongArray>()
    private var waiting = ByteArray(1 shl 16)
    private var used = 0
    private var written = 0L

    @Volatile override var size = 0
        private set

    @Volatile override var closed = false
        private set

    /** Whether a value was longer than the app keeps. */
    @Volatile var cut = false

    @Synchronized
    fun add(values: Array<String?>) {
        if (size == starts.size * BLOCK) starts += LongArray(BLOCK)
        starts[size / BLOCK][size % BLOCK] = written + used
        for (value in values) {
            val bytes = value?.toByteArray()
            var length = if (bytes == null) 0 else bytes.size + 1
            room(5)
            while (length > 127) {
                waiting[used++] = (length or 128).toByte()
                length = length ushr 7
            }
            waiting[used++] = length.toByte()
            if (bytes == null) continue
            room(bytes.size)
            if (bytes.size > waiting.size) {
                storage.seek(written)
                storage.write(bytes)
                written += bytes.size
            } else {
                bytes.copyInto(waiting, used)
                used += bytes.size
            }
        }
        size++
    }

    /** Makes room for that many bytes, by writing what waits; a longer value goes straight to the file. */
    private fun room(count: Int) {
        if (used + count > waiting.size) flush()
    }

    private fun flush() {
        storage.seek(written)
        storage.write(waiting, 0, used)
        written += used
        used = 0
    }

    private fun start(row: Int) = starts[row / BLOCK][row % BLOCK]

    /** Reads from the file, and what is not in it yet from the memory. */
    private fun read(at: Long, into: ByteArray) {
        val filed = (written - at).coerceIn(0, into.size.toLong()).toInt()
        if (filed > 0) {
            storage.seek(at)
            storage.readFully(into, 0, filed)
        }
        if (filed < into.size) (at + filed - written).toInt().let { waiting.copyInto(into, filed, it, it + into.size - filed) }
    }

    @Synchronized
    override fun get(row: Int, most: Int): Array<String?> {
        // A page may look once more after the next run has begun.
        if (closed) return arrayOfNulls(columns.size)
        var at = start(row)
        val end = if (row + 1 < size) start(row + 1) else written + used
        var window = ByteArray(0)
        var base = at
        fun load(count: Int): Int {
            if (at + count > base + window.size) {
                window = ByteArray(minOf(end - at, maxOf(count.toLong(), 8192L)).toInt()).also { read(at, it) }
                base = at
            }
            return (at - base).toInt()
        }
        return Array(columns.size) {
            var length = 0
            var shift = 0
            do {
                val place = load(1)
                val byte = window[place]
                at++
                length = length or (byte.toInt() and 127 shl shift)
                shift += 7
            } while (byte < 0)
            if (length == 0) return@Array null
            val whole = length - 1
            val kept = minOf(whole, most)
            val from = if (kept == 0) 0 else load(kept)
            at += whole
            val text = String(window, from, kept)
            if (kept < whole) text.trimEnd('\uFFFD') + "…" else text
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        storage.close()
    }
}

/** Compares two values of a column the way people expect it: numbers by their size, and NULL first. */
fun Kind.order(): Comparator<String?> = nullsFirst(if (this == Kind.NUMBER) compareBy(::number) else String.CASE_INSENSITIVE_ORDER)

private fun number(text: String): BigDecimal = text.toBigDecimalOrNull() ?: BigDecimal.ZERO

/** What the numbers under a selection add up to. */
class Summary(val count: Int, val nulls: Int, val distinct: Int, val sum: BigDecimal?, val average: BigDecimal?, val least: String?, val most: String?)

/** Takes the values one by one, because together they may be more than the memory holds. */
fun summary(values: Iterable<String?>, kind: Kind): Summary {
    val order = kind.order()
    val different = HashSet<Any>()
    var count = 0
    var nulls = 0
    var numbers = 0
    var sum = BigDecimal.ZERO
    var least: String? = null
    var most: String? = null
    for (value in values) {
        count++
        if (value == null) {
            nulls++
            continue
        }
        // The print of a long text is enough to tell it from the others.
        different += if (value.length <= 40) value else UUID.nameUUIDFromBytes(value.toByteArray())
        if (least == null || order.compare(value, least) < 0) least = value
        if (most == null || order.compare(value, most) >= 0) most = value
        if (kind == Kind.NUMBER) value.toBigDecimalOrNull()?.let {
            numbers++
            sum += it
        }
    }
    val average = if (numbers == 0) null else sum.divide(numbers.toBigDecimal(), maxOf(sum.scale(), 4), java.math.RoundingMode.HALF_UP).stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
    return Summary(count, nulls, different.size, sum.takeIf { numbers > 0 }, average, least, most)
}

/** Which rows of a result are shown, and in what order. */
class Sorting(val column: Int, val down: Boolean)
class Condition(val column: Int, val how: How, val text: String = "") {
    /** The first letter in every form that counts as the same. */
    private val firsts by lazy { text.take(1).flatMap { first -> (Char.MIN_VALUE..Char.MAX_VALUE).filter { it.equals(first, true) } } }

    /** Whether the [text] is in a value, whatever the case of the letters. Long values take far less time when only the places with the first letter are compared. */
    fun isIn(value: String): Boolean {
        for (first in firsts) {
            var at = value.indexOf(first)
            while (at >= 0) {
                if (value.regionMatches(at, text, 0, text.length, true)) return true
                at = value.indexOf(first, at + 1)
            }
        }
        return text.isEmpty()
    }
}
enum class How { CONTAINS, IS, IS_NOT, MORE, LESS, EMPTY, FILLED }

/** Whether [text] can be compared with the values of such a column. Among numbers, anything else would count as 0. */
fun Kind.takes(how: How, text: String) = this != Kind.NUMBER || how == How.CONTAINS || text.trim().toBigDecimalOrNull() != null

// shortcut: sorting reads the column into memory, so longer results ask for ORDER BY instead; raise it when phones have more.
const val SORT_LIMIT = 50_000

// shortcut: long texts that begin with the same letters, 400 of them in the longest result, keep the order in which they came; compare them in the file when that matters.
/** The most letters of a column that are in the memory at once for sorting it. */
private const val SORTED = 20_000_000

/** The numbers of the rows that fit the [conditions], in the order of [sorting]. */
fun Table.arrange(sorting: Sorting?, conditions: List<Condition>): IntArray {
    fun Condition.fits(value: String?): Boolean {
        val order = columns[column].kind.order()
        return when (how) {
            How.CONTAINS -> value != null && isIn(value)
            How.IS -> value != null && order.compare(value, text) == 0
            How.IS_NOT -> value == null || order.compare(value, text) != 0
            How.MORE -> value != null && order.compare(value, text) > 0
            How.LESS -> value != null && order.compare(value, text) < 0
            How.EMPTY -> value == null
            How.FILLED -> value != null
        }
    }
    val most = minOf(4096, SORTED / maxOf(1, size))
    val keys = arrayOfNulls<String>(size)
    val rows = ArrayList<Int>()
    for (row in keys.indices) {
        val values = get(row, if (conditions.isEmpty()) most else Int.MAX_VALUE)
        if (!conditions.all { it.fits(values[it.column]) }) continue
        rows += row
        if (sorting != null) keys[row] = values[sorting.column]?.take(most)
    }
    if (sorting != null) {
        val order = columns[sorting.column].kind.order().let { if (sorting.down) it.reversed() else it }
        rows.sortWith { a, b -> order.compare(keys[a], keys[b]) }
    }
    return rows.toIntArray()
}
