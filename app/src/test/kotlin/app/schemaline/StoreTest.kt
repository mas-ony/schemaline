package app.schemaline

import app.schemaline.data.Cell
import app.schemaline.data.Draft
import app.schemaline.data.Lines
import app.schemaline.data.Notebook
import app.schemaline.data.Server
import app.schemaline.data.Store
import app.schemaline.data.TableOutput
import app.schemaline.data.TextOutput
import app.schemaline.data.Vault
import app.schemaline.data.parseConnection
import app.schemaline.sql.batches
import app.schemaline.tds.Column
import app.schemaline.tds.Encrypt
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StoreTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun remembers() {
        val store = Store(folder.root)
        store.change(Server("a", address = "shop,1433", encrypt = Encrypt.STRICT))
        store.change(Draft("q", "One"))
        store.change(Draft("q", "Two", server = "a"))
        store.write("q", "SELECT 'é日'")
        val again = Store(folder.root)
        assertEquals(store.saved.value, again.saved.value)
        assertEquals("Two", again.saved.value.drafts.single().title)
        assertEquals("SELECT 'é日'", again.read("q"))
        again.forget("q")
        assertEquals("", again.read("q"))
        // A file that cannot be read is put aside, and the app starts anyway.
        File(folder.root, "saved.json").writeText("{broken")
        assertEquals(0, Store(folder.root).saved.value.servers.size)
        assertEquals("{broken", File(folder.root, "saved-broken.json").readText())
    }

    @Test fun sealsPasswords() {
        fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val key = key()
        val vault = Vault { key }
        val sealed = vault.seal("geheim é日")
        assertTrue("geheim" !in sealed)
        assertNotEquals(sealed, vault.seal("geheim é日"))
        assertEquals("geheim é日", vault.open(sealed))
        val other = key()
        assertNull(Vault { other }.open(sealed))
        assertNull(vault.open("AAAA"))
    }

    @Test fun readsConnectionStrings() {
        val (server, password) = parseConnection("Server=tcp:x.example.com,1433;Initial Catalog=Shop;User ID=ayu;Password=\"a;b\"\"c\";Encrypt=True;TrustServerCertificate=yes;Connection Timeout=60;ApplicationIntent=ReadOnly")!!
        assertEquals(Server("", address = "tcp:x.example.com,1433", user = "ayu", database = "Shop", trust = true, readOnly = true, seconds = 60), server)
        assertEquals("a;b\"c", password)
        assertEquals(Encrypt.OPTIONAL, parseConnection("Data Source=.\\SQLEXPRESS;Encrypt=false")!!.first.encrypt)
        assertNull(parseConnection("shop,1433"))
    }

    @Test fun readsAndWritesNotebooks() {
        val book = Notebook(listOf(
            Cell(false, "# Title\n\ntext"),
            Cell(true, "SELECT 1 AS a,\n  NULL AS a", listOf(TableOutput(Lines(listOf(Column("a", ""), Column("a", "")), listOf(arrayOf("<1>", null)))), TextOutput("1 row"), TextOutput("Oops", true))),
        ))
        val text = book.write()
        val again = Notebook.read(text)
        assertEquals(text, again.write())
        assertEquals(listOf("# Title\n\ntext", "SELECT 1 AS a,\n  NULL AS a"), again.cells.map { it.text })
        val table = (again.cells[1].outputs[0] as TableOutput).table
        assertEquals(listOf("a", "a (2)"), table.columns.map { it.name })
        assertEquals(listOf("<1>", null), table.get(0, 9).toList())
        assertEquals(listOf("1 row false", "Oops true"), again.cells[1].outputs.drop(1).map { it as TextOutput }.map { "${it.text} ${it.error}" })
        // The way another program writes it: numbered values, HTML messages and notes of its own.
        val other = Notebook.read("""{"metadata":{"mine":1,"kernelspec":{"name":"SQL"}},"nbformat":4,"cells":[{"cell_type":"code","source":"SELECT 1","metadata":{"tag":"x"},"outputs":[
            {"output_type":"display_data","data":{"text/html":"(1 row <b>affected</b>)"},"metadata":{}},
            {"output_type":"execute_result","data":{"application/vnd.dataresource+json":{"schema":{"fields":[{"name":"n"}]},"data":[{"0":"5"}]}}}]}]}""")
        assertEquals("(1 row affected)", (other.cells[0].outputs[0] as TextOutput).text)
        assertEquals("5", (other.cells[0].outputs[1] as TableOutput).table.rows[0][0])
        assertTrue("\"mine\": 1" in other.write() && "\"tag\": \"x\"" in other.write())
        assertThrows(IOException::class.java) { Notebook.read("[]") }
        assertThrows(IOException::class.java) { Notebook.read("SELECT 1") }
    }

    /** Pictures, ids and cells for other programs mean nothing to this app, but somebody put them there. */
    @Test fun keepsWhatOthersPutInNotebooks() {
        val picture = "\"image/png\":\"iVBORw0KGgo=\""
        val file = """{"nbformat":4,"nbformat_minor":5,"mine":[1.5],"metadata":{"kernelspec":{"name":"SQL"},"language_info":{"name":"sql"},"authors":[]},"cells":[
            {"cell_type":"markdown","id":"a","metadata":{},"source":["![p](attachment:p.png)"],"attachments":{"p.png":{$picture}}},
            {"cell_type":"raw","id":"b","metadata":{"format":"text/latex"},"source":["for others"]},
            {"cell_type":"code","id":"c","metadata":{},"execution_count":7,"source":["SELECT 1"],"outputs":[{"output_type":"display_data","metadata":{"w":1},"data":{$picture,"text/plain":["chart"]}}]}]}"""
        fun cells(pad: Pad) = Json.parseToJsonElement(pad.write()).jsonObject.getValue("cells").jsonArray.map { it.jsonObject }
        val before = Json.parseToJsonElement(file)
        val pad = Pad(file, { "" }) {}
        assertEquals(before, Json.parseToJsonElement(pad.write()))
        // SQL has no pictures of its own. They come back with the text.
        pad.turn(pad.blocks[0])
        assertEquals(setOf("cell_type", "source", "metadata", "id", "execution_count", "outputs"), cells(pad)[0].keys)
        pad.turn(pad.blocks[0])
        assertEquals(before, Json.parseToJsonElement(pad.write()))
        // What a cell answers now takes the place of what it answered then.
        pad.blocks[2].outputs = listOf(TextOutput("1 row"))
        pad.add(3, true, "SELECT 2")
        assertEquals(listOf("null", "stream"), cells(pad)[2].let { listOf("${it["execution_count"]}", it.getValue("outputs").jsonArray.single().jsonObject.getValue("output_type").jsonPrimitive.content) })
        assertTrue("every cell has an id", cells(pad)[3].getValue("id").jsonPrimitive.content.length in 1..64)
        // Older notebooks must not have them.
        assertEquals(null, Pad("", { "" }) {}.apply { add(1, false, "x") }.let(::cells)[1]["id"])
    }

    @Test fun makesAScriptOfANotebook() {
        val pad = Pad(Notebook(listOf(Cell(false, "Ends */ and /* begins"), Cell(true, "SELECT 1\n"), Cell(true, "SELECT 2"))).write(), { "" }) {}
        assertEquals("/*\nEnds * / and / * begins\n*/\nGO\n\nSELECT 1\nGO\n\nSELECT 2\n", pad.script())
        assertEquals(listOf("SELECT 1", "SELECT 2"), batches(pad.script()).map { it.text.trim() }.filter { it.startsWith("SELECT") })
    }
}
