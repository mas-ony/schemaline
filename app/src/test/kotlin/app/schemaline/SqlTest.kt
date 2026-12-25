package app.schemaline

import app.schemaline.sql.SNIPPETS
import app.schemaline.sql.Sort
import app.schemaline.sql.batches
import app.schemaline.sql.follow
import app.schemaline.sql.format
import app.schemaline.sql.lex
import app.schemaline.sql.quoteIfNeeded
import app.schemaline.sql.statementAt
import app.schemaline.sql.statements
import org.junit.Assert.assertEquals
import org.junit.Test

class SqlTest {
    private fun parts(sql: String) = lex(sql).filter { it.sort != Sort.SPACE }.map { it.text(sql) }
    private fun cut(sql: String) = statements(sql).map { sql.substring(it) }

    @Test fun cutsIntoPieces() {
        assertEquals(listOf("SELECT", "N'it''s'", ",", "[a]]b]", ".", "\"c d\"", ",", "@@ROWCOUNT", ">=", "1.5e-3", "-", "0xFF", "--x"), parts("SELECT N'it''s', [a]]b].\"c d\",@@ROWCOUNT>=1.5e-3-0xFF --x"))
        assertEquals(listOf("/* a /* b */ c */", "SELECT", "'open"), parts("/* a /* b */ c */SELECT 'open"))
        for (sql in SNIPPETS.map { it.sql } + "a\u0000é日本🙂'[\"/*--") assertEquals(sql, lex(sql).joinToString("") { it.text(sql) })
    }

    @Test fun splitsAtGo() {
        val sql = "SELECT 1\nGO\nPRINT 'a\nGO\nb'\n  go 3 -- three times\n-- only a comment\nGO\nSELECT go FROM x\n/*\nGO\n*/\nSELECT 2"
        val found = batches(sql)
        assertEquals(listOf("SELECT 1\n", "PRINT 'a\nGO\nb'\n  ", "SELECT go FROM x\n/*\nGO\n*/\nSELECT 2"), found.map { it.text })
        assertEquals(listOf(1, 3, 1), found.map { it.times })
        assertEquals(listOf(0, 2, 8), found.map { it.line })
        for (batch in found) assertEquals(sql.take(batch.start).count { it == '\n' }, batch.line)
        assertEquals(1, batches("GO\nSELECT 1\nGO").size)
        assertEquals(0, batches(" \nGO\n-- x\n").size)
    }

    @Test fun findsStatements() {
        assertEquals(listOf("SELECT 1", "SELECT 2;", "UPDATE t SET a = 1 WHERE b = 2", "DELETE FROM t"), cut("SELECT 1 SELECT 2; UPDATE t SET a = 1 WHERE b = 2\nDELETE FROM t"))
        assertEquals(listOf("INSERT INTO t (a) SELECT a FROM u UNION ALL SELECT 2", "SET NOCOUNT ON"), cut("INSERT INTO t (a) SELECT a FROM u UNION ALL SELECT 2\nSET NOCOUNT ON"))
        assertEquals(listOf("WITH x AS (SELECT 1 a) SELECT * FROM x", "IF EXISTS (SELECT 1) SELECT 2", "PRINT 'x'"), cut("WITH x AS (SELECT 1 a) SELECT * FROM x\n\nIF EXISTS (SELECT 1) SELECT 2 PRINT 'x'"))
        assertEquals(listOf("BEGIN SELECT 1; SELECT 2 END", "SELECT CASE WHEN 1 = 1 THEN 2 END", "SELECT 3"), cut("BEGIN SELECT 1; SELECT 2 END SELECT CASE WHEN 1 = 1 THEN 2 END SELECT 3"))
        assertEquals(listOf("CREATE PROC p AS SELECT 1; SELECT 2", "EXEC p"), cut("CREATE PROC p AS SELECT 1; SELECT 2\nGO\nEXEC p"))
        assertEquals(listOf("BEGIN TRAN", "UPDATE t SET a = 1", "COMMIT"), cut("BEGIN TRAN UPDATE t SET a = 1 COMMIT"))
        assertEquals(listOf("MERGE t USING u ON t.a = u.a WHEN MATCHED THEN UPDATE SET b = 1 WHEN NOT MATCHED THEN INSERT (a) VALUES (1);", "SELECT 1"), cut("MERGE t USING u ON t.a = u.a WHEN MATCHED THEN UPDATE SET b = 1 WHEN NOT MATCHED THEN INSERT (a) VALUES (1); SELECT 1"))
        assertEquals(listOf("BEGIN TRY SELECT 1 END TRY BEGIN CATCH THROW; END CATCH", "SELECT 2"), cut("BEGIN TRY SELECT 1 END TRY BEGIN CATCH THROW; END CATCH SELECT 2"))
        val sql = "SELECT 1\n\nSELECT 2\n"
        assertEquals(listOf("SELECT 1", "SELECT 2", "SELECT 2"), listOf(3, 12, sql.length).map { sql.substring(statementAt(sql, it)!!) })
        assertEquals(null, statementAt(" -- nothing", 3))
    }

