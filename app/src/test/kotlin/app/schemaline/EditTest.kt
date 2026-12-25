package app.schemaline

import app.schemaline.data.Folder
import app.schemaline.data.RowGone
import app.schemaline.data.Rows
import app.schemaline.data.Sheet
import app.schemaline.data.delete
import app.schemaline.data.fill
import app.schemaline.data.insert
import app.schemaline.data.list
import app.schemaline.data.query
import app.schemaline.data.sheet
import app.schemaline.data.update
import app.schemaline.tds.Connection
import app.schemaline.tds.SqlError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class EditTest {
    @get:Rule val folder = TemporaryFolder()
    @Before fun server() = assumeTrue(hasServer)

    private fun Connection.open(name: String): Sheet = sheet(list(Folder.TABLES).single { it.label == name })
    private fun Connection.all(sheet: Sheet, where: String = "", order: String = "") = fill(sheet.query(1000, where, order)) { Rows(folder.newFile(), it) }.let { r -> List(r.size) { r.get(it) } }

    @Test fun changesRows() = workshop().use {
        it.run("BEGIN TRAN")
        val sheet = it.open("shop.Repairs")
        assertEquals(listOf("repair_id"), sheet.key.map { k -> sheet.fields[k].name })
        assertEquals(listOf("repair_id", "total", "is_open", "changed"), sheet.fields.filter { f -> f.fixed }.map { f -> f.name })
        val row = it.all(sheet, "ticket = 5005")[0]
        val labour = sheet.fields.indexOfFirst { f -> f.name == "labour" }
        val now = it.update(sheet, row, mapOf(labour to "1234.5", labour - 1 to null))
        assertEquals(listOf(row[0], null, "1234.5000"), listOf(now[0], now[labour - 1], now[labour]))
        assertEquals(now[labour]!!.toBigDecimal() + now[labour + 1]!!.toBigDecimal(), now[labour + 2]!!.toBigDecimal())
        assertEquals(515, assertThrows(SqlError::class.java) { it.update(sheet, row, mapOf(labour to null)) }.said.number)
        // The failed change ended the transaction, and with it the first one.
        assertFalse(it.inTransaction)
        assertEquals(row.toList(), it.all(sheet, "ticket = 5005")[0].toList())
        val made = it.insert(sheet, mapOf(2 to "101"))
        assertTrue(made[1]!!.toInt() >= 5000 && made[3]!!.startsWith("20"))
        it.delete(sheet, made)
        assertThrows(RowGone::class.java) { it.delete(sheet, made) }
        assertThrows(RowGone::class.java) { it.update(sheet, made, mapOf(labour to "1")) }
        Unit
    }

    /** Every type goes in as the app shows it and must come out the same, also when the user's language writes dates in another order. */
    @Test fun keepsEveryType() = workshop().use {
        it.run(
            """
            SET LANGUAGE British;
            DROP TABLE IF EXISTS dbo.Everything;
            CREATE TABLE dbo.Everything (
                k1 datetime NOT NULL, k2 varbinary(4) NOT NULL, k3 float NOT NULL, k4 varchar(5) COLLATE Latin1_General_CS_AS NOT NULL, ti tinyint, bi bigint, b bit, de decimal(20, 6), mo money, re real,
                da date, tm time(3), d2 datetime2(7), sd smalldatetime, dz datetimeoffset(2), g uniqueidentifier, c char(3), vm varchar(max), nm nvarchar(max), bm varbinary(max), x xml, t text, nt ntext, im image,
                v sql_variant, geo geometry, PRIMARY KEY (k1, k2, k3, k4));
            """,
        )
        val sheet = it.open("dbo.Everything")
        assertEquals(listOf("v", "geo"), sheet.fields.filter { f -> f.fixed }.map { f -> f.name })
        val values = listOf(
            "2026-03-04 05:06:07.997", "0x00FF", "0.1", "aB", "255", "-9223372036854775808", "1", "-12345678901234.123456", "922337203685477.5807", "1.1",
            "2026-03-04", "23:59:59.123", "0001-02-03 04:05:06.1234567", "2026-03-04 05:06:00", "2026-03-04 05:06:07.89 -03:30", "0E984725-C51C-4BF4-9960-E1C80E27ABA0", "a c", "it's\r\n", "日本 🙂 '", "0x", "<a>é</a>", "old", "old 日", "0x0102",
        )
        val row = it.insert(sheet, values.withIndex().associate { (i, v) -> i to v })
        assertEquals(values, row.take(values.size))
        val next = it.update(sheet, row, mapOf(0 to "2027-12-31 00:00:00.003", 1 to "0x01", 2 to "1E100", 3 to "Ab", 17 to ""))
        assertEquals(listOf("2027-12-31 00:00:00.003", "0x01", "1E100", "Ab", ""), next.take(4) + next[17])
        // A text that is too long must not be cut without a word.
        for (wrong in listOf(3 to "too long", 4 to "256", 8 to "12,50", 10 to "31/12/2026x", 6 to "perhaps", 19 to "FF", 20 to "<a>")) assertThrows("$wrong", SqlError::class.java) { it.update(sheet, next, mapOf(wrong)) }
        assertEquals(next.toList(), it.all(sheet)[0].toList())
        // An emptied number or date is not 0, nor the year 1900.
        assertEquals(listOf(null, null, null), it.update(sheet, next, mapOf(4 to "", 8 to "", 10 to " ")).let { row -> listOf(row[4], row[8], row[10]) })
        it.delete(sheet, next)
        assertEquals(0, it.all(sheet).size)
        it.run("DROP TABLE dbo.Everything")
        Unit
    }

    /** The database of the workshop would write their letters as question marks. */
    @Test fun findsKeysInOtherAlphabets() = workshop().use {
        for ((collation, word) in listOf("Cyrillic_General_CI_AS" to "привет", "Latin1_General_100_CI_AS_SC_UTF8" to "日本 🙂")) {
            it.run("DROP TABLE IF EXISTS dbo.Words; CREATE TABLE dbo.Words (word varchar(20) COLLATE $collation PRIMARY KEY, n int NOT NULL)")
            val sheet = it.open("dbo.Words")
            val row = it.insert(sheet, mapOf(0 to word, 1 to "1"))
            assertEquals(listOf(word, "2"), it.update(sheet, row, mapOf(1 to "2")).toList())
            assertEquals(515, assertThrows(SqlError::class.java) { it.update(sheet, row, mapOf(1 to "")) }.said.number)
            it.delete(sheet, row)
            assertEquals(0, it.all(sheet).size)
        }
        it.run("DROP TABLE dbo.Words")
        Unit
    }

    /** The server itself writes when a price was valid, and a vector travels as a text. */
    @Test fun knowsNewerColumns() = workshop().use {
        it.run("DROP TABLE IF EXISTS dbo.Priced; CREATE TABLE dbo.Priced (id int PRIMARY KEY, price money, since datetime2 GENERATED ALWAYS AS ROW START, until datetime2 GENERATED ALWAYS AS ROW END, PERIOD FOR SYSTEM_TIME (since, until))")
        val sheet = it.open("dbo.Priced")
        assertEquals(listOf("since", "until"), sheet.fields.filter { f -> f.fixed }.map { f -> f.name })
        assertEquals("5.0000", it.insert(sheet, mapOf(0 to "1", 1 to "5"))[1])
        it.run("DROP TABLE dbo.Priced")
        assumeTrue(it.major >= 17)
        it.run("DROP TABLE IF EXISTS dbo.Points; CREATE TABLE dbo.Points (id int PRIMARY KEY, v vector(3))")
        val points = it.open("dbo.Points")
        val row = it.insert(points, mapOf(0 to "1", 1 to "[1, 2, 3]"))
        assertTrue(row[1], row[1]!!.startsWith("[1.0") && it.update(points, row, mapOf(1 to "[3, 2, 1]"))[1]!!.startsWith("[3.0"))
        it.run("DROP TABLE dbo.Points")
        Unit
    }

    @Test fun readsTablesWithoutKey() = workshop().use {
        val odd = it.open("dbo.odd ] name")
        assertFalse(odd.editable)
        assertEquals(2, it.all(odd, "[order] = 1").size)
        assertEquals(102, assertThrows(SqlError::class.java) { it.all(it.open("shop.Bikes"), "maker IN ()") }.said.number)
        // Columns that fill themselves only: a new row needs no values at all.
        it.run("DROP TABLE IF EXISTS dbo.Auto; CREATE TABLE dbo.Auto (id int IDENTITY PRIMARY KEY, at datetime2(0) DEFAULT SYSDATETIME())")
        assertEquals("1", it.insert(it.open("dbo.Auto"), emptyMap())[0])
        it.run("DROP TABLE dbo.Auto")
        Unit
    }
}
