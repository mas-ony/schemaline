package app.schemaline

import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import app.schemaline.data.Action
import app.schemaline.data.Cell
import app.schemaline.data.Draft
import app.schemaline.data.Folder
import app.schemaline.data.Mode
import app.schemaline.data.Notebook
import app.schemaline.data.Output
import app.schemaline.data.Server
import app.schemaline.data.Settings
import app.schemaline.data.TableOutput
import app.schemaline.data.TextOutput
import app.schemaline.data.Theme
import app.schemaline.data.list
import app.schemaline.data.script
import app.schemaline.tds.Connection
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Changing rows, plans and notebooks. */
@RunWith(RobolectricTestRunner::class)
class WorkTest : ScreenTest() {
    private lateinit var link: app.schemaline.data.Link

    @Before fun live() {
        assumeTrue(hasServer)
        link = connected()
    }

    private fun one(sql: String) = runBlocking { link.ask("Workshop") { rows(sql).first().first() } }

    @Test fun editsRows() {
        val table = runBlocking { link.ask("Workshop") { list(Folder.TABLES).single { it.name == "Customers" } } }
        nav.go(Route.Rows(server.id, link, "Workshop", table))
        open()
        see("name: Ayu Lestari")
        shoot("edit-rows")
        tap("name: Ayu Lestari")
        see("nvarchar(80)")
        shoot("edit-row")
        val name = rule.onNode(hasText("Ayu Lestari") and hasSetTextAction())
        name.performTextReplacement("x")
        tap(R.string.save)
        // The table wants more than one letter, and the form stays open with the reason.
        see("CK_Customers_name")
        shoot("edit-refused")
        rule.onNode(hasText("x") and hasSetTextAction()).performTextReplacement("Ayu Kartika")
        tap(R.string.save)
        see("name: Ayu Kartika")
        assertEquals("Ayu Kartika", one("SELECT name FROM shop.Customers WHERE customer_id = 1"))

        tap(R.string.new_row)
        see(R.string.default_value)
        tap(R.string.save)
        see("NULL into column 'name'")
        rule.onNode(hasText("name") and hasSetTextAction()).performTextReplacement("Zahra Putri")
        rule.onNode(hasText("phone") and hasSetTextAction()).performTextReplacement("+62 800 0099")
        tap(R.string.save)
        until("a new row") { one("SELECT COUNT(*) FROM shop.Customers WHERE name = N'Zahra Putri' AND city = N'Bandung'") == "1" }

        // The other tests want the workshop as it was.
        see("21 rows")
        rule.runOnUiThread { runBlocking { link.ask("Workshop") { rows("UPDATE shop.Customers SET name = N'Ayu Lestari' WHERE customer_id = 1") } } }
        rule.onNode(hasScrollToIndexAction()).performScrollToIndex(20)
        tap("name: Zahra Putri")
        see("Zahra Putri")
        tap(R.string.more)
        tap(R.string.delete_row)
        see(R.string.delete_row_hint)
        tap(R.string.cancel)
        assertEquals("21", one("SELECT COUNT(*) FROM shop.Customers"))
        tap(R.string.more)
        tap(R.string.delete_row)
        tap(R.string.delete)
        see("20 rows")
        assertEquals("20", one("SELECT COUNT(*) FROM shop.Customers"))
    }

    @Test fun asksBeforeChangesAreLost() {
        val table = runBlocking { link.ask("Workshop") { list(Folder.TABLES).single { it.name == "Customers" } } }
        nav.go(Route.Rows(server.id, link, "Workshop", table))
        open()
        tap("name: Bagus Pratama")
        rule.onNode(hasText("Bagus Pratama") and hasSetTextAction()).performTextReplacement("Somebody Else")
        back()
        see(R.string.leave_question)
        tap(R.string.cancel)
        see("Somebody Else")
        back()
        tap(R.string.discard)
        see("name: Bagus Pratama")
        assertEquals("Bagus Pratama", one("SELECT name FROM shop.Customers WHERE customer_id = 2"))
    }

    /** Rows lie in a file that has no name, and takes room as long as somebody has it open. */
    @Test fun letsGoOfTheRowsOfAPage() {
        fun files() = File("/proc/self/fd").listFiles().orEmpty().count { runCatching { Files.readSymbolicLink(it.toPath()).startsWith(app.results.path) }.getOrDefault(false) }
        nav.go(Route.Rows(server.id, link, "Workshop", runBlocking { link.ask("Workshop") { list(Folder.TABLES).single { it.name == "Customers" } } }))
        open()
        see("name: Ayu Lestari")
        assertEquals(1, files())
        back()
        assertEquals(0, files() + app.results.list()!!.size)
    }

