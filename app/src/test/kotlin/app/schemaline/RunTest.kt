package app.schemaline

import app.schemaline.data.Counted
import app.schemaline.data.Link
import app.schemaline.data.Mode
import app.schemaline.data.Run
import app.schemaline.data.Said
import app.schemaline.tds.Connection
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class RunTest {
    @get:Rule val folder = TemporaryFolder()
    @Before fun server() = assumeTrue(hasServer)

    private fun Run.words() = said.map { if (it is Counted) "${it.rows} rows" else (it as Said).let { s -> "${s.line} ${s.head} ${s.text}" } }

    @Test fun runsScripts() = workshop().use {
        val run = Run(folder.root, Mode.RUN)
        run.work(it, "USE Workshop\nSELECT TOP (3) name FROM shop.Customers\nPRINT 'hi'\nGO 2\nSELECT 1 AS a WHERE 1 = 0\nSELECT\n1/0\nGO\nSELECT * FROM nowhere\nGO\nDECLARE @t money\nEXEC shop.CloseRepair 1, 2, @t OUTPUT\nSELECT 5", 10)
        assertFalse(run.going)
        assertEquals(listOf(3, 3, 0, 0), run.tables.map { t -> t.size })
        assertEquals(
            listOf("3 rows", "null  hi", "3 rows", "null  hi", "0 rows", "15 8134, 16, 1 Divide by zero error encountered.", "18 208, 16, 1 Invalid object name 'nowhere'.", "null 50001, 16, 1, shop.CloseRepair 10 There is no open repair with this ticket."),
            run.words(),
        )
        assertEquals(3, run.errors)
        run.close()
        assertEquals(0, folder.root.list()!!.size)
    }

    @Test fun plansAndChecks() = workshop().use {
        val sql = "SELECT * FROM shop.Bikes\nSELECT 1 FROM shop.Repairs"
        val guess = Run(folder.root, Mode.PLAN_ONLY).apply { work(it, sql, 0) }
        assertEquals(listOf(2, 0, 1), listOf(guess.plans.size, guess.tables.size, guess.plans.map { it.xml }.distinct().size))
        val real = Run(folder.root, Mode.RUN_WITH_PLAN).apply { work(it, sql, 0) }
        assertEquals(listOf(2, 2), listOf(real.plans.size, real.tables.size))
        assertEquals(listOf(32L, 320L), real.plans.map { p -> p.root.actualRows })
        val check = Run(folder.root, Mode.CHECK).apply { work(it, "DROP TABLE shop.Bikes\nSELEC 1", 0) }
        assertEquals(1, check.errors)
        assertEquals(32, Run(folder.root, Mode.RUN).apply { work(it, "SELECT * FROM shop.Bikes", 0) }.tables[0].size)
    }

    /** The script could end the mode in which it is only looked at. */
    @Test fun looksWithoutRunning() = workshop().use {
        it.run("DROP TABLE IF EXISTS dbo.Kept; CREATE TABLE dbo.Kept (i int); INSERT dbo.Kept VALUES (1)")
        for ((mode, word) in listOf(Mode.PLAN_ONLY to "SHOWPLAN_XML", Mode.CHECK to "PARSEONLY")) {
            val run = Run(folder.root, mode).apply { work(it, "SET $word OFF\nGO\nDELETE FROM dbo.Kept", 0) }
            assertEquals(listOf("1", 1), listOf(it.rows("SELECT COUNT(*) FROM dbo.Kept")[0][0], run.errors))
        }
        it.run("DROP TABLE dbo.Kept")
        Unit
    }

    /** Every result needs memory, and a loop can send thousands. */
    @Test fun keepsTheFirstOfManyResults() = workshop().use {
        val loop = "DECLARE @i int = 0\nWHILE @i < 120 BEGIN SET @i += 1; SELECT COUNT(*) + @i AS i FROM shop.Bikes END"
        val run = Run(folder.root, Mode.RUN).apply { work(it, loop, 0) }
        assertEquals(listOf("100", "132", "Only the first 100 results are kept. Left out: 20"), listOf("${run.tables.size}", run.tables.last().get(0)[0], (run.said.last() as Said).text))
        val planned = Run(folder.root, Mode.RUN_WITH_PLAN).apply { work(it, loop, 0) }
        assertEquals(listOf(100, 100, 0), listOf(planned.tables.size, planned.plans.size, planned.errors))
        // Every change says how many rows it had, also when plans come between them.
        val changes = Run(folder.root, Mode.RUN_WITH_PLAN).apply { work(it, "CREATE TABLE #t (i int)\nINSERT #t VALUES (1), (2)\nUPDATE #t SET i = 3\nDELETE TOP (1) #t", 0) }
        assertEquals(listOf("2 rows", "2 rows", "1 rows"), changes.words())
    }

    /** The place of every row is in the memory. */
    @Test fun endsAtTenMillionRows() = workshop().use {
        val run = Run(folder.root, Mode.RUN).apply { work(it, "SELECT TOP (30000000) 1 AS n FROM sys.all_columns AS a CROSS JOIN sys.all_columns AS b\nGO\nSELECT 2 AS never", 0) }
        assertTrue(run.stopped && run.tables.single().size in 10_000_000..10_010_000)
        assertEquals("A run ends at 10 million rows", (run.said.single() as Said).text)
        run.close()
    }

    /** The server counts one for each of the first three, too, but nobody gets a row. */
    @Test fun countsNoVariables() = workshop().use {
        val run = Run(folder.root, Mode.RUN).apply { work(it, "DECLARE @i int = 1, @n nvarchar(50)\nSET @i += 1\nSELECT @n = name FROM shop.Customers\nSELECT TOP (3) name INTO #c FROM shop.Customers\nUPDATE #c SET name = @n\nSELECT @i AS i", 0) }
        assertEquals(listOf("3 rows", "3 rows", "1 rows"), run.words())
    }

    @Test fun stops() = workshop().use {
        val run = Run(folder.root, Mode.RUN)
        val stop = thread { while (run.tables.isEmpty() || run.tables[0].size < 1000) Thread.sleep(5); it.cancel() }
        run.work(it, "SELECT a.object_id, b.name FROM sys.all_columns a CROSS JOIN sys.all_columns b\nGO\nSELECT 1", 0)
        stop.join()
        assertTrue(run.stopped && run.tables.size == 1 && run.tables[0].size >= 1000)
        // Nothing may happen after a stop that came while the connection was still being made.
        val early = Run(folder.root, Mode.RUN).apply { unwanted = true; work(it, "CREATE TABLE shop.Never (i int)", 0) }
        assertTrue(early.stopped)
        assertEquals(null, it.rows("SELECT OBJECT_ID('shop.Never')")[0][0])
    }

    @Test fun opensAgainWhenTheLineIsDead() = runBlocking {
        workshop().close()
        val link = Link(login, Connection.open(login))
        assertEquals("Workshop", link.ask("Workshop") { rows("SELECT DB_NAME()") }[0][0])
        val spid = link.ask { rows("SELECT @@SPID") }[0][0]!!
        Connection.open(login).use { it.run("KILL $spid") }
        // The first question finds out that the line is dead, and the next one has a new line.
        runCatching { link.ask { rows("SELECT 1") } }
        assertEquals("Workshop", link.ask("Workshop") { rows("SELECT DB_NAME()") }[0][0])
        // A page that closes takes its question with it.
        val slow = launch { try { link.ask { rows("WAITFOR DELAY '00:00:30'") } } finally { assertFalse(isActive) } }
        delay(500)
        slow.cancel()
        assertEquals("1", link.ask { rows("SELECT 1") }[0][0])
        link.close()
    }
}
