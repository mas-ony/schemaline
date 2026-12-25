package app.schemaline

import app.schemaline.data.Condition
import app.schemaline.data.Counted
import app.schemaline.data.Format
import app.schemaline.data.How
import app.schemaline.data.Mode
import app.schemaline.data.Rows
import app.schemaline.data.Run
import app.schemaline.data.SHORT
import app.schemaline.data.Said
import app.schemaline.data.Sorting
import app.schemaline.data.Table
import app.schemaline.data.arrange
import app.schemaline.data.export
import app.schemaline.data.summary
import app.schemaline.data.takes
import app.schemaline.tds.Column
import app.schemaline.tds.Kind
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.concurrent.thread
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RowsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun rows(vararg columns: Column, values: List<Array<String?>> = emptyList()) = Rows(folder.newFile(), columns.toList()).apply { values.forEach(::add) }

    @Test fun keepsValuesOfAnySize() {
        val rows = rows(Column("a", "x"), Column("b", "x"), Column("c", "x"))
        val sizes = listOf(0, 1, 126, 127, 128, 300, 16_383, 16_384, 65_535, 65_536, 200_000)
        val all = sizes.flatMap { n -> listOf(arrayOf("é".repeat(n), null, "$n"), arrayOf<String?>(null, "x".repeat(n), "")) }
        for ((i, row) in all.withIndex()) {
            rows.add(row)
            assertArrayEquals(row, rows.get(i))
        }
        for (i in all.indices.shuffled()) assertArrayEquals(all[i], rows.get(i))
        val short = rows.get(20, SHORT)
        assertEquals("é".repeat(SHORT / 2) + "…", short[0])
        assertEquals("200000", short[2])
        // Cut in the middle of a character of three bytes, and of an emoji.
        rows.add(arrayOf("日".repeat(200), "🙂".repeat(100), "a🙂".repeat(100)))
        assertEquals(listOf("日".repeat(33) + "…", "🙂".repeat(25) + "…", "a🙂".repeat(20) + "…"), rows.get(all.size, 100).toList())
    }

    @Test fun canBeReadWhileItGrows() {
        val rows = rows(Column("n", "int"))
        val writer = thread { repeat(200_000) { rows.add(arrayOf("$it")) } }
        var seen = 0
        while (writer.isAlive || seen < 200_000) {
            seen = rows.size
            if (seen > 0) for (i in listOf(0, seen / 2, seen - 1)) assertEquals("$i", rows.get(i)[0])
        }
        for (i in listOf(4_095, 4_096, 8_191, 8_192)) assertEquals("$i", rows.get(i)[0])
        rows.close()
    }

    /** What has no place in the file is still in the memory, and the page goes on showing it. */
    @Test fun canBeReadWhenThePhoneIsFull() {
        val full = Files.createSymbolicLink(folder.root.toPath().resolve("full"), Paths.get("/dev/full")).toFile()
        val rows = Rows(full, listOf(Column("n", "int")))
        repeat(30) { rows.add(arrayOf("$it")) }
        assertEquals(listOf("0", "29"), listOf(0, 29).map { rows.get(it)[0] })
        assertThrows(IOException::class.java) { repeat(100_000) { rows.add(arrayOf("$it")) } }
        assertEquals("29", rows.get(29)[0])
    }

    /** The next run closes a result while a page may still show, sort or save it. */
    @Test fun isEmptyWhenItIsClosed() {
        val rows = rows(Column("n", "int", Kind.NUMBER), values = List(3) { arrayOf("$it") })
        rows.close()
        assertEquals(listOf(null), rows.get(2).toList())
        assertEquals(3, rows.arrange(Sorting(0, false), listOf(Condition(0, How.EMPTY))).size)
        // Nobody wants a file full of nothing.
        assertThrows(IOException::class.java) { rows.text(Format.CSV) }
    }

    @Test fun keepsTheErrorBehindManyMessages() {
        val run = Run(folder.root, Mode.RUN)
        repeat(6_000) { run.say(Counted(1, false)) }
        run.say(Said("mistake", error = true))
        run.fail("lost")
        assertEquals(listOf("mistake", "lost", "Only the first 5000 messages are kept. Left out: 1000"), run.said.drop(5_000).map { (it as Said).text })
        assertEquals(2, run.errors)
    }

    private val table get() = rows(
        Column("id", "int", Kind.NUMBER), Column("name", "nvarchar(50)"), Column("", "bit", Kind.NUMBER), Column("name", "datetime2(0)", Kind.DATE), Column("big", "decimal(38,2)", Kind.NUMBER),
        values = listOf(
            arrayOf("10", "Ayu, \"A\"", "1", "2026-12-23 08:30:00", "12345678901234567.89"),
            arrayOf("9", "a|b\\c\r\nd <&> \u0001", "0", "1753-01-01 00:00:00", "-0.50"),
            arrayOf(null, null, null, null, null),
            arrayOf("-3", " é日🙂 ", "1", "2026-12-24 23:59:59", "7"),
        ),
    )

    private fun Rows.text(format: Format, some: IntArray? = null) = ByteArrayOutputStream().also { export(format, it, some) }.toString("UTF-8")

    @Test fun writesText() {
        // An empty text has quotes, so that it is not the same as NULL.
        assertEquals("id,name,\"\",name,big\r\n10,\"Ayu, \"\"A\"\"\",1,2026-12-23 08:30:00,12345678901234567.89\r\n9,\"a|b\\c\r\nd <&> \u0001\",0,1753-01-01 00:00:00,-0.50\r\n,,,,\r\n-3,\" é日🙂 \",1,2026-12-24 23:59:59,7\r\n", table.text(Format.CSV))
        val json = Json.parseToJsonElement(table.text(Format.JSON)).jsonArray
        assertEquals("""{"id":9,"name":"a|b\\c\r\nd <&> \u0001","Column3":false,"name (2)":"1753-01-01 00:00:00","big":-0.50}""", json[1].toString())
        assertEquals("""{"id":null,"name":null,"Column3":null,"name (2)":null,"big":null}""", json[2].jsonObject.toString())
        assertEquals("[\n]\n", table.text(Format.JSON, IntArray(0)))
        assertEquals("| id | name | Column3 | name (2) | big |\n| ---: | --- | ---: | --- | ---: |\n| 9 | a\\|b\\\\c<br>d <&> \u0001 | 0 | 1753-01-01 00:00:00 | -0.50 |\n", table.text(Format.MARKDOWN, intArrayOf(1)))
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(table.text(Format.XML).byteInputStream()).getElementsByTagName("column")
        assertEquals("a|b\\c\r\nd <&> ", xml.item(6).textContent)
        assertEquals("true", xml.item(11).attributes.getNamedItem("null").nodeValue)
    }

    @Test fun writesWorkbooks() {
        val bytes = ByteArrayOutputStream().also { table.export(Format.EXCEL, it) }.toByteArray()
        System.getenv("SCHEMALINE_SHOTS")?.let { File(it, "result.xlsx").writeBytes(bytes) }
        val parts = HashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip -> generateSequence { zip.nextEntry }.forEach { parts[it.name] = zip.readBytes().decodeToString() } }
        for (part in parts.values) DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(part.byteInputStream())
        val sheet = parts.getValue("xl/worksheets/sheet1.xml")
        // A time that is as long as a date is still no date.
        val times = rows(Column("t", "time(1)", Kind.DATE), Column("t", "time(7)", Kind.DATE), values = listOf(arrayOf("12:30:45.5", "12:30:45.1234567")))
        ZipInputStream(ByteArrayInputStream(ByteArrayOutputStream().also { times.export(Format.EXCEL, it) }.toByteArray())).use { zip ->
            generateSequence { zip.nextEntry }.first { it.name == "xl/worksheets/sheet1.xml" }
            zip.readBytes().decodeToString().let { assertTrue(it, ">12:30:45.5</t>" in it && ">12:30:45.1234567</t>" in it) }
        }
        assertTrue(sheet, "<c><v>10</v></c>" in sheet && "<c s=\"3\"><v>46379.354166666664</v></c>" in sheet && ">12345678901234567.89</t>" in sheet && ">1753-01-01 00:00:00</t>" in sheet)
    }

    @Test fun sortsAndFilters() {
        fun shown(sorting: Sorting?, vararg conditions: Condition) = table.arrange(sorting, conditions.toList()).toList()
        assertEquals(listOf(2, 3, 1, 0), shown(Sorting(0, false)))
        assertEquals(listOf(0, 1, 3, 2), shown(Sorting(0, true)))
        assertEquals(listOf(0), shown(null, Condition(1, How.CONTAINS, "ayu")))
        assertEquals(listOf(1, 0), shown(Sorting(0, false), Condition(0, How.MORE, "8")))
        assertEquals(listOf(3), shown(null, Condition(4, How.IS, "7.00")))
        assertEquals(listOf(2), shown(null, Condition(0, How.EMPTY)))
        assertEquals(listOf(3), shown(null, Condition(0, How.FILLED), Condition(3, How.MORE, "2026-12-24")))
        // Among numbers "ten" would be 0, and every row above it would fit.
        for (text in listOf("ten", "1,5", " ")) assertFalse(text, Kind.NUMBER.takes(How.MORE, text))
        assertTrue(Kind.NUMBER.takes(How.LESS, " -1.5 ") && Kind.NUMBER.takes(How.CONTAINS, "5a") && Kind.TEXT.takes(How.IS, "ten"))
    }

    /** The quick way finds what the simple one does. */
    @Test fun findsTextsInAnyCase() {
        val values = listOf("", "a", "Kelvin \u212A", "kelvin", "\u017Ftraße STRASSE", "aaab AAAB", "🙂 x 🙂y", "İi Iı", "привет ПРИВЕТ")
        val parts = values.flatMap { v -> v.indices.flatMap { a -> (a..v.length).map { b -> v.substring(a, b) } } }.toSet()
        for (part in parts) Condition(0, How.CONTAINS, part).let { for (value in values) assertEquals("$part in $value", value.contains(part, true), it.isIn(value)) }
    }

    /** Values of 100,000 letters that are together more than the memory of the tests. */
    @Test fun looksAtWholeValuesOneByOne() {
        val filler = "x".repeat(100_000)
        val long = object : Table {
            override val columns = listOf(Column("t", "nvarchar(max)"))
            override val size = 15_000
            override fun get(row: Int, most: Int) = arrayOf<String?>("${row % 100} " + if (most < filler.length) filler.take(most) + "…" else "$filler$row")
        }
        assertEquals(listOf(14_907), long.arrange(Sorting(0, true), listOf(Condition(0, How.IS, long.get(14_907, Int.MAX_VALUE)[0]!!))).toList())
        assertEquals(listOf(99, 199), long.arrange(Sorting(0, true), emptyList()).take(2))
        assertEquals(15_000, summary((0 until long.size).asSequence().map { long.get(it, Int.MAX_VALUE)[0] }.asIterable(), Kind.TEXT).distinct)
    }

    @Test fun addsUp() {
        val sum = summary(listOf("1.5", "2", null, "2", "10"), Kind.NUMBER)
        assertEquals(listOf("5", "1", "3", "15.5", "3.875", "1.5", "10"), listOf(sum.count, sum.nulls, sum.distinct, sum.sum, sum.average, sum.least, sum.most).map { "$it" })
        assertEquals("300", summary(listOf("200", "400"), Kind.NUMBER).average.toString())
        assertEquals(null, summary(listOf("b", "a"), Kind.TEXT).sum)
    }
}
