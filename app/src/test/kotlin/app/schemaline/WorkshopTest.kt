package app.schemaline

import app.schemaline.data.Action
import app.schemaline.data.Folder
import app.schemaline.data.Thing
import app.schemaline.data.about
import app.schemaline.data.actions
import app.schemaline.data.columns
import app.schemaline.data.constraints
import app.schemaline.data.databases
import app.schemaline.data.indexes
import app.schemaline.data.insert
import app.schemaline.data.keys
import app.schemaline.data.largest
import app.schemaline.data.list
import app.schemaline.data.parameters
import app.schemaline.data.script
import app.schemaline.data.search
import app.schemaline.data.sheet
import app.schemaline.data.slowest
import app.schemaline.data.statistics
import app.schemaline.data.triggers
import app.schemaline.sql.PLAN_COLUMN
import app.schemaline.sql.batches
import app.schemaline.sql.plans
import app.schemaline.tds.Connection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Runs a script with its GOs and wants no error. */
fun Connection.run(script: String) = Heard().also { heard ->
    for (batch in batches(script)) {
        execute(batch.text, heard)
        heard.messages.find { it.error }?.let { throw AssertionError("${it.text}\n${batch.text}") }
    }
}

private val built = HashSet<String>()

/** The made-up workshop, on the test server. */
fun workshop(): Connection = Connection.open(login).also {
    if (built.add("Workshop")) it.run(LiveTest::class.java.getResource("/workshop.sql")!!.readText())
    it.run("USE Workshop")
}

@RunWith(RobolectricTestRunner::class)
class WorkshopTest {
    @Before fun server() = assumeTrue(hasServer)

    private fun Connection.find(folder: Folder, label: String) = list(folder).single { it.label == label }

    @Test fun listsEveryFolder() = workshop().use {
        for (folder in Folder.entries) it.list(folder)
        assertEquals(listOf("dbo.odd ] name 3", "shop.Bikes 32", "shop.Customers 20", "shop.Repairs 320", "stock.Parts 12"), it.list(Folder.TABLES).map { t -> "${t.label} ${t.note}" }.dropLast(1))
        assertEquals(listOf("shop.RepairsOf table-valued", "shop.Vat scalar"), it.list(Folder.FUNCTIONS).map { t -> "${t.label} ${t.note}" })
        assertEquals(listOf("shop.Phone varchar", "stock.PartList table"), it.list(Folder.TYPES).map { t -> "${t.label} ${t.note}" })
        assertEquals("counter", it.list(Folder.ROLES).first { r -> r.name != "public" }.name)
        assertTrue(it.list(Folder.SYSTEM_VIEWS).size > 300)
        // Databases with other collations, one of which knows the difference between Name and name.
        for (collation in listOf("Turkish_100_CS_AS", "Japanese_XJIS_140_BIN2")) {
            it.run("USE master\nGO\nDROP DATABASE IF EXISTS Odd\nGO\nCREATE DATABASE Odd COLLATE $collation\nGO\nUSE Odd\nGO\nCREATE TABLE T (i int PRIMARY KEY, x nvarchar(5) DEFAULT N'I')\nGO\nCREATE USER u WITHOUT LOGIN")
            for (folder in Folder.entries) it.list(folder)
            val table = it.find(Folder.TABLES, "dbo.T")
            assertEquals(4, it.columns(table.id).size + it.keys(table.id).size + it.indexes(table.id).size)
            it.script(table, Action.CREATE)
            assertEquals(listOf("dbo.T"), it.search("t", null).map { t -> t.label })
            it.constraints(table.id)
        }
        it.run("USE msdb")
        for (folder in Folder.entries) it.list(folder)
        it.run("USE master\nGO\nDROP DATABASE Odd")
        for (folder in Folder.SERVER.flatMap { (_, folders) -> folders }) it.list(folder)
        // A procedure without a script is not a procedure that is gone.
        it.run("IF OBJECT_ID('xp_workshop') IS NOT NULL EXEC sp_dropextendedproc 'xp_workshop'\nGO\nEXEC sp_addextendedproc 'xp_workshop', 'none.dll'")
        val without = it.script(it.find(Folder.PROCEDURES, "dbo.xp_workshop"), Action.CREATE)
        it.run("EXEC sp_dropextendedproc 'xp_workshop'")
        assertTrue(without, without.startsWith("-- dbo.xp_workshop is encrypted"))
        assertTrue(it.list(Folder.LOGINS).any { l -> l.name == "sa" })
    }