    /** A list stays on the screen while somebody deletes what is in it. */
    @Test fun saysWhatIsGone() {
        val gone = workshop().use { admin ->
            admin.run("CREATE SEQUENCE shop.Gone1 START WITH 1\nGO\nCREATE TYPE shop.Gone2 FROM int\nGO\nCREATE TYPE shop.Gone3 AS TABLE (i int)\nGO\nCREATE USER Gone4 WITHOUT LOGIN\nGO\nCREATE PROCEDURE shop.Gone5 AS SELECT 1\nGO\nCREATE TABLE shop.Gone6 (i int)")
            listOf(Folder.SEQUENCES, Folder.TYPES, Folder.USERS, Folder.PROCEDURES, Folder.TABLES).flatMap { admin.list(it) }.filter { it.name.startsWith("Gone") }.onEach { admin.run(admin.script(it, Action.DROP)) }
        }
        assertEquals(6, gone.size)
        open()
        for (thing in gone) {
            rule.runOnUiThread { nav.go(Route.OfThing(server.id, link, "Workshop", thing)) }
            see(R.string.error_thing_gone)
            back()
        }
        rule.runOnUiThread { nav.go(Route.Rows(server.id, link, "Workshop", gone.last())) }
        see(R.string.error_thing_gone)
    }

    /** What was picked while a script ran counts more than the database in which the script ended. */
    @Test fun staysInTheDatabaseThatWasPicked() {
        val tab = app.tab(draft("").id)
        open()
        fun go(script: String, meanwhile: () -> Unit = {}) {
            rule.runOnUiThread { tab.start(link, Mode.RUN, script, 0) }
            meanwhile()
            until("the end of $script") { tab.run?.going == false }
            settle()
        }
        go("WAITFOR DELAY '00:00:01'") { app.store.change(tab.draft!!.copy(database = "tempdb")) }
        assertEquals("tempdb", tab.draft!!.database)
        go("USE Workshop")
        assertEquals("Workshop", tab.draft!!.database)
    }

    /** Only a server that knows the difference itself can have both. */
    @Test fun keepsTwinsApart() {
        assumeTrue(one("SELECT DB_ID('MASTER')") == null)
        Connection.open(login).use { it.run("DROP DATABASE IF EXISTS Twin, twin\nGO\nCREATE DATABASE Twin\nGO\nCREATE DATABASE Other\nGO\nALTER DATABASE Other MODIFY NAME = twin") }
        val tab = app.tab(draft("").id)
        open()
        for (database in listOf("Twin", "twin")) {
            app.store.change(tab.draft!!.copy(database = database))
            rule.runOnUiThread { tab.start(link, Mode.RUN, "SELECT DB_NAME()", 0) }
            until("the end") { tab.run?.going == false }
            assertEquals(database, tab.run!!.tables.single().get(0)[0])
            assertEquals(database, runBlocking { link.ask(database) { rows("SELECT DB_NAME()") } }[0][0])
        }
    }

    @Test fun learnsWhatAScriptMakes() {
        val fresh = "USE master\nGO\nDROP DATABASE IF EXISTS Fresh"
        workshop().use { it.run(fresh) }
        val draft = draft("DROP TABLE IF EXISTS dbo.Fresh; CREATE TABLE dbo.Fresh (i int)")
        val tab = app.tab(draft.id)
        nav.open(draft)
        open()
        until("the names") { tab.names != null }
        tap("Workshop server · Workshop")
        see("tempdb")
        tap("Workshop")
        tap(R.string.run)
        until("the new table") { tab.names!!.things.any { it.name == "Fresh" } }
        workshop().use { it.run("DROP TABLE dbo.Fresh; CREATE DATABASE Fresh") }
        tap("Workshop server · Workshop")
        see("Fresh")
        workshop().use { it.run(fresh) }
        Unit
    }

    /** Programs that are for sale have procedures of thousands of lines. */
    @Test fun showsLongProcedures() {
        val thing = workshop().use {
            // With so many parameters above its script, the page is longer than the screen.
            it.run("CREATE OR ALTER PROCEDURE shop.Long @a int = 1, @b int = 1, @c int = 1, @d int = 1 AS\nBEGIN\n" + "    UPDATE shop.Customers SET city = N'Bandung' WHERE customer_id = 1; -- a step\n".repeat(5_000) + "END")
            it.list(Folder.PROCEDURES).single { p -> p.name == "Long" }
        }
        open()
        val start = System.nanoTime()
        rule.runOnUiThread { nav.go(Route.OfThing(server.id, link, "Workshop", thing)) }
        until("the script") { fields().any { it.text.endsWith("a step\nEND") } }
        assertTrue("${(System.nanoTime() - start) / 1_000_000} ms", System.nanoTime() - start < 10_000_000_000)
        // A finger on it moves the script and not the page.
        val field = fields().single()
        fun top() = IntArray(2).also(field::getLocationInWindow)[1]
        val before = top()
        rule.onRoot().performTouchInput { swipe(Offset(centerX, height * 0.95f), Offset(centerX, height * 0.75f)) }
        settle()
        assertTrue(field.scrollY > 0)
        assertEquals(before, top())
        workshop().use { it.run("DROP PROCEDURE shop.Long") }
        Unit
    }

