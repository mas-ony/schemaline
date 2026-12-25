package app.schemaline

import app.schemaline.tds.Address
import app.schemaline.tds.Column
import app.schemaline.tds.Connection
import app.schemaline.tds.Encrypt
import app.schemaline.tds.Listener
import app.schemaline.tds.Login
import app.schemaline.tds.Message
import app.schemaline.tds.SqlError
import app.schemaline.tds.Untrusted
import app.schemaline.tds.print
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Everything that a query answered. */
class Heard : Listener {
    var columns = emptyList<Column>()
    val rows = ArrayList<List<String?>>()
    val messages = ArrayList<Message>()
    val counts = ArrayList<Long?>()
    var cuts = 0
    override fun columns(columns: List<Column>) { this.columns = columns }
    override fun row(values: Array<String?>) { rows += values.toList() }
    override fun done(count: Long?) { counts += count }
    override fun message(message: Message) { messages += message }
    override fun cut() { cuts++ }
}

private val address = Address.parse(System.getenv("SCHEMALINE_SERVER").orEmpty())
val hasServer = address != null
val login by lazy { Login(address!!.host, address.port, user = System.getenv("SCHEMALINE_USER").orEmpty(), password = System.getenv("SCHEMALINE_PASSWORD").orEmpty(), trust = true) }

/** Talks to a real SQL Server, when the environment names one that may be written to. Robolectric brings the TLS of Android. */
@RunWith(RobolectricTestRunner::class)
class LiveTest {
    @Before fun server() = assumeTrue(hasServer)

    private fun ask(sql: String) = Heard().also { heard -> Connection.open(login).use { it.execute(sql, heard) } }

    @Test fun signsInWithEveryKindOfEncryption() {
        for (encrypt in listOf(Encrypt.OPTIONAL, Encrypt.MANDATORY)) Connection.open(login.copy(encrypt = encrypt)).use {
            assertEquals("master", it.database)
            assertTrue(it.version, it.major >= 11)
            val expected = if (encrypt == Encrypt.OPTIONAL) "FALSE" else "TRUE"
            assertEquals(expected, it.rows("SELECT encrypt_option FROM sys.dm_exec_connections WHERE session_id = @@SPID")[0][0])
        }
        assertEquals(18456, assertThrows(SqlError::class.java) { Connection.open(login.copy(password = "wrong")) }.said.number)
    }

    /** Needs a server whose certificate is for "localhost", and a store with the authority that signed it. */
    @Test fun checksCertificates() {
        assumeTrue(System.getenv("SCHEMALINE_TRUST") != null)
        val careful = login.copy(host = "localhost", trust = false)
        fun version(login: Login) = Connection.open(login).use { it.rows("SELECT CONVERT(varchar(20), CONVERT(binary(4), protocol_version), 1) FROM sys.dm_exec_connections WHERE session_id = @@SPID")[0][0] }
        assertEquals("0x74000004", version(careful))
        assertEquals("0x08000000", version(careful.copy(encrypt = Encrypt.STRICT)))
        assertEquals("0x74000004", version(careful.copy(host = "127.0.0.1", certificate = "localhost")))
        for (encrypt in listOf(Encrypt.MANDATORY, Encrypt.STRICT)) {
            val failure = assertThrows(Untrusted::class.java) { Connection.open(careful.copy(host = "127.0.0.1", encrypt = encrypt)) }
            assertEquals("CN=localhost", failure.certificate.subjectX500Principal.name)
            // It is good once the user has accepted it, and no other one is.
            val pinned = careful.copy(host = "127.0.0.1", encrypt = encrypt, pin = failure.certificate.print)
            assertEquals(if (encrypt == Encrypt.STRICT) "0x08000000" else "0x74000004", version(pinned))
            assertThrows(Untrusted::class.java) { Connection.open(pinned.copy(pin = pinned.pin.reversed())) }
        }
    }

