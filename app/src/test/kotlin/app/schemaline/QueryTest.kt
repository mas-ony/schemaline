package app.schemaline

import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import app.schemaline.data.Settings
import app.schemaline.data.Shape
import app.schemaline.data.Theme
import app.schemaline.ui.Marked
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowToast

/** Writing and running queries, and what is done with the results. */
@RunWith(RobolectricTestRunner::class)
class QueryTest : ScreenTest() {
    @Before fun live() {
        assumeTrue(hasServer)
        connected()
    }

    private fun copied() = rule.runOnUiThread { rule.activity.getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString() }

    @Test fun suggestsAndRuns() {
        val draft = draft("SELECT c.city, COUNT(*) AS repairs, SUM(r.total) AS income\nFROM shop.Repairs AS r\nJOIN shop.Bikes AS b ON b.bike_id = r.bike_id\nJOIN shop.Cust")
        val sql = app.tab(draft.id).sql
        nav.open(draft)
        open()
        rule.runOnUiThread { sql.goTo(3); sql.replace(sql.end, sql.end, "") }
        see("Customers")
        shoot("typing")
        tap("Customers")
        rule.runOnUiThread { sql.insert("AS c ON c.customer_id = b.customer_id\nGROUP BY c.ci") }
        see("city")
        tap("city")
        assertTrue(sql.text, sql.text.endsWith("JOIN shop.Customers AS c ON c.customer_id = b.customer_id\nGROUP BY c.city "))
        tap(R.string.run)
        see("city: Surabaya")
        see("4 rows")
        shoot("results")

        // Marking, and what the marked cells add up to.
        press("income: ${cell(draft.id, 0, 2)}")
        tap("income: ${cell(draft.id, 3, 2)}")
        see("4 cells · sum 276030000.0000 · average 69007500 · 4 different")
        shoot("marked")
        tap(R.string.copy_with_titles)
        assertEquals("income\n" + (0..3).joinToString("\n") { cell(draft.id, it, 2) }, copied())

        // A single cell, and its row.
        tap("city: Surabaya")
        see("nvarchar(60)")
        tap(R.string.copy)
        assertEquals("Surabaya", copied())

        tap(R.string.messages)
        see("Done in")
    }

    private fun cell(id: String, row: Int, column: Int) = app.tab(id).run!!.tables[0].get(row)[column]!!

    @Test fun findsTheLineOfAMistake() {
        val draft = draft("SELECT 1 AS one\nGO\nPRINT N'Hello'\nSELECT name\nFROM shop.Nowhere")
        nav.open(draft)
        open()
        tap(R.string.run)
        see("one: 1")
        tap(R.string.messages)
        see("Invalid object name 'shop.Nowhere'.")
        see("Line 4")
        shoot("messages")
        tap("Invalid object name 'shop.Nowhere'.")
        assertEquals("SELECT name", app.tab(draft.id).sql.selected)
        shoot("mistake")
    }

    /** What came before a mistake looks like everything. */
    @Test fun saysWhenAResultIsNotAll() {
        nav.open(draft("SELECT name FROM shop.Customers\nSELECT 1 / 0 AS mistake"))
        open()
        tap(R.string.run)
        see("name: Ayu Lestari")
        val warning = context.resources.getQuantityString(R.plurals.run_errors, 1, "1")
        see(warning)
        shoot("not-all")
        tap(warning)
        see("Divide by zero")
    }