    @Test fun showsPlans() {
        val draft = draft("SELECT c.name, COUNT(*) AS repairs, SUM(r.total) AS total\nFROM shop.Customers AS c\nJOIN shop.Bikes AS b ON b.customer_id = c.customer_id\nJOIN shop.Repairs AS r ON r.bike_id = b.bike_id\nWHERE r.opened_at >= '2026-01-01'\nGROUP BY c.name ORDER BY total DESC")
        nav.open(draft)
        open()
        tap(R.string.more)
        shoot("query-menu")
        tap(R.string.run_with_plan)
        tap(R.string.run)
        see("name: ")
        tap(R.string.plan)
        see("of the cost")
        shoot("plan")
        tap(R.string.show_steps)
        see("Clustered Index Scan")
        shoot("plan-steps")
        tap("Clustered Index Scan")
        see(R.string.plan_rows_read)
        shoot("plan-step")
        noProblem()
    }

    @Test fun runsNotebooks() {
        val cells = listOf(
            Cell(false, "# Stock check\nWhat has to be **ordered** this week. See [the rules](https://example.com/rules).\n\n- parts below `reorder_at`\n- parts that no repair used"),
            Cell(true, "SELECT name, in_stock, price\nFROM stock.Parts\nWHERE in_stock < 20\nORDER BY in_stock"),
            Cell(true, "PRINT 'Counting'\nSELECT COUNT(*) AS open_repairs FROM shop.OpenRepairs"),
            Cell(true, "SELECT 1 / 0 AS mistake"),
            Cell(true, "SELECT 'not reached' AS last"),
        )
        val draft = draft(Notebook(cells).write(), "Stock check.ipynb", notebook = true)
        nav.open(draft)
        open()
        see("Stock check")
        tap(R.string.run_all)
        see("in_stock: ")
        shoot("notebook")
        until("the end of the run") { !app.tab(draft.id).pad.busy && app.tab(draft.id).pad.blocks[3].outputs.isNotEmpty() }
        val blocks = app.tab(draft.id).pad.blocks
        // The run ends at the mistake: the last cell has not been touched.
        assertEquals(listOf(0, 1, 2, 2, 0), blocks.map { it.outputs.size })
        assertEquals("Counting", (blocks[2].outputs[1] as TextOutput).text)
        assertTrue(Notebook.read(app.tab(draft.id).written()).cells[1].outputs.any { it is TableOutput && it.table.size == 5 })
        noProblem()
    }

    /** A notebook keeps only so much that it can be opened again, and says what it has left out. */
    @Test fun limitsWhatANotebookKeeps() {
        val wide = "SELECT TOP (600) REPLICATE(CONVERT(varchar(max), 'x'), 20000) AS filler FROM sys.all_columns"
        val tab = app.tab(draft(Notebook(listOf(Cell(true, "SELECT TOP (1500) object_id FROM sys.all_columns"), Cell(true, wide), Cell(true, wide))).write(), "a.ipynb", notebook = true).id)
        open()
        app.scope.launch { tab.pad.run(tab, link, tab.pad.blocks.toList()) }
        until("the end") { !tab.pad.busy && tab.pad.blocks[2].outputs.isNotEmpty() }
        val outputs = tab.pad.blocks.map { it.outputs }
        assertEquals("Only the first 1000 rows are kept. Left out: 500", (outputs[0][1] as? TextOutput)?.text)
        val kept = outputs.drop(1).map { (it[0] as TableOutput).table.size }
        assertTrue("$kept", kept[0] in 10..599 && kept[1] in 1..kept[0])
        assertTrue(tab.written().length < 8_500_000)
    }

    /** What was closed while it still connected must not run behind the back of the user. */
    @Test fun runsNothingThatWasClosed() = workshop().use { admin ->
        admin.run("DROP TABLE IF EXISTS dbo.Late; CREATE TABLE dbo.Late (i int)")
        fun count(sql: String) = admin.rows("SELECT COUNT(*) FROM $sql")[0][0]
        val sessions = "sys.dm_exec_sessions WHERE program_name = 'Schemaline'"
        val before = count(sessions)
        open()
        // The last one also ends the connection of the server itself.
        for ((left, end) in listOf<Pair<Int, (Draft) -> Unit>>(0 to { app.close(it) }, 0 to { app.tab(it.id).stop() }, 1 to { app.disconnect(server.id) })) {
            val draft = draft("")
            val tab = app.tab(draft.id)
            rule.runOnUiThread { tab.start(link, Mode.RUN, "INSERT dbo.Late VALUES (1)", 0); end(draft) }
            until("the end") { tab.run?.going == false }
            assertEquals(listOf("0", 0), listOf(count("dbo.Late"), tab.run!!.errors))
            until("no connection that nobody ends") { count(sessions) == "${before!!.toInt() - left}" }
        }
        admin.run("DROP TABLE dbo.Late")
        Unit
    }

