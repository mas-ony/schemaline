package app.schemaline

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import app.schemaline.data.Cell
import app.schemaline.data.Lines
import app.schemaline.data.Notebook
import app.schemaline.data.Server
import app.schemaline.data.TableOutput
import app.schemaline.data.Theme
import app.schemaline.tds.Column
import app.schemaline.tds.Connection
import app.schemaline.tds.Kind
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast

/** A server that takes the call and then says nothing. */
@RunWith(RobolectricTestRunner::class)
class SilentTest : ScreenTest(SMALL_PHONE) {
    private val silent = ServerSocket(0)
    @After fun hangUp() = silent.close()

    @Before fun add() {
        app.store.change(Server("s", "Silent", "127.0.0.1,${silent.localPort}", "x", app.vault.seal("y"), seconds = 1))
        open()
        tap("Silent")
        see("Connecting to Silent")
    }

    @Test fun givesUp() {
        see(R.string.not_connected)
        see(R.string.error_no_answer)
        tap(R.string.edit)
        see(R.string.edit_server)
    }

    /** A password that shall not be remembered is still known when it has just been typed. */
    @Test fun asksOnceForThePassword() {
        tap(R.string.cancel)
        tap(R.string.add_server)
        type(R.string.server, "localhost,${silent.localPort}")
        type(R.string.user, "x")
        type(R.string.password, "y")
        tap(R.string.remember_password)
        tap(R.string.save_and_connect)
        see("Connecting to localhost")
        assertEquals(null, app.store.saved.value.servers.last().secret)
    }

    @Test fun forgetsWhatWasCancelled() {
        tap(R.string.cancel)
        Thread.sleep(1500)
        settle()
        assertTrue(shown().toString(), text(R.string.not_connected) !in shown())
    }
}

/** Files that other apps have, change or get. */
@RunWith(RobolectricTestRunner::class)
class FileTest : ScreenTest(SMALL_PHONE) {
    private var uri = Uri.parse("content://files/a.sql")
    private var file = "SELECT 1"

    @Before fun lend(): Unit = shadowOf(ApplicationProvider.getApplicationContext<Context>().contentResolver).run {
        registerInputStreamSupplier(uri) { file.byteInputStream() }
        registerOutputStreamSupplier(uri) { object : ByteArrayOutputStream() { override fun close() { file = toString() } } }
    }

    private fun take(): Tab {
        app.run { nav.go(app.open(uri)) }
        settle()
        return app.tab(app.store.saved.value.drafts.single().id)
    }

    /** Its results make a notebook large, and what the app has saved it must open again. */
    @Test fun opensLargeNotebooks() {
        uri = Uri.parse("content://files/a.ipynb")
        lend()
        val table = Lines(List(12) { Column("column_$it", "") }, List(1_000) { row -> Array(12) { "value $row of $it" } })
        file = Notebook(List(5) { Cell(true, "SELECT $it", listOf(TableOutput(table))) }).write()
        assertTrue(file.length > 4_000_000)
        open()
        app.run { nav.go(app.open(uri)) }
        until("the notebook") { nav.stack.size == 2 }
        assertEquals(5, app.tab(app.store.saved.value.drafts.single().id).pad.blocks.size)
    }

    @Test fun keepsHowOftenABatchRuns() {
        file = "INSERT t VALUES (1)\nGO 5\nSELECT 1"
        open()
        take()
        tap(R.string.more)
        tap(R.string.to_notebook)
        assertEquals(listOf("INSERT t VALUES (1)\nGO 5", "SELECT 1"), app.tab(app.store.saved.value.drafts.last().id).pad.blocks.map { it.text.text })
    }

    @Test fun refusesWhatIsNoText() {
        open()
        file = "PK\u0003\u0004\u0014\u0000"
        app.run { nav.go(app.open(uri)) }
        settle()
        assertEquals(text(R.string.error_binary), ShadowToast.getTextOfLatestToast())
        assertEquals(0, app.store.saved.value.drafts.size)
    }

    @Test fun renames() {
        open()
        take()
        tap(R.string.more)
        tap(R.string.rename)
        rule.onNode(hasSetTextAction() and isFocused()).performTextInput("b.sql")
        tap(R.string.save)
        see("b.sql")
        assertEquals("typing replaces the old name", "b.sql", app.store.saved.value.drafts.single().title)
    }

    private fun save() { tap(R.string.more); tap(R.string.save) }

    /** Another app may have put something else there, and it would be gone. */
    @Test fun asksBeforeItReplacesWhatItCannotRead() {
        open()
        val tab = take()
        rule.runOnUiThread { tab.sql.replace(0, 0, "-- mine\n") }
        for (other in listOf("INSERT ".repeat(400_000), "PK\u0003\u0004\u0000")) {
            file = other
            save()
            see(R.string.newer_question)
            tap(R.string.cancel)
            assertTrue("the file is as it was", file == other)
        }
        save()
        tap(R.string.replace)
        assertEquals("-- mine\nSELECT 1", file)
    }

