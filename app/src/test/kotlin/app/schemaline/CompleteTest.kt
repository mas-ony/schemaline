package app.schemaline

import app.schemaline.data.Thing
import app.schemaline.data.What
import app.schemaline.sql.Names
import app.schemaline.sql.offers
import app.schemaline.sql.placeAt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CompleteTest {
    private val bikes = Thing(What.TABLE, 1, "shop", "Bikes")
    private val names = Names(
        listOf(bikes, Thing(What.TABLE, 2, "shop", "Customers"), Thing(What.VIEW, 3, "dbo", "Order"), Thing(What.PROCEDURE, 4, "shop", "CloseRepair"), Thing(What.FUNCTION, 5, "shop", "Vat", "scalar"), Thing(What.FUNCTION, 6, "shop", "RepairsOf", "table-valued")),
        listOf("dbo", "shop"), listOf("master", "Workshop"),
    )
    private val columns = mapOf(1 to listOf("bike_id", "customer_id", "maker"), 2 to listOf("customer_id", "full name"))

    /** What is suggested where the text has a bar. */
    private fun at(marked: String): List<String> {
        val cursor = marked.indexOf('|')
        val sql = marked.removeRange(cursor, cursor + 1)
        return offers(sql, placeAt(sql, cursor) ?: return emptyList(), names) { t -> columns[t.id]?.map { Thing(What.COLUMN, 0, "", it, "int, null") } }.map { it.text }
    }

    @Test fun suggestsTables() {
        assertEquals(listOf("shop.Bikes", "shop.Customers", "dbo.[Order]", "shop.RepairsOf(", "dbo.", "shop."), at("SELECT * FROM |"))
        assertEquals("shop.Bikes", at("SELECT * FROM bi|")[0])
        assertEquals(listOf("Bikes", "Customers", "RepairsOf("), at("SELECT * FROM shop.|"))
        assertEquals("shop.Customers", at("SELECT * FROM shop.Bikes b JOIN cu|")[0])
        assertEquals(listOf("shop.CloseRepair", "dbo.", "shop."), at("EXEC |"))
        assertEquals(listOf("x", "#t"), at("CREATE TABLE #t (a int); WITH x AS (SELECT 1 a) SELECT * FROM |").filter { "." !in it }.sortedBy { it != "x" })
        assertEquals(listOf("master", "Workshop"), at("USE |"))
    }

    @Test fun suggestsColumns() {
        assertEquals(listOf("bike_id", "customer_id", "maker"), at("SELECT | FROM shop.Bikes"))
        assertEquals(listOf("bike_id", "customer_id", "maker"), at("SELECT * FROM shop.Bikes AS b WHERE b.|"))
        assertEquals(listOf("customer_id", "[full name]"), at("SELECT c.| FROM shop.Bikes b, shop.Customers c"))
        assertEquals(listOf("bike_id", "customer_id", "maker", "[full name]", "b.", "c."), at("SELECT * FROM shop.Bikes b JOIN shop.Customers c ON |"))
        assertEquals("maker", at("UPDATE shop.Bikes SET ma|")[0])
        assertEquals("maker", at("SELECT 1 FROM shop.Bikes ORDER BY bike_id, ma|")[0])
        // The columns belong to the statement at the cursor only.
        assertTrue("maker" !in at("SELECT * FROM shop.Bikes; SELECT ma| FROM shop.Customers"))
    }

    /** The time grows with the script and not with its square. */
    @Test(timeout = 10_000) fun staysQuickInLongScripts() {
        val long = "INSERT INTO shop.Bikes (bike_id, customer_id, maker) VALUES (1, 2, N'x');\n".repeat(8_000)
        assertEquals(listOf("a", "b"), at("WITH a (x, y) AS (SELECT 1, 2), b AS (SELECT 3 AS z) SELECT * FROM a, b;\n${long}SELECT * FROM |").filter { it.length == 1 })
    }

    @Test fun suggestsWords() {
        assertEquals("SELECT", at("sel|")[0])
        assertEquals(listOf("WHERE", "JOIN", "LEFT JOIN", "ORDER BY", "GROUP BY", "AS"), at("SELECT * FROM shop.Bikes |"))
        assertEquals("WHERE", at("SELECT * FROM shop.Bikes wh|")[0])
        assertEquals("COUNT(", at("SELECT coun|")[0])
        assertEquals("shop.Vat(", at("SELECT va|")[0])
        assertEquals("@total", at("DECLARE @total int; SELECT @to|")[0])
        assertEquals(emptyList<String>(), at("SELECT 'fr| om'") + at("-- fr|") + at("SELECT 12|"))
    }
}