    @Test fun readsEveryType() = Connection.open(login).use {
        fun ask(sql: String) = Heard().also { heard -> it.execute(sql, heard) }
        val values = listOf(
            "CAST(255 AS tinyint)" to "255", "CAST(-32768 AS smallint)" to "-32768", "-5" to "-5", "CAST(-9007199254740993 AS bigint)" to "-9007199254740993",
            "CAST(1 AS bit)" to "1", "CAST(-12345.678 AS decimal(20,5))" to "-12345.67800", "CAST(99999999999999999999999999999999999999 AS decimal(38,0))" to "9".repeat(38),
            "CAST(-922337203685477.5808 AS money)" to "-922337203685477.5808", "CAST(12.5 AS smallmoney)" to "12.5000",
            "CAST(0.1 AS float)" to "0.1", "CAST(1.5 AS real)" to "1.5", "CAST(1e10 AS float)" to "10000000000", "CAST(1e100 AS float)" to "1E100", "CAST(0 AS float)" to "0",
            "CAST('0001-01-01' AS date)" to "0001-01-01", "CAST('2026-12-23' AS date)" to "2026-12-23", "CAST('23:59:59.1234567' AS time)" to "23:59:59.1234567", "CAST('01:02:03' AS time(0))" to "01:02:03",
            "CAST('2026-12-23 14:05:06.997' AS datetime)" to "2026-12-23 14:05:06.997", "CAST('1753-01-01' AS datetime)" to "1753-01-01 00:00:00.000", "CAST('2026-12-23 14:05' AS smalldatetime)" to "2026-12-23 14:05:00",
            "CAST('9999-12-31 23:59:59.9999999' AS datetime2)" to "9999-12-31 23:59:59.9999999", "CAST('2026-12-23 01:30:00.5 +07:00' AS datetimeoffset(1))" to "2026-12-23 01:30:00.5 +07:00", "CAST('2026-12-23 01:30 -03:30' AS datetimeoffset(0))" to "2026-12-23 01:30:00 -03:30",
            "CAST('0E984725-C51C-4BF4-9960-E1C80E27ABA0' AS uniqueidentifier)" to "0E984725-C51C-4BF4-9960-E1C80E27ABA0", "0x00FFAB" to "0x00FFAB", "CAST(0x01 AS binary(3))" to "0x010000", "CAST(0x0102 AS varbinary(max))" to "0x0102",
            "'plain'" to "plain", "CAST('ab' AS char(4))" to "ab  ", "N'日本語 🙂'" to "日本語 🙂", "CAST(N'x' AS nchar(2))" to "x ", "CAST(REPLICATE(CAST('a' AS varchar(max)), 20000) AS varchar(max))" to "a".repeat(20000), "CAST(N'' AS nvarchar(max))" to "",
            "CAST('é€' AS varchar(9))" to "é€", "CAST(N'русский' COLLATE Cyrillic_General_CI_AS AS varchar(20))" to "русский", "CAST(N'日本語' COLLATE Japanese_CI_AS AS varchar(20))" to "日本語",
            "CAST(N'żółć' COLLATE Polish_CI_AS AS varchar(20))" to "żółć", "CAST(N'日 é 🙂' COLLATE Latin1_General_100_CI_AS_SC_UTF8 AS varchar(40))" to "日 é 🙂",
            "CAST('<a b=\"1\">x</a>' AS xml)" to "<a b=\"1\">x</a>", "CAST('text' AS text)" to "text", "CAST(N'ntext é' AS ntext)" to "ntext é", "CAST(0x0A AS image)" to "0x0A",
            "CAST(5 AS sql_variant)" to "5", "CAST(N'v é' AS sql_variant)" to "v é", "CAST(CAST(1.50 AS decimal(5,2)) AS sql_variant)" to "1.50", "CAST(CAST('2026-12-23' AS date) AS sql_variant)" to "2026-12-23",
            "geometry::STGeomFromText('POINT (1 2)', 0)" to "0x00000000010C000000000000F03F0000000000000040", "CAST('/1/' AS hierarchyid)" to "0x58", "NULL" to null, "CAST(NULL AS xml)" to null, "CAST(NULL AS varchar(max))" to null, "CAST(NULL AS sql_variant)" to null, "CAST(NULL AS text)" to null,
        )
        for ((sql, text) in values) {
            val heard = ask("SELECT $sql")
            assertEquals(sql, emptyList<String>(), heard.messages.map { it.text })
            assertEquals(sql, listOf(text), heard.rows[0])
        }
        // All at once, and a row that is almost only NULLs, which comes in another form.
        val heard = ask("SELECT ${values.joinToString { it.first }} UNION ALL SELECT 1, ${values.drop(1).joinToString { "NULL" }}")
        assertEquals(emptyList<String>(), heard.messages.map { it.text })
        assertEquals(listOf(values.map { it.second }, listOf("1") + values.drop(1).map { null }), heard.rows)
    }