    /** Android stops an app that hands over too much at once. */
    @Test fun sharesALongTextAsAFile() {
        open()
        for (length in listOf(1_000, 300_000)) {
            file = "-- " + "é".repeat(length)
            take()
            tap(R.string.more)
            tap(R.string.share)
            val sent = shadowOf(rule.activity).nextStartedActivity.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)!!
            assertEquals(length > 100_000, sent.hasExtra(Intent.EXTRA_STREAM))
            assertEquals(if (length > 100_000) "application/octet-stream" else "text/plain", sent.type)
            assertTrue("all of it", (sent.getStringExtra(Intent.EXTRA_TEXT) ?: File(app.shared, "a.sql").readText()) == file)
        }
    }

    @Test fun tidiesUp() {
        file = "select 1 as a\nselect 2 as b"
        open()
        val tab = take()
        fun tidy(): String { tap(R.string.more); tap(R.string.tidy); return tab.sql.text.trimEnd() }
        rule.runOnUiThread { tab.sql.goTo(1) }
        assertEquals("only what is marked", "select 1 as a\nSELECT 2 AS b", tidy())
        assertEquals("SELECT 2 AS b", tab.sql.selected)
        rule.runOnUiThread { tab.sql.replace(8, 8, "") }
        assertEquals("SELECT 1 AS a\nSELECT 2 AS b", tidy())
        assertEquals("the cursor stays", 8 to 8, tab.sql.start to tab.sql.end)
    }

    @Test fun losesNobodysChanges() {
        open()
        val tab = take()
        assertEquals("SELECT 1", tab.sql.text)
        file = "SELECT 2"
        assertSame("the same file is not opened twice", tab, take())
        assertEquals("nothing was typed, so the new text comes in", "SELECT 2", tab.sql.text)
        assertEquals(2, nav.stack.size)

        rule.runOnUiThread { tab.sql.replace(0, 0, "-- mine\n") }
        file = "SELECT 3"
        take()
        assertEquals("-- mine\nSELECT 2", tab.sql.text)
        save()
        see(R.string.newer_question)
        tap(R.string.cancel)
        assertEquals("SELECT 3", file)
        save()
        tap(R.string.replace)
        assertEquals("-- mine\nSELECT 2", file)
        rule.runOnUiThread { tab.sql.replace(0, 0, "-- more\n") }
        save()
        assertEquals("nobody else has changed it", "-- more\n-- mine\nSELECT 2", file)
    }
}

/** Results that need no server, because they are in a notebook. */
@RunWith(RobolectricTestRunner::class)
class FilterTest : ScreenTest(SMALL_PHONE) {
    @Test fun comparesNumbersWithNumbersOnly() {
        val draft = app.new("Prices", Notebook(listOf(Cell(true, "SELECT price FROM parts"))).write(), notebook = true)
        app.tab(draft.id).pad.blocks[0].outputs = listOf(TableOutput(Lines(listOf(Column("price", "money", Kind.NUMBER)), List(4) { arrayOf("$it.50") })))
        nav.open(draft)
        open()
        tap("price")
        tap(R.string.is_more)
        type(R.string.value, "1,5")
        see(R.string.not_a_number)
        shoot("no-number")
        tap(R.string.filter)
        see(R.string.not_a_number)
        type(R.string.value, " 1.5 ")
        tap(R.string.filter)
        see("price: 2.50")
        see(text(R.string.rows_of, "2", "4"))
        assertTrue(shown().toString(), "price: 1.50" !in shown())
    }

    @Test fun tellsWhenItCannotKeepWhatIsTyped() {
        open()
        val draft = app.new("Full", "SELECT 1")
        // The file for the new text cannot be made, as on a phone without room.
        File(context.filesDir, "test/${draft.id}.txt.new/x").mkdirs()
        rule.runOnUiThread { app.tab(draft.id).sql.replace(0, 0, "-- ") }
        until("a message") { "Failed to create" in ShadowToast.getTextOfLatestToast().orEmpty() }
    }

    /** Nearly every tap changes what the app remembers. */
    @Test fun goesOnWhenThePhoneIsFull() {
        nav.go(Route.Settings)
        open()
        File(context.filesDir, "test/saved.json.new/x").mkdirs()
        tap(R.string.theme)
        tap(R.string.theme_dark)
        until("a message") { "Failed to create" in ShadowToast.getTextOfLatestToast().orEmpty() }
        assertEquals(Theme.DARK, app.store.saved.value.settings.theme)
    }

    /** Compose stops the app when something is longer than it can measure. */
    @Test fun looksCloselyAtLargePlans() {
        fun step(name: String, inside: String = "") = """<RelOp PhysicalOp="$name" LogicalOp="$name" EstimateRows="1" EstimatedTotalSubtreeCost="1"><Join>$inside</Join></RelOp>"""
        val joins = (1..100).fold(step("Index Seek")) { all, _ -> step("Nested Loops", all + step("Index Seek")) }
        nav.go(Route.Plan("Many tables", """<ShowPlanXML><StmtSimple StatementText="SELECT many"><QueryPlan>$joins</QueryPlan></StmtSimple></ShowPlanXML>"""))
        open()
        repeat(6) { tap(R.string.zoom_in) }
        see("Nested Loops")
    }