    @Test fun describesTables() = workshop().use {
        val repairs = it.find(Folder.TABLES, "shop.Repairs").id
        val columns = it.columns(repairs)
        assertEquals(listOf("repair_id int, not null PI", "ticket int, not null ", "bike_id int, not null F"), columns.take(3).map { c -> "${c.name} ${c.note} ${c.mark}" })
        assertEquals("total money, null C", columns.single { c -> c.name == "total" }.let { c -> "${c.name} ${c.note} ${c.mark}" })
        assertEquals("[shop].[Phone], not null", it.columns(it.find(Folder.TABLES, "shop.Customers").id).single { c -> c.name == "phone" }.note)
        assertEquals(listOf("primary key: repair_id", "foreign key: bike_id → shop.Bikes"), it.keys(repairs).map { k -> k.note })
        assertEquals(listOf("unique clustered: repair_id", "nonclustered: bike_id, opened_at desc + labour, parts", "unique nonclustered: ticket where ([ticket]>(0))"), it.indexes(repairs).map { i -> i.note })
        assertEquals(listOf("shop.KeepParts"), it.triggers(repairs).map { t -> t.label })
        assertEquals("default of ticket: (NEXT VALUE FOR [shop].[TicketNumber])", it.constraints(repairs).last().note)
        assertTrue(it.statistics(repairs).any { s -> s.name == "IX_Repairs_bike" })
        assertEquals(listOf("@ticket int ", "@labour money ", "@total money output"), it.parameters(it.find(Folder.PROCEDURES, "shop.CloseRepair").id).map { p -> "${p.name} ${p.note} ${p.mark}" })
    }

    @Test fun tellsAboutServerAndDatabases() = workshop().use {
        assertEquals(listOf(R.string.computer, R.string.edition, R.string.version, R.string.operating_system, R.string.collation), it.about().map { fact -> fact.first })
        val workshop = it.databases().single { d -> d.name == "Workshop" }
        assertTrue(workshop.online && !workshop.system && workshop.megabytes!! > 1 && workshop.owner == "sa")
        it.run("BACKUP DATABASE Workshop TO DISK = 'NUL'")
        assertTrue(it.databases().single { d -> d.name == "Workshop" }.backupAge!! in 0..1)
        assertEquals("", it.databases().single { d -> d.name == "tempdb" }.backup)
        assertEquals("shop.Repairs", it.largest()[0].first)
        it.run("SELECT COUNT(*) FROM shop.Repairs AS a CROSS JOIN shop.Repairs AS b WHERE a.total > b.total\nEXEC sys.sp_query_store_flush_db")
        assertTrue(it.slowest().size == 5)
        assertEquals(listOf("shop.Bikes", "shop.OpenRepairs"), it.search("p.[B]ikes".replace("[B]", "B"), null).map { t -> t.label } + it.search("open", Folder.VIEWS).map { t -> t.label })
        assertEquals(listOf("dbo.odd ] name"), it.search("odd ]", null).map { t -> t.label })
        assertEquals(emptyList<Thing>(), it.search("%", null))
    }

    /** "Never" would be a false alarm when the server only does not tell. */
    @Test fun knowsNoBackupsWhenItMayNotLook() = workshop().use {
        val gone = "USE master\nGO\nIF SUSER_ID(N'nosy') IS NOT NULL DROP LOGIN nosy"
        it.run("$gone\nGO\nCREATE LOGIN nosy WITH PASSWORD = N'Nosy-Pass-123', CHECK_POLICY = OFF\nGO\nUSE msdb\nGO\nDENY SELECT ON dbo.backupset TO guest\nGO\nEXECUTE AS LOGIN = 'nosy'")
        val all = it.databases()
        it.run("REVERT\nGO\nREVOKE SELECT ON dbo.backupset TO guest\nGO\n$gone")
        assertTrue(all.size > 1 && all.all { d -> d.backup == null && d.logBackup == null })
    }