    /** "Run statement" must run all of what the user chose, and nothing of what comes after it. */
    @Test fun endsWhereTheNextStatementBegins() {
        for (sql in listOf(
            "SET NOCOUNT ON", "SET IDENTITY_INSERT dbo.t ON", "SET STATISTICS IO, TIME ON", "ALTER DATABASE x SET READ_COMMITTED_SNAPSHOT ON", "ALTER TABLE t NOCHECK CONSTRAINT ALL",
            "SELECT @@ROWCOUNT AS rows", "SELECT a FROM t ORDER BY a OFFSET 5 ROWS", "SELECT a FROM t ORDER BY a OFFSET 1 ROW FETCH NEXT 10 ROWS ONLY", "DECLARE @c CURSOR",
            "INSERT INTO t (a) VALUES (1), (2)", "INSERT INTO t DEFAULT VALUES", "INSERT INTO t EXEC p", "INSERT INTO t SELECT 1 UNION ALL SELECT 2", "BULK INSERT t FROM 'f'",
            "IF @a IS NULL RETURN", "IF @a = 1 GOTO done", "IF @a = 1 SELECT 1; ELSE SELECT 2", "IF @a = 1 UPDATE t SET a = 1 ELSE UPDATE t SET a = 2",
            "IF @a = 1 INSERT INTO t VALUES (1) ELSE IF @a = 2 INSERT INTO t SELECT 2 ELSE DROP TABLE IF EXISTS t", "WHILE @a < 9 SET @a += 1", "EXECUTE AS USER = 'a'", "REVERT",
            "DROP TABLE IF EXISTS dbo.t", "ALTER TABLE t DROP COLUMN IF EXISTS a", "ALTER TABLE t ADD FOREIGN KEY (a) REFERENCES u (a) ON DELETE SET NULL ON UPDATE CASCADE",
            "ALTER TABLE t DISABLE TRIGGER ALL", "ALTER LOGIN x DISABLE", "ENABLE TRIGGER ALL ON t", "GRANT SELECT, UPDATE ON t TO u WITH GRANT OPTION",
            "SELECT * FROM t INNER MERGE JOIN u ON t.enable = u.enable AND disable = 1", "DECLARE c CURSOR FOR SELECT a FROM t FOR UPDATE",
        )) for (next in listOf("DELETE FROM t", "SELECT 1", "EXEC p", "UPDATE t SET a = 1")) assertEquals(listOf(sql, next), cut("$sql\n$next"))
        assertEquals(listOf("DROP TABLE a", "IF EXISTS (SELECT 1) SELECT 2"), cut("DROP TABLE a IF EXISTS (SELECT 1) SELECT 2"))
    }

    /** The time grows with the script and not with its square. */
    @Test(timeout = 10_000) fun staysQuickOnLongScripts() {
        val script = "SELECT 1;\nGO\n".repeat(20_000)
        assertEquals(20_000, batches(script).size)
        assertEquals(script, format(script))
    }

    @Test fun formats() {
        assertEquals(
            """
            SELECT a.id,
                COUNT(*) AS n,
                CASE WHEN a.x = 1 AND a.y = 2 THEN 'and from' ELSE NULL END
            FROM dbo.t AS a
            INNER JOIN u ON u.id = a.id
                AND u.k = 1
            LEFT JOIN v ON v.id = a.id
            WHERE a.x BETWEEN 1 AND 5
                AND a.id IN (
                    SELECT id
                    FROM w
                )
            GROUP BY a.id,
                a.x
            ORDER BY n DESC;
            """.trimIndent(),
            format("select a.id, count(*) as n, case when a.x=1 and a.y=2 then 'and from' else null end from dbo.t as a inner join u on u.id=a.id and u.k=1 left join v on v.id=a.id where a.x between 1 and 5 and a.id in (select id from w) group by a.id, a.x order by n desc;").replace("count", "COUNT"),
        )
        assertEquals("UPDATE t\nSET a = -1,\n    b = b - 1\nWHERE c = 2", format("update t set a = -1, b=b - 1 where c=2"))
        assertEquals("INSERT INTO t (a, b)\nVALUES (1, 2)", format("insert into t (a,b) values (1,2)"))
        assertEquals("SELECT \$PARTITION.pf(50),\n    \$12.50", format("select \$PARTITION.pf(50), \$12.50"))
        // Names that sqlcmd fills in before the server gets the script, whole ones and parts.
        assertEquals("SELECT *\nFROM \$(Shop).\$(Kind)_Orders_\$(Year)\nWHERE n = \$(Most)", format("select * from \$(Shop).\$(Kind)_Orders_\$(Year) where n=\$(Most)"))
        // What a procedure looks like is its author's choice.
        assertEquals("CREATE PROC p AS\n  SELECT  1", format("create proc p as\n  select  1"))
    }

    /** Formatting may move words, and must never change one. */
    @Test fun formattingKeepsTheMeaning() {
        val hard = "SELECT a -- first, then\n, b /* c */ FROM t -- last\nWHERE a = 'x  y' AND [b  c] LIKE '%--%' or a in (1,2) -- end"
        for (sql in SNIPPETS.map { it.sql } + hard + "select 1 union all select 2 except select * from (select 1 a) x option (recompile)" + "with x as (select 1 a), y as (select 2 b) select top (5) * from x cross apply y order by a offset 5 rows fetch next 5 rows only") {
            val done = format(sql)
            assertEquals(parts(sql).map { it.uppercase() }, parts(done).map { it.uppercase() })
            assertEquals(done, format(done))
        }
    }

    @Test fun formattingKeepsThePlaceOfTheCursor() {
        val old = "select a ,b -- c\n\n\n from t where  x=1 "
        val new = format(old)
        fun signs(text: String) = text.uppercase().filterNot(Char::isWhitespace)
        for (at in 0..old.length) assertEquals(signs(old.take(at)), signs(new.take(follow(old, at, new))))
        assertEquals(0, follow(old, 0, new))
    }

    @Test fun putsNamesInBracketsWhenNeeded() =
        assertEquals(listOf("Orders", "[Order]", "[my table]", "[a]]b]", "[1st]"), listOf("Orders", "Order", "my table", "a]b", "1st").map(::quoteIfNeeded))
}