    @Test fun saysOnceThatThereAreNoMistakes() {
        nav.open(draft("SELECT 1"))
        open()
        tap(R.string.more)
        tap(R.string.check)
        until("the answer") { ShadowToast.getTextOfLatestToast() == text(R.string.no_mistakes) }
        rule.runOnUiThread { nav.go(Route.Settings) }
        settle()
        back()
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test fun stopsWhatTakesTooLong() {
        // A server keeps small answers until its packet is full, unless it is told not to wait.
        nav.open(draft("RAISERROR('first', 0, 1) WITH NOWAIT\nWAITFOR DELAY '00:01'\nSELECT 2 AS never"))
        open()
        tap(R.string.run)
        tap(R.string.messages)
        see("first")
        see("Running for")
        tap(R.string.stop)
        see("Stopped after")
        see(R.string.run)
    }

    @Test fun sortsFiltersAndExports() {
        val draft = draft("SELECT name, price, in_stock, details FROM stock.Parts ORDER BY part_id")
        nav.open(draft)
        open()
        tap(R.string.run)
        see("name: Chain")
        // Titles are buttons with the menu of their column.
        tap("price")
        see(R.string.sort_down)
        see("490416.6667")
        shoot("column")
        tap(R.string.sort_down)
        until("the battery on top") { shown().first { it.startsWith("name: ") } == "name: Battery 48 V" }
        shoot("sorted")
        find("price: 145000.00").performTouchInput { swipeLeft() }
        tap("details: ${cell(draft.id, 0, 3)}")
        see("\"supplier\": \"Sinar Gir\"")
        shoot("cell")
        tap(R.string.copy)
        tap(R.string.save_or_share)
        see("The 12 rows that are shown")
        shoot("export")
        tap("Markdown")
        tap(R.string.copy)
        until("a copied table") { copied()?.startsWith("| name | price | in\\_stock") == true || copied()?.startsWith("| name | price | in_stock") == true }
        assertTrue(copied(), copied()!!.lines()[2].startsWith("| Battery 48 V | 4750000.00 |"))
    }

    /** More than the clipboard takes makes Android stop the app. */
    @Test fun refusesToCopyTooMuch() {
        val draft = draft("SELECT TOP (3000) object_id, REPLICATE('x', 500) AS filler FROM sys.all_columns")
        nav.open(draft)
        open()
        tap(R.string.run)
        until("all rows") { app.tab(draft.id).run?.going == false }
        val tab = app.tab(draft.id)
        for (label in listOf(R.string.copy_with_titles, R.string.save_or_share)) {
            if (label == R.string.copy_with_titles) rule.runOnUiThread { tab.grid(tab.run!!.tables[0]).marked = Marked(0, 0, 2999, 1) } else tap(label)
            ShadowToast.reset()
            tap(if (label == R.string.copy_with_titles) label else R.string.copy)
            until("a reason") { ShadowToast.getTextOfLatestToast() == text(R.string.too_long_to_copy) }
        }
        assertEquals(null, copied())
    }

    @Test fun drawsCharts() {
        val draft = draft("SELECT b.kind, COUNT(*) AS repairs, AVG(r.labour) / 1000 AS labour, AVG(r.parts) / 1000 AS parts\nFROM shop.Repairs AS r JOIN shop.Bikes AS b ON b.bike_id = r.bike_id\nGROUP BY b.kind ORDER BY repairs DESC")
        nav.open(draft)
        open()
        tap(R.string.run)
        see("kind: ")
        tap(R.string.chart)
        for ((shape, name) in listOf(Shape.ROWS to R.string.shape_rows, Shape.BARS to R.string.shape_bars, Shape.LINE to R.string.shape_line, Shape.PIE to R.string.shape_pie, Shape.RING to R.string.shape_ring, Shape.POINTS to R.string.shape_points, Shape.NUMBER to R.string.shape_number)) {
            tap(name)
            see(if (shape == Shape.NUMBER) text(R.string.first_row_only) else text(name) + " chart of ")
            shoot("chart-" + shape.name.lowercase())
        }
        noProblem()
    }
}

@RunWith(RobolectricTestRunner::class)
class MoreChartsTest : ScreenTest() {
    @Before fun live() {
        assumeTrue(hasServer)
        connected()
    }

    @Test fun severalSeriesInTheDark() {
        val draft = draft("SELECT DATEFROMPARTS(YEAR(opened_at), MONTH(opened_at), 1) AS month, SUM(labour) AS labour, SUM(parts) AS parts\nFROM shop.Repairs GROUP BY DATEFROMPARTS(YEAR(opened_at), MONTH(opened_at), 1) ORDER BY month")
        nav.open(draft)
        open(Settings(Theme.DARK))
        tap(R.string.run)
        see("month: 2025-01-01")
        shoot("results-dark")
        tap(R.string.chart)
        see("Over time chart of labour")
        tap("Values: labour")
        tap("parts")
        tap(R.string.done)
        see("Over time chart of labour, parts")
        shoot("chart-time-dark")
        for (name in listOf(R.string.shape_rows, R.string.shape_bars, R.string.shape_line)) {
            tap(name)
            see(text(name) + " chart of labour, parts")
            shoot("chart-two-${text(name).lowercase()}-dark")
        }
    }
}