    /** Scripts everything, makes it again in an empty database, and scripts that one, too. */
    @Test fun scriptsMakeTheSameAgain() = workshop().use {
        val order = listOf(Folder.SCHEMAS, Folder.TYPES, Folder.SEQUENCES, Folder.TABLES, Folder.FUNCTIONS, Folder.VIEWS, Folder.PROCEDURES, Folder.TRIGGERS, Folder.SYNONYMS, Folder.USERS, Folder.ROLES)
        fun scripts() = order.flatMap { folder ->
            it.list(folder).filter { t -> Action.CREATE in t.actions() && t.note != "fixed" && t.name !in setOf("public", "dbo", "guest", "sys", "INFORMATION_SCHEMA") && !t.name.startsWith("db_") }
                .sortedBy { t -> listOf("Customers", "Bikes", "Repairs", "Parts").indexOf(t.name).let { n -> if (n < 0) 9 else n } }
        }.associate { t -> t.label to it.script(t, Action.CREATE) }
        val first = scripts()
        assertEquals(19, first.size)
        it.run("USE master\nGO\nDROP DATABASE IF EXISTS WorkshopCopy\nGO\nCREATE DATABASE WorkshopCopy\nGO\nUSE WorkshopCopy")
        for (script in first.values) it.run(script)
        for ((name, script) in scripts()) assertEquals(first[name], script)
        // The other scripts, on the copy.
        fun on(folder: Folder, label: String, action: Action) = it.script(it.find(folder, label), action)
        val close = on(Folder.PROCEDURES, "shop.CloseRepair", Action.EXECUTE)
        assertEquals("DECLARE @total money;\n\nEXECUTE [shop].[CloseRepair]\n    @ticket = <int>,\n    @labour = <money>,\n    @total = @total OUTPUT;\n\nSELECT @total AS [total];\n", close)
        assertEquals("SELECT [shop].[Vat](<amount money>, <rate decimal(4, 2)>) AS result;\n", on(Folder.FUNCTIONS, "shop.Vat", Action.EXECUTE))
        assertEquals("SELECT *\nFROM [shop].[RepairsOf](<customer_id int>);\n", on(Folder.FUNCTIONS, "shop.RepairsOf", Action.EXECUTE))
        it.run(on(Folder.TABLES, "dbo.odd ] name", Action.SELECT))
        val alter = on(Folder.PROCEDURES, "shop.CloseRepair", Action.ALTER)
        assertTrue(alter, alter.startsWith("-- Closes a repair and gives back what it costs.\nALTER PROCEDURE shop.CloseRepair"))
        it.run(alter)
        for ((folder, label) in listOf(Folder.TRIGGERS to "NoTableDrops", Folder.VIEWS to "shop.OpenRepairs", Folder.FUNCTIONS to "shop.RepairsOf", Folder.TABLES to "stock.RepairParts", Folder.SYNONYMS to "dbo.Tickets", Folder.TYPES to "stock.PartList")) it.run(on(folder, label, Action.DROP))
        it.run("USE master\nGO\nDROP DATABASE WorkshopCopy")
        Unit
    }

    /** The server keeps the old name in the script, and by now another procedure can have it. */
    @Test fun scriptsHaveTheNameOfToday() = workshop().use {
        it.run("DROP PROCEDURE IF EXISTS shop.Report, shop.ReportOld\nGO\nCREATE PROCEDURE shop . [Report] AS SELECT 'old'\nGO\nEXEC sp_rename 'shop.Report', 'ReportOld'\nGO\nCREATE PROC shop.Report AS SELECT 'new'")
        val old = it.script(it.find(Folder.PROCEDURES, "shop.ReportOld"), Action.ALTER)
        assertEquals("ALTER PROCEDURE [shop].[ReportOld] AS SELECT 'old'", old.trim())
        it.run(old)
        assertEquals("new", it.rows("EXEC shop.Report")[0][0])
        // What has its own name stays as its author wrote it.
        assertEquals("CREATE PROC shop.Report AS SELECT 'new'", it.script(it.find(Folder.PROCEDURES, "shop.Report"), Action.CREATE).trim())
        it.run("DROP PROCEDURE shop.Report, shop.ReportOld")
        Unit
    }

