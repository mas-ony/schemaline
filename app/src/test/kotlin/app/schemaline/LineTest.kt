package app.schemaline

import app.schemaline.data.Counted
import app.schemaline.data.Link
import app.schemaline.data.Mode
import app.schemaline.data.Said
import app.schemaline.tds.Connection
import app.schemaline.tds.Encrypt
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Stands between the app and the server, so that a test can cut the line, hold up everything on it, or let it refuse USE as Azure SQL does. */
private class Line(azure: Boolean = false) : AutoCloseable {
    // The small buffer is full before a long script is through.
    private val door = ServerSocket().apply { receiveBufferSize = 8192; bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0)) }
    private val ends = CopyOnWriteArrayList<Socket>()
    @Volatile var still = false
    val login = app.schemaline.login.copy(host = "127.0.0.1", port = door.localPort, encrypt = if (azure) Encrypt.OPTIONAL else Encrypt.MANDATORY)

    init {
        thread(isDaemon = true) {
            while (true) {
                val phone = try { door.accept() } catch (_: IOException) { return@thread }
                val server = Socket(app.schemaline.login.host, app.schemaline.login.port ?: 1433)
                ends += listOf(phone, server)
                pass(server, phone) { false }
                pass(phone, server) { part ->
                    // A script (1) in clear text begins behind 8 bytes of the packet and 22 of other facts.
                    (azure && part[0] == 1.toByte() && String(part, 30, 10, Charsets.UTF_16LE) == "USE [").also { if (it) phone.getOutputStream().write(REFUSED) }
                }
            }
        }
    }

    private fun pass(from: Socket, to: Socket, eats: (ByteArray) -> Boolean) = thread(isDaemon = true) {
        val part = ByteArray(4096)
        try {
            while (true) {
                val length = from.getInputStream().read(part)
                if (length < 0) break
                while (still) Thread.sleep(20)
                if (!eats(part)) to.getOutputStream().write(part, 0, length)
            }
        } catch (_: IOException) {
            // The other end is gone, and this one follows.
        }
        from.close()
        to.close()
    }

    fun cut() = ends.forEach { it.close() }
    override fun close() {
        still = false
        door.close()
        cut()
    }

    private companion object {
        /** An answer with error 40508, and the end of the answer. */
        val REFUSED: ByteArray = "No USE here".let { text ->
            val size = 8 + 17 + 2 * text.length + 13
            ByteBuffer.allocate(size).put(4).put(1).putShort(size.toShort()).putInt(0x100).order(ByteOrder.LITTLE_ENDIAN)
                .put(0xAA.toByte()).putShort((14 + 2 * text.length).toShort()).putInt(40508).put(1).put(16).putShort(text.length.toShort()).put(text.toByteArray(Charsets.UTF_16LE)).put(0).put(0).putInt(1)
                .put(0xFD.toByte()).putShort(2).putShort(0).putLong(0).array()
        }
    }
}

/** Lines that break or go silent, as Wi-Fi does, and a server that is not the usual one. */
@RunWith(RobolectricTestRunner::class)
class LineTest : ScreenTest() {
    @Before fun live() = assumeTrue(hasServer)

    private fun connect(line: Line): Pair<Link, Tab> {
        workshop().close()
        val link = Link(line.login, Connection.open(line.login)).also { app.links[server.id] = it }
        app.store.change(server.copy(used = 1))
        val tab = app.tab(draft("").id)
        open()
        return link to tab
    }

    /** What the tab says about a script. */
    private fun Tab.go(link: Link, script: String): List<String> {
        rule.runOnUiThread { start(link, Mode.RUN, script, 0) }
        until("the end of $script") { run?.going == false }
        return run!!.said.map { if (it is Counted) "${it.rows} rows" else (it as Said).text }
    }

    /** Alone, the second half of a transfer would stay. */
    @Test fun runsNothingOfALostTransaction() = Line().use { line ->
        workshop().use { it.run("DROP TABLE IF EXISTS dbo.Money; CREATE TABLE dbo.Money (id int PRIMARY KEY, amount int); INSERT dbo.Money VALUES (1, 100), (2, 200)") }
        val (link, tab) = connect(line)
        tab.go(link, "BEGIN TRAN UPDATE dbo.Money SET amount = 50 WHERE id = 1")
        line.cut()
        // The first one finds out that the line is cut.
        val said = List(2) { tab.go(link, "UPDATE dbo.Money SET amount = 250 WHERE id = 2") }
        workshop().use { assertEquals(listOf("100", "200"), it.rows("SELECT amount FROM dbo.Money ORDER BY id").map { row -> row[0] }) }
        assertEquals(listOf(text(R.string.transaction_lost)), said[1])
        // With that said, the next one is on its own.
        assertEquals(listOf("1 rows"), tab.go(link, "UPDATE dbo.Money SET amount = 0 WHERE id = 1"))
        workshop().use { it.run("DROP TABLE dbo.Money") }
        Unit
    }

    /** The script is still on its way out, and nothing gets past it. */
    @Test fun stopsOnASilentLine() = Line().use { line ->
        val (link, tab) = connect(line)
        tab.go(link, "SELECT 1")
        line.still = true
        rule.runOnUiThread { tab.start(link, Mode.RUN, "SELECT 1 -- " + "x".repeat(1_900_000), 0) }
        Thread.sleep(500)
        rule.runOnUiThread { tab.stop() }
        Thread.sleep(8_000)
        until("the end") { tab.run?.going == false }
    }

    @Test fun changesTheDatabaseWithoutUse() = Line(azure = true).use { line ->
        val (link, tab) = connect(line)
        fun pick(database: String) = app.store.change(tab.draft!!.copy(database = database))
        for (database in listOf("tempdb", "Workshop")) {
            pick(database)
            assertEquals(listOf("1 rows"), tab.go(link, "SELECT DB_NAME()"))
            assertEquals(database, tab.run!!.tables.single().get(0)[0])
            assertEquals(database, runBlocking { link.ask(database) { rows("SELECT DB_NAME()") } }[0][0])
        }
        // Another connection would undo what is open on this one.
        tab.go(link, "BEGIN TRAN")
        pick("tempdb")
        assertEquals(listOf("No USE here"), tab.go(link, "SELECT 1"))
        assertTrue(tab.unfinished)
    }
}
