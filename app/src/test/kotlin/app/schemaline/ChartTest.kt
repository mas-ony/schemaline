package app.schemaline

import app.schemaline.data.Choice
import app.schemaline.data.Lines
import app.schemaline.data.Shape
import app.schemaline.data.chart
import app.schemaline.data.moments
import app.schemaline.data.seconds
import app.schemaline.data.steps
import app.schemaline.data.suggest
import app.schemaline.tds.Column
import app.schemaline.tds.Kind
import app.schemaline.ui.Paragraph.Sort
import app.schemaline.ui.paragraphs
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a chart is made of, before it is drawn, and how notes are taken apart. */
class ChartTest {
    private val name = Column("kind", "nvarchar(20)")
    private val number = Column("n", "int", Kind.NUMBER)
    private val day = Column("day", "date", Kind.DATE)
    private val flag = Column("open", "bit", Kind.NUMBER)

    private fun table(vararg columns: Column, rows: Int = 3, row: (Int) -> Array<String?> = { i -> Array(columns.size) { "$i" } }) = Lines(columns.toList(), List(rows, row))

    @Test fun guessesTheChart() {
        assertEquals(Choice(Shape.ROWS, 0, listOf(1)), table(name, number).suggest())
        assertEquals(Choice(Shape.TIME, 1, listOf(0)), table(number, day).suggest())
        assertEquals(Choice(Shape.NUMBER, null, listOf(1)), table(name, number, rows = 1).suggest())
        assertEquals(Choice(Shape.ROWS, 0, listOf(1)), table(number, number).suggest())
        assertEquals(Choice(Shape.ROWS, null, listOf(0)), table(number).suggest())
        // Yes and no are no amounts.
        assertNull(table(name, flag).suggest())
    }

    @Test fun foldsSmallParts() {
        val pie = table(name, number, rows = 12) { i -> arrayOf("part $i", if (i == 0) null else if (i == 11) "-5" else "$i") }.chart(Choice(Shape.PIE, 0, listOf(1)))
        assertEquals(listOf("part 4", "part 5", "part 6", "part 7", "part 8", "part 9", "part 10", ""), pie.names)
        assertEquals(listOf(4.0, 5.0, 6.0, 7.0, 8.0, 9.0, 10.0, 6.0), pie.series.single().values)
    }

    @Test fun readsRowsInTheirOrder() {
        val days = listOf("2026-03-01", null, "2026-01-01")
        val time = table(day, number) { i -> arrayOf(days[i], "$i") }.chart(Choice(Shape.TIME, 0, listOf(1)))
        assertEquals(listOf(2.0, 0.0), time.series.single().values)
        assertEquals(listOf(seconds("2026-01-01"), seconds("2026-03-01")), time.places)
        val many = table(name, number, rows = 301)
        assertTrue(many.chart(Choice(Shape.ROWS, 0, listOf(1))).more)
        assertEquals(listOf(5.0, 3.0), many.chart(Choice(Shape.ROWS, 0, listOf(1)), intArrayOf(5, 3)).series.single().values)
        assertFalse(many.chart(Choice(Shape.ROWS, 0, listOf(1)), intArrayOf(5, 3)).more)
        // The largest number of the server would leave no room for an axis.
        assertEquals(listOf(null, 1.0), table(name, number, rows = 2) { i -> arrayOf("", listOf("1.7976931348623157E308", "1")[i]) }.chart(Choice(Shape.BARS, 0, listOf(1))).series.single().values)
    }

    @Test fun putsRoundNumbersOnTheAxis() {
        assertEquals(listOf(0.0, 20.0, 40.0, 60.0, 80.0), steps(0.0, 70.0, 5))
        assertEquals(listOf(-5.0, 0.0, 5.0, 10.0, 15.0), steps(-3.0, 12.0, 4))
        assertEquals(2, steps(0.0, 0.0, 4).size)
        assertTrue(steps(5.0, 5.0, 4).let { it.first() <= 5 && it.last() >= 5 })
        for (large in listOf(1e-9, 0.3, 7e18, 9e299)) steps(-large, large, 6).let { assertTrue("$large: $it", it.size in 3..14 && it.first() <= -large * 0.999 && it.last() >= large * 0.999) }
    }

    @Test fun putsRoundMomentsOnTheAxis() {
        Locale.setDefault(Locale.US)
        fun axis(from: String, to: String, count: Int = 5) = moments(seconds(from)!!, seconds(to)!!, count).map { it.second }
        assertEquals(listOf("Jan 2025", "Jul 2025", "Jan 2026", "Jul 2026"), axis("2025-01-01", "2026-12-01"))
        assertEquals(listOf("09:00", "12:00", "15:00"), axis("2026-05-04 08:10:00", "2026-05-04 17:30:00"))
        assertEquals(listOf("5 May 00:00", "5 May 06:00", "5 May 12:00"), axis("2026-05-04 20:00:00", "2026-05-05 14:00:00"))
        assertEquals(listOf("2000", "2500", "3000", "3500", "4000"), axis("1753-01-01", "4000-01-01"))
        assertTrue(axis("0001-01-01", "9999-12-31 23:59:59.9999999", 9).size in 3..12)
        assertEquals(listOf("10:00:00"), axis("10:00:00", "10:00:00"))
    }

    @Test fun readsTimes() {
        assertEquals(86_400.0, seconds("1970-01-02")!!, 0.0)
        assertEquals(60.5, seconds("1970-01-01 00:01:00.5")!!, 0.0)
        assertEquals(1.0, seconds("1970-01-01 00:00:01 +07:00")!!, 0.0)
        assertEquals(30.0, seconds("00:00:30")!!, 0.0)
        assertEquals(30.5, seconds("00:00:30.5")!!, 0.0)
        for (text in listOf("", "soon", "2026-13-01", "2026-01-01 25:00:00")) assertNull(text, seconds(text))
    }

    @Test fun takesNotesApart() {
        val notes = paragraphs("# Stock *check* #\nTwo lines\nof text\n\n- one\n  - deeper\n3. three\n> said\n---\n```sql\nSELECT 1\n\n# no heading\n```\n**Open end\n```\nto the last line")
        assertEquals(listOf(Sort.HEADING, Sort.TEXT, Sort.ITEM, Sort.ITEM, Sort.ITEM, Sort.QUOTE, Sort.LINE, Sort.CODE, Sort.TEXT, Sort.CODE), notes.map { it.sort })
        assertEquals(listOf("Stock *check*", "Two lines\nof text", "•  one", "•  deeper", "3. three", "said", "", "SELECT 1\n\n# no heading", "**Open end", "to the last line"), notes.map { it.text })
        assertEquals(listOf(1, 0, 0, 1, 0), notes.take(5).map { it.level })
        assertEquals(emptyList<Any>(), paragraphs("\n \n"))
    }
}