    /** The server adds columns of its own to tables that are split into parts, and to those of a graph. */
    @Test fun leavesOutWhatTheServerAdds() = workshop().use {
        it.run(
            """
            USE master
            GO
            DROP DATABASE IF EXISTS Odd
            GO
            CREATE DATABASE Odd
            GO
            USE Odd
            GO
            CREATE PARTITION FUNCTION years (date) AS RANGE RIGHT FOR VALUES ('2026-01-01')
            GO
            CREATE PARTITION SCHEME years AS PARTITION years ALL TO ([PRIMARY])
            GO
            CREATE TABLE dbo.Sales (day date, amount money) ON years (day)
            CREATE INDEX IX_Sales ON dbo.Sales (amount)
            CREATE TABLE dbo.Person (id int PRIMARY KEY, name nvarchar(50)) AS NODE
            CREATE APPLICATION ROLE till WITH PASSWORD = N'Zq7#vLm2!pRt'
            """.trimIndent(),
        )
        val sales = it.find(Folder.TABLES, "dbo.Sales")
        assertEquals(listOf("nonclustered: amount"), it.indexes(sales.id).map { i -> i.note })
        assertTrue(it.script(sales, Action.CREATE), "ON [dbo].[Sales] ([amount]);" in it.script(sales, Action.CREATE))
        val person = it.find(Folder.TABLES, "dbo.Person")
        val sheet = it.sheet(person)
        assertEquals(listOf(false, false), sheet.fields.takeLast(2).map { f -> f.fixed })
        assertEquals(listOf("1", "Ayu"), it.insert(sheet, sheet.fields.indices.toList().takeLast(2).zip(listOf("1", "Ayu")).toMap()).takeLast(2))
        assertEquals("Ayu", it.run(it.script(person, Action.SELECT)).rows.single().last())
        val till = it.find(Folder.ROLES, "till")
        for (script in listOf(Action.DROP, Action.CREATE).map { action -> it.script(till, action) }) it.run(script.replace("<password>", "Zq7#vLm2!pRt"))
        it.run("USE master\nGO\nDROP DATABASE Odd")
        Unit
    }

    @Test fun readsPlans() = workshop().use {
        val sql = "SELECT c.name, SUM(r.total) FROM shop.Repairs AS r JOIN shop.Bikes AS b ON b.bike_id = r.bike_id JOIN shop.Customers AS c ON c.customer_id = b.customer_id WHERE r.labour > 60000 GROUP BY c.name ORDER BY 2 DESC"
        it.run("SET SHOWPLAN_XML ON")
        val guess = it.run(sql)
        // A condition, a loop and a cursor have their plans in another place than a query.
        for (other in listOf("IF EXISTS (SELECT * FROM shop.Bikes) PRINT 'yes'", "WHILE (SELECT COUNT(*) FROM shop.Bikes) < 0 PRINT 'no'", "DECLARE c CURSOR FOR SELECT maker FROM shop.Bikes")) {
            val found = plans(it.run(other).rows[0][0]!!)
            assertTrue("$other: ${found.map { p -> p.sql }}", found.isNotEmpty() && found.all { p -> p.sql.isNotEmpty() && p.sql in other })
        }
        it.run("SET SHOWPLAN_XML OFF\nGO\nSET STATISTICS XML ON")
        assertEquals(PLAN_COLUMN, guess.columns[0].name)
        val estimated = plans(guess.rows[0][0]!!).single()
        assertEquals(sql, estimated.sql)
        assertEquals(estimated.cost, estimated.steps.sumOf { s -> s.cost }, estimated.cost / 100)
        assertEquals(setOf("shop.Repairs", "shop.Bikes", "shop.Customers"), estimated.steps.map { s -> s.target.substringBefore('\n') }.filter { t -> t.isNotEmpty() }.toSet())
        assertTrue(estimated.steps.all { s -> s.actualRows == null })
        val actual = plans(it.run(sql).rows.last()[0]!!).single()
        assertEquals(20L, actual.root.actualRows)
        assertNotNull(actual.steps.single { s -> "shop.Repairs" in s.target }.facts.find { f -> f.first == R.string.plan_filter })
        Unit
    }
}