    @Test fun endsWithItsNotebook() {
        val draft = draft(Notebook(listOf(Cell(true, "SELECT 1 AS a\nRAISERROR('now', 0, 1) WITH NOWAIT\nWAITFOR DELAY '00:00:20'"), Cell(true, "SELECT 2 AS b"))).write(), "a.ipynb", notebook = true)
        val tab = app.tab(draft.id)
        open()
        val job = app.scope.launch { tab.pad.run(tab, link, tab.pad.blocks.toList()) }
        until("the first result") { tab.run?.tables?.singleOrNull()?.size == 1 }
        app.close(draft)
        until("the end") { job.isCompleted }
        assertFalse("it failed", job.isCancelled)
        assertEquals(emptyList<Output>(), tab.pad.blocks[1].outputs)
    }

    /** Every way to end a connection asks first when a transaction is open on it. */
    @Test fun asksBeforeATransactionIsUndone() {
        val draft = draft("BEGIN TRAN\nUPDATE shop.Customers SET name = N'Nobody' WHERE customer_id = 3")
        val tab = app.tab(draft.id)
        open()
        rule.runOnUiThread { tab.start(link, Mode.RUN, tab.sql.text, 0) }
        until("an open transaction") { tab.run?.going == false && tab.unfinished }
        fun refuse() {
            see(R.string.disconnect_question)
            tap(R.string.cancel)
            assertTrue(tab.unfinished && app.links[server.id] === link)
        }
        tap(R.string.more)
        tap(R.string.disconnect)
        refuse()
        // A new address needs a new connection, a new name does not.
        tap(R.string.more)
        tap(R.string.edit)
        type(R.string.server, "localhost,${login.port}")
        tap(R.string.save)
        refuse()
        type(R.string.server, server.address)
        type(R.string.name, "Renamed")
        tap(R.string.save)
        see("Renamed")
        assertTrue(tab.unfinished && app.links[server.id] === link)
        nav.open(draft)
        settle()
        tap("Renamed · Workshop")
        tap(R.string.other_server)
        tap("Renamed")
        refuse()
        repeat(2) { back() }
        tap(R.string.more)
        tap(R.string.disconnect)
        tap(R.string.disconnect)
        assertFalse(tab.unfinished || server.id in app.links)
        workshop().use { assertNotEquals("Nobody", it.rows("SELECT name FROM shop.Customers WHERE customer_id = 3")[0][0]) }
    }

    @Test fun changesSettings() {
        nav.go(Route.Settings)
        open(Settings(Theme.LIGHT))
        shoot("settings")
        tap(R.string.theme)
        tap(R.string.theme_dark)
        assertEquals(Theme.DARK, app.store.saved.value.settings.theme)
        tap(R.string.licences)
        see("ISC License")
        shoot("licences-dark")
    }
}

/** A tablet shows the servers beside the page, and the script beside its results. */
@RunWith(RobolectricTestRunner::class)
class TabletTest : ScreenTest(TABLET) {
    /** Turning a tablet or splitting its screen changes the layout. What was typed must survive that. */
    @Test fun keepsAFormInAnotherLayout() {
        var width by mutableStateOf(1280.dp)
        nav.go(Route.Form(Server("")))
        rule.setContent { Box(Modifier.width(width)) { Root(app, nav) } }
        type(R.string.user, "ayu")
        see(R.string.first_server)
        width = 600.dp
        until("one column") { text(R.string.first_server) !in shown() }
        see("ayu")
        width = 1280.dp
        see(R.string.first_server)
        see("ayu")
    }

    @Test fun showsMoreAtOnce() {
        assumeTrue(hasServer)
        connected()
        val draft = draft("-- What the workshop earned, city by city\nSELECT c.city, COUNT(*) AS repairs, SUM(r.total) AS income\nFROM shop.Repairs AS r\nJOIN shop.Bikes AS b ON b.bike_id = r.bike_id\nJOIN shop.Customers AS c ON c.customer_id = b.customer_id\nGROUP BY c.city\nORDER BY income DESC;", "Income by city")
        nav.open(draft)
        open()
        tap(R.string.run)
        see("city: Bandung")
        see("Connected as")
        shoot("tablet")
        tap(R.string.chart)
        see("Bars chart of repairs")
        shoot("tablet-chart")
        tap("Workshop server")
        see("16.0 MB")
        shoot("tablet-server")
        noProblem()
    }
}
