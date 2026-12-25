package app.schemaline.tds

import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.nio.charset.Charset
import java.time.LocalDate
import java.time.LocalDateTime

/** What a column holds, as far as showing, sorting and drawing it needs to know. */
enum class Kind { NUMBER, TEXT, DATE, BINARY, XML, OTHER }

class Column(val name: String, val type: String, val kind: Kind = Kind.TEXT, val nullable: Boolean = true)

/** The most bytes of one value that are kept; the rest is thrown away while it arrives. */
const val VALUE_LIMIT = 4 * 1024 * 1024

private const val FIRST_DAY = -719162L // 0001-01-01
private const val DAY_1900 = -25567L // 1900-01-01
private const val HEX = "0123456789ABCDEF"

/** The type of a column as the server describes it, and how to read its values. */
internal class Type private constructor(
    private val id: Int, private val length: Int = 0, private val precision: Int = 0, private val scale: Int = 0,
    private val charset: Charset = Charsets.UTF_16LE, private val udt: String = "",
) {
    private val fixed = id in FIXED
    private val big = id in BIG

    /** Whether a value comes in chunks, because it can be of any length. */
    private val chunked = id == XML || id == UDT || (length == 0xFFFF && big)

    val kind get() = when (id) {
        0x30, 0x32, 0x34, 0x38, 0x3B, 0x3C, 0x3E, 0x7A, 0x7F, 0x26, 0x68, 0x6D, 0x6E, 0x37, 0x3F, 0x6A, 0x6C -> Kind.NUMBER
        0x28, 0x29, 0x2A, 0x2B, 0x3A, 0x3D, 0x6F -> Kind.DATE
        0xA5, 0xAD, 0x22, UDT -> Kind.BINARY
        XML -> Kind.XML
        VARIANT -> Kind.OTHER
        else -> Kind.TEXT
    }

    /** Whether it is text, ntext or image, which SQL Server treats differently. */
    val old get() = id == 0x22 || id == 0x23 || id == 0x63

    /** The name that people know the type by. */
    val name: String get() {
        val size = if (length == 0xFFFF) "max" else (if (id == 0xE7 || id == 0xEF) length / 2 else length).toString()
        return when (id) {
            0x30 -> "tinyint"
            0x32, 0x68 -> "bit"
            0x34 -> "smallint"
            0x38 -> "int"
            0x7F -> "bigint"
            0x26 -> when (length) { 1 -> "tinyint"; 2 -> "smallint"; 4 -> "int"; else -> "bigint" }
            0x3B -> "real"
            0x3E -> "float"
            0x6D -> if (length == 4) "real" else "float"
            0x3C -> "money"
            0x7A -> "smallmoney"
            0x6E -> if (length == 4) "smallmoney" else "money"
            0x3D -> "datetime"
            0x3A -> "smalldatetime"
            0x6F -> if (length == 4) "smalldatetime" else "datetime"
            0x37, 0x6A -> "decimal($precision,$scale)"
            0x3F, 0x6C -> "numeric($precision,$scale)"
            0x28 -> "date"
            0x29 -> "time($scale)"
            0x2A -> "datetime2($scale)"
            0x2B -> "datetimeoffset($scale)"
            0x24 -> "uniqueidentifier"
            0xA5 -> "varbinary($size)"
            0xAD -> "binary($size)"
            0xA7 -> "varchar($size)"
            0xAF -> "char($size)"
            0xE7 -> "nvarchar($size)"
            0xEF -> "nchar($size)"
            0x23 -> "text"
            0x63 -> "ntext"
            0x22 -> "image"
            XML -> "xml"
            UDT -> udt
            VARIANT -> "sql_variant"
            else -> "?"
        }
    }

    /** Reads the bytes of one value, or null for NULL. Calls [cut] when the value was longer than [VALUE_LIMIT]. */
    fun read(wire: Wire, cut: () -> Unit): ByteArray? {
        if (chunked) return chunks(wire, cut)
        val size = when {
            id == 0x1F -> return null
            fixed -> length
            old -> { // these come with a pointer and a time in front
                val pointer = wire.byte()
                if (pointer == 0) return null
                wire.skip(pointer + 8L)
                wire.int()
            }
            id == VARIANT -> wire.int().also { if (it == 0) return null }
            big -> wire.short().also { if (it == 0xFFFF) return null }
            else -> wire.byte().also { if (it == 0) return null }
        }
        if (size < 0) throw IOException("The server sent a value of a wrong length")
        val kept = minOf(size, VALUE_LIMIT)
        if (kept < size) cut()
        return wire.bytes(kept).also { wire.skip((size - kept).toLong()) }
    }

    private fun chunks(wire: Wire, cut: () -> Unit): ByteArray? {
        val total = wire.long()
        if (total == -1L) return null
        var data = ByteArray(if (total in 0..VALUE_LIMIT) total.toInt() else 8192)
        var size = 0
        var whole = true
        while (true) {
            val chunk = wire.int()
            if (chunk == 0) break
            if (chunk < 0) throw IOException("The server sent a value of a wrong length")
            val kept = minOf(chunk, VALUE_LIMIT - size)
            if (size + kept > data.size) data = data.copyOf(minOf(VALUE_LIMIT, maxOf(data.size * 2, size + kept)))
            wire.into(data, size, kept)
            size += kept
            wire.skip((chunk - kept).toLong())
            whole = whole && kept == chunk
        }
        if (!whole) cut()
        return if (size == data.size) data else data.copyOf(size)
    }

    /** The value as text, the same in every language, so that SQL Server can read it again. */
    fun text(data: ByteArray): String = when (id) {
        0x30 -> whole(data, 0, 1).toString()
        0x34, 0x38, 0x7F, 0x26 -> when (data.size) {
            1 -> whole(data, 0, 1)
            2 -> whole(data, 0, 2).toShort().toLong()
            4 -> whole(data, 0, 4).toInt().toLong()
            else -> whole(data, 0, 8)
        }.toString()
        0x32, 0x68 -> if (data[0].toInt() == 0) "0" else "1"
        0x3B, 0x3E, 0x6D -> real(if (data.size == 4) Float.fromBits(whole(data, 0, 4).toInt()).toString() else Double.fromBits(whole(data, 0, 8)).toString())
        0x3C, 0x7A, 0x6E -> BigDecimal.valueOf(if (data.size == 4) whole(data, 0, 4).toInt().toLong() else (whole(data, 0, 4) shl 32) or whole(data, 4, 4), 4).toPlainString()
        0x37, 0x3F, 0x6A, 0x6C -> {
            val digits = BigInteger(1, data.copyOfRange(1, data.size).apply { reverse() })
            BigDecimal(if (data[0].toInt() == 0) digits.negate() else digits, scale).toPlainString()
        }
        0x3A, 0x3D, 0x6F -> if (data.size == 4) "${LocalDate.ofEpochDay(DAY_1900 + whole(data, 0, 2))} ${clock(whole(data, 2, 2) * 60, 0, 0)}"
        else {
            val ms = (whole(data, 4, 4) * 1000 + 150) / 300
            "${LocalDate.ofEpochDay(DAY_1900 + whole(data, 0, 4).toInt())} ${clock(ms / 1000, ms % 1000, 3)}"
        }
        0x28 -> date(data, 0).toString()
        0x29 -> time(data, data.size)
        0x2A -> "${date(data, data.size - 3)} ${time(data, data.size - 3)}"
        0x2B -> { // stored in UTC, shown at its own offset
            val clock = data.size - 5
            val offset = whole(data, clock + 3, 2).toShort().toLong()
            val fraction = whole(data, 0, clock)
            val local = LocalDateTime.of(date(data, clock), java.time.LocalTime.MIN).plusSeconds(fraction / unit + offset * 60)
            val minutes = Math.abs(offset)
            "${local.toLocalDate()} ${clock(local.toLocalTime().toSecondOfDay().toLong(), fraction % unit, scale)} ${if (offset < 0) '-' else '+'}${two(minutes / 60)}:${two(minutes % 60)}"
        }
        0x24 -> hex(byteArrayOf(data[3], data[2], data[1], data[0], data[5], data[4], data[7], data[6]) + data.copyOfRange(8, 16))
            .let { "${it.substring(0, 8)}-${it.substring(8, 12)}-${it.substring(12, 16)}-${it.substring(16, 20)}-${it.substring(20)}" }
        0xA5, 0xAD, 0x22, UDT -> "0x" + hex(data)
        // On Android a decoder takes many times longer than these ways for the most frequent texts.
        0xA7, 0xAF, 0x23 -> String(data, if (data.all { it >= 0 }) Charsets.ISO_8859_1 else charset)
        VARIANT -> variant(data)
        else -> String(CharArray(data.size / 2) { (data[it * 2].toInt() and 255 or (data[it * 2 + 1].toInt() shl 8)).toChar() }).removePrefix("\uFEFF")
    }

    private val unit get() = POWERS[scale]

    private fun time(data: ByteArray, size: Int) = whole(data, 0, size).let { clock(it / unit, it % unit, scale) }

    private fun date(data: ByteArray, at: Int): LocalDate = LocalDate.ofEpochDay(FIRST_DAY + whole(data, at, 3))

    /** A sql_variant says in front which type it holds. */
    private fun variant(data: ByteArray): String {
        val base = data[0].toInt() and 255
        val head = data[1].toInt() and 255
        val value = data.copyOfRange(2 + head, data.size)
        fun at(i: Int) = data[2 + i].toInt() and 255
        val type = when (base) {
            0x29, 0x2A, 0x2B -> Type(base, scale = at(0))
            0x6A, 0x6C -> Type(base, precision = at(0), scale = at(1))
            0xA7, 0xAF -> Type(base, charset = charsetOf(at(0) or (at(1) shl 8) or (at(2) shl 16) or (at(3) shl 24), at(4)))
            else -> Type(base)
        }
        return type.text(value)
    }

    companion object {
        private const val VARIANT = 0x62
        private const val UDT = 0xF0
        private const val XML = 0xF1
        private val FIXED = mapOf(0x1F to 0, 0x30 to 1, 0x32 to 1, 0x34 to 2, 0x38 to 4, 0x3A to 4, 0x3B to 4, 0x3C to 8, 0x3D to 8, 0x3E to 8, 0x7A to 4, 0x7F to 8)
        private val BIG = setOf(0xA5, 0xA7, 0xAD, 0xAF, 0xE7, 0xEF)
        private val POWERS = LongArray(8).also { it[0] = 1; for (i in 1..7) it[i] = it[i - 1] * 10 }

        fun read(wire: Wire): Type = when (val id = wire.byte()) {
            in FIXED -> Type(id, FIXED.getValue(id))
            0x24, 0x26, 0x68, 0x6D, 0x6E, 0x6F -> Type(id, wire.byte())
            0x37, 0x3F, 0x6A, 0x6C -> Type(id, wire.byte(), wire.byte(), wire.byte())
            0x28 -> Type(id)
            0x29, 0x2A, 0x2B -> Type(id, scale = wire.byte())
            0xA5, 0xAD -> Type(id, wire.short())
            0xA7, 0xAF, 0xE7, 0xEF -> Type(id, wire.short(), charset = charsetOf(wire.int(), wire.byte()))
            0x23 -> Type(id, wire.int(), charset = charsetOf(wire.int(), wire.byte()))
            0x63 -> Type(id, wire.int()).also { wire.skip(5) }
            0x22, VARIANT -> Type(id, wire.int())
            XML -> {
                if (wire.byte() == 1) { // the schema that the XML follows
                    wire.text()
                    wire.text()
                    wire.text(long = true)
                }
                Type(id)
            }
            UDT -> {
                wire.short()
                wire.text()
                wire.text()
                val name = wire.text()
                wire.text(long = true)
                Type(id, udt = name)
            }
            else -> throw IOException("The server sent a type that this app does not know (0x${id.toString(16)})")
        }

        /** The number in some bytes, the lowest first, without a sign unless there are eight. */
        private fun whole(data: ByteArray, at: Int, size: Int): Long {
            var n = 0L
            for (i in at + size - 1 downTo at) n = n shl 8 or (data[i].toLong() and 255)
            return n
        }

        /** Java writes 1.0E10; people and SQL Server write 10000000000. */
        private fun real(text: String): String {
            if (text[text.length - 1] == 'N' || text.endsWith("y")) return text
            val number = BigDecimal(text)
            if (number.signum() == 0) return "0"
            val short = number.stripTrailingZeros()
            return if (short.precision() - short.scale() in -4..17) short.toPlainString() else text.replace(".0E", "E")
        }

        private fun two(number: Long) = number.toString().padStart(2, '0')

        private fun clock(seconds: Long, fraction: Long, digits: Int) =
            "${two(seconds / 3600)}:${two(seconds / 60 % 60)}:${two(seconds % 60)}" + if (digits == 0) "" else "." + fraction.toString().padStart(digits, '0')

        private fun hex(data: ByteArray): String {
            val out = CharArray(data.size * 2)
            for (i in data.indices) {
                out[i * 2] = HEX[data[i].toInt() shr 4 and 15]
                out[i * 2 + 1] = HEX[data[i].toInt() and 15]
            }
            return String(out)
        }
    }
}