    @Test fun hearsMessagesCountsAndErrors() {
        val heard = ask("PRINT 'hello'\nCREATE TABLE #a (n int)\nINSERT #a VALUES (1), (2)\nSELECT n FROM #a\nSELECT 1/0\nRAISERROR('mine', 16, 3)")
        assertEquals(listOf("hello", "Divide by zero error encountered.", "mine"), heard.messages.map { it.text })
        assertEquals(listOf(false, true, true), heard.messages.map { it.error })
        assertEquals(listOf(1, 5, 6), heard.messages.map { it.line })
        assertEquals(listOf(2L, 2L), heard.counts.filterNotNull().filter { it > 0 })
        assertEquals(listOf(listOf("1"), listOf("2")), heard.rows.filter { it.isNotEmpty() })
    }

    @Test fun keepsDatabaseAndTransaction() = Connection.open(login).use {
        it.execute("USE tempdb", Heard())
        assertEquals("tempdb", it.database)
        it.execute("BEGIN TRAN", Heard())
        assertTrue(it.inTransaction)
        assertEquals("1", it.rows("SELECT @@TRANCOUNT")[0][0])
        it.execute("COMMIT", Heard())
        assertFalse(it.inTransaction)
    }

    @Test fun takesParameters() = Connection.open(login).use {
        val odd = "it's \\\n [a] 日本 🙂"
        assertEquals(listOf(odd, null, "", "5"), it.rows("SELECT @p1, @p2, @p3, CONVERT(int, @p4) + 0", odd, null, "", "5")[0].toList())
        val long = "x".repeat(300_000)
        assertEquals(long, it.rows("SELECT @p1", long)[0][0])
        assertEquals(8134, assertThrows(SqlError::class.java) { it.rows("SELECT 1/0") }.said.number)
        assertEquals("1", it.rows("SELECT 1")[0][0])
    }

    @Test fun stopsAndGoesOn() = Connection.open(login).use {
        for (sql in listOf("WAITFOR DELAY '00:01:00'", "SELECT a.object_id, b.name FROM sys.all_columns a CROSS JOIN sys.all_columns b")) {
            val stop = thread { Thread.sleep(400); it.cancel() }
            val start = System.nanoTime()
            assertFalse(sql, it.execute(sql, Heard()))
            stop.join()
            assertTrue((System.nanoTime() - start) / 1e9 < 8)
            assertEquals("7", it.rows("SELECT 7")[0][0])
        }
        // A stop that comes at the same moment as the end must not spoil the next query.
        repeat(200) { n ->
            val stop = thread { it.cancel() }
            it.execute("SELECT $n", Heard())
            stop.join()
            assertEquals("$n", it.rows("SELECT $n")[0][0])
        }
    }

    @Test fun cutsHugeValues() {
        val heard = ask("SELECT REPLICATE(CAST(N'ab' AS nvarchar(max)), 3000000), 'after'")
        assertEquals(1, heard.cuts)
        assertEquals(2 * 1024 * 1024, heard.rows[0][0]!!.length)
        assertEquals("after", heard.rows[0][1])
    }
}