    /** Writing much takes so long that a short text could overtake it. */
    @Test fun keepsWhatWasTypedLast() {
        open()
        val draft = app.new("Long", Notebook(listOf(Cell(true, "SELECT 1"))).write(), notebook = true)
        val tab = app.tab(draft.id)
        val block = tab.pad.blocks[0]
        fun type(text: String) = rule.runOnUiThread { block.text.replace(0, block.text.text.length, text) }
        block.outputs = listOf(TableOutput(Lines(List(300) { Column("c$it", "int") }, List(1_000) { row -> Array(300) { "$row" } })))
        type("SELECT 2")
        settle()
        block.outputs = emptyList()
        type("SELECT 3")
        until("the last text") { app.store.read(draft.id) == tab.written() }
        Thread.sleep(2_000)
        assertEquals(tab.written(), app.store.read(draft.id))
    }
}

/** Adding a server, connecting and looking around, as somebody does with a new phone. */
@RunWith(RobolectricTestRunner::class)
class BrowseTest : ScreenTest(SMALL_PHONE) {
    @Before fun live() = assumeTrue(hasServer)

    @Test fun changesAnExpiredPassword() = Connection.open(login).use { admin ->
        val gone = "IF SUSER_ID(N'forgetful') IS NOT NULL DROP LOGIN forgetful"
        admin.run("$gone\nGO\nCREATE LOGIN forgetful WITH PASSWORD = N'First-Pass-123' MUST_CHANGE, CHECK_EXPIRATION = ON, CHECK_POLICY = ON")
        app.store.change(Server("f", "Workshop server", "${login.host},${login.port}", "forgetful", app.vault.seal("First-Pass-123"), trust = true))
        open()
        tap("Workshop server")
        see("password of the account must be changed")
        shoot("expired")
        type(R.string.new_password, "short")
        tap(R.string.change_password)
        see("because it is too short")
        type(R.string.new_password, "Second-Pass-456")
        tap(R.string.change_password)
        see(R.string.system_databases)
        assertEquals("Second-Pass-456", app.vault.open(app.store.saved.value.servers.single().secret!!))
        app.links.getValue("f").close()
        admin.run(gone)
        Unit
    }

    @Test fun connectsAndBrowses() {
        workshop().close()
        open()
        shoot("home-empty")
        tap(R.string.add_server)
        tap(R.string.save)
        see(R.string.error_address)
        see(R.string.error_user)
        type(R.string.server, "${login.host},${login.port}")
        type(R.string.user, login.user)
        type(R.string.password, "wrong")
        type(R.string.name, "Workshop server")
        shoot("server-form")
        tap(R.string.save_and_connect)
        // The certificate of the test server is for "localhost", and the address is a number.
        see(R.string.unknown_certificate)
        shoot("certificate")
        assertEquals("", app.store.saved.value.servers.single().pin)
        tap(R.string.trust_and_connect)
        see("Login failed for user")
        shoot("sign-in")
        type(R.string.password, login.password)
        tap(R.string.connect)
        see(R.string.system_databases)
        // It trusts this certificate, not every one.
        assertTrue(app.store.saved.value.servers.single().let { !it.trust && it.pin.length == 95 })
        assertNotNull(app.links.values.single())
        assertEquals(login.password, app.vault.open(app.store.saved.value.servers.single().secret!!))
        shoot("server")
        tap(R.string.overview)
        see(R.string.edition)
        see(R.string.largest_databases)
        shoot("server-overview")
        tap(R.string.security)
        tap(R.string.logins)
        see("sa")
        back()
        tap(R.string.databases)

        tap("Workshop")
        see(R.string.procedures)
        shoot("database")
        tap(R.string.overview)
        see(R.string.slowest_queries)
        see("stock.RepairParts")
        shoot("database-overview")
        tap(R.string.objects)
        rule.onNode(hasSetTextAction()).performTextReplacement("repair")
        see("shop.OpenRepairs")
        see("shop.CloseRepair")
        shoot("search")
        tap("shop.CloseRepair")
        see("@ticket")
        until("the script") { fields().any { "There is no open repair" in it.text } }
        shoot("procedure")
        back()
        tap(R.string.clear)
        tap(R.string.tables)
        see("shop.Customers")
        shoot("tables")
        tap("shop.Repairs")
        see("KeepParts")
        see("IX_Repairs_bike")
        shoot("table")
        noProblem()
        tap(R.string.show_rows)
        see("ticket: 5000")
        assertEquals("Repairs 1", app.store.saved.value.drafts.single().title)
        shoot("rows")
        assertTrue(nav.stack.last() is Route.Open)
        repeat(5) { back() }
        assertEquals(1, nav.stack.size)
        see(R.string.open_queries)
        shoot("home")
        noProblem()
    }
}