/** The character set of a collation, which says how the bytes of char and varchar are to be read. */
internal fun charsetOf(info: Int, sort: Int): Charset {
    if (info ushr 26 and 1 == 1) return Charsets.UTF_8
    val page = when (sort) {
        0 -> pageOf(info and 0xFFFF)
        in 30..35 -> 437
        in 40..49, in 55..61 -> 850
        in 80..98 -> 1250
        in 104..108 -> 1251
        in 112..124 -> 1253
        in 128..130 -> 1254
        in 136..138 -> 1255
        in 144..146 -> 1256
        in 152..160 -> 1257
        else -> 1252
    }
    return PAGES.getOrPut(page) {
        val name = when (page) { 437 -> "IBM437"; 850 -> "IBM850"; 874 -> "x-windows-874"; 932 -> "windows-31j"; 936 -> "GBK"; 949 -> "x-windows-949"; 950 -> "x-windows-950"; else -> "windows-$page" }
        // Android and Java do not have the same names for all of them.
        listOf(name, name.removePrefix("x-"), "cp$page", "MS$page").firstNotNullOfOrNull { runCatching { Charset.forName(it) }.getOrNull() } ?: Charsets.ISO_8859_1
    }
}

private val PAGES = java.util.concurrent.ConcurrentHashMap<Int, Charset>()

/** The Windows code page of a language. The low ten bits name the language, the others the country or the script. */
private fun pageOf(language: Int) = when (language and 0x3FF) {
    0x05, 0x0E, 0x15, 0x18, 0x1B, 0x1C, 0x24, 0x42 -> 1250
    0x1A -> if (language == 0x0C1A || language == 0x1C1A || language == 0x201A) 1251 else 1250
    0x02, 0x19, 0x22, 0x23, 0x2F, 0x3F, 0x40, 0x44, 0x50, 0x6D, 0x85 -> 1251
    0x08 -> 1253
    0x1F -> 1254
    0x2C, 0x43 -> if (language ushr 10 == 2) 1251 else 1254
    0x0D -> 1255
    0x01, 0x20, 0x29, 0x80, 0x8C -> 1256
    0x25, 0x26, 0x27 -> 1257
    0x2A -> 1258
    0x1E -> 874
    0x11 -> 932
    0x12 -> 949
    0x04 -> if (language == 0x0404 || language == 0x0C04 || language == 0x1404) 950 else 936
    else -> 1252
}
