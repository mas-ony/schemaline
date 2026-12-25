package app.schemaline

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.staticCompositionLocalOf
import app.schemaline.data.Draft
import app.schemaline.data.Notebook
import app.schemaline.data.Link
import app.schemaline.data.Store
import app.schemaline.data.Vault
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// shortcut: a long script stops the app for about a second per MB when it opens, because Android's text field lays out all of it; larger ones need a field that reads only what is in sight.
private const val LARGEST_FILE = 2 * 1024 * 1024

val LocalApp = staticCompositionLocalOf<Schemaline> { error("No app") }

/** What the pages share. It lives as long as the app does. */
class Schemaline(val context: Context, folder: File = File(context.filesDir, "schemaline"), val vault: Vault = Vault()) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store = Store(folder) { say(why(it)) }

    /** The servers that are open, by the id of the saved one. */
    val links = mutableStateMapOf<String, Link>()
    private val tabs = HashMap<String, Tab>()

    /** Where the rows of results are while the app runs. */
    val results = File(context.cacheDir, "results").apply { deleteRecursively(); mkdirs() }

    /** Files that other apps may read when the user shares them. */
    val shared = File(context.cacheDir, "shared").apply { deleteRecursively(); mkdirs() }

    /** What an open query or notebook is doing. It goes on while other pages are open. */
    fun tab(id: String): Tab = tabs.getOrPut(id) { Tab(this, id) }

    fun new(title: String, text: String = "", server: String? = null, database: String = "", notebook: Boolean = false, uri: Uri? = null): Draft {
        val draft = Draft(UUID.randomUUID().toString(), title, notebook, server, database, uri?.toString(), text.hashCode())
        store.write(draft.id, text)
        store.change(draft)
        return draft
    }

    /** A name for a new query that no open one has. */
    fun freeTitle(base: String = context.getString(R.string.query)): String {
        val taken = store.saved.value.drafts.map { it.title }.toSet()
        return generateSequence(1) { it + 1 }.map { "$base $it" }.first { it !in taken }
    }

    fun close(draft: Draft) {
        tabs.remove(draft.id)?.close()
        store.forget(draft.id)
    }

    /** Whether an open query has a transaction that the server would undo when it is disconnected. */
    fun unfinished(server: String) = tabs.values.any { it.unfinished && it.draft?.server == server }

    fun disconnect(server: String) {
        links.remove(server)?.let { link -> scope.launch(Dispatchers.IO) { link.close() } }
        for (tab in tabs.values) if (tab.draft?.server == server) tab.disconnect()
    }

    fun say(@StringRes id: Int, vararg args: Any) = say(context.getString(id, *args))
    fun say(text: String) {
        scope.launch { Toast.makeText(context, text, Toast.LENGTH_LONG).show() }
    }

    /** Runs [work] even when its page closes, and tells when it fails. */
    fun run(work: suspend () -> Unit) = scope.launch {
        try {
            work()
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            say(why(e))
        } catch (e: RuntimeException) {
            // The app behind a file may answer with any of these.
            say(why(e))
        }
    }

    /** Files that belong to other apps. */
    suspend fun read(uri: Uri, most: Int): ByteArray = withContext(Dispatchers.IO) {
        (context.contentResolver.openInputStream(uri) ?: throw IOException(uri.toString())).use { file ->
            val data = ByteArrayOutputStream()
            val part = ByteArray(65_536)
            while (true) {
                val length = file.read(part)
                if (length < 0) break
                data.write(part, 0, length)
                if (data.size() > most) throw IOException(context.getString(R.string.error_large_file))
            }
            data.toByteArray()
        }
    }

    /** The text of a script or a notebook, which is brought in our own order, so that it can be told whether it has changed. */
    suspend fun script(uri: Uri, notebook: Boolean): String {
        val text = decode(read(uri, if (notebook) Notebook.LARGEST else LARGEST_FILE))
        // A picture or a workbook. Saved as text it would be destroyed.
        if ('\u0000' in text) throw IOException(context.getString(R.string.error_binary))
        return if (notebook) withContext(Dispatchers.Default) { Notebook.read(text).write() } else text
    }

    suspend fun nameOf(uri: Uri): String? = withContext(Dispatchers.IO) {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }

    suspend fun write(uri: Uri, work: (java.io.OutputStream) -> Unit) = withContext(Dispatchers.IO) {
        // "wt" cuts what was there. Without it the end of a longer old file would stay.
        (context.contentResolver.openOutputStream(uri, "wt") ?: throw IOException(uri.toString())).use(work)
    }

    /** What to tell the user about a failure. Java's own words for a lost network are of little help. */
    fun why(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> context.getString(R.string.error_unknown_host)
        is java.net.SocketTimeoutException -> context.getString(R.string.error_no_answer)
        is java.net.ConnectException, is java.net.NoRouteToHostException -> context.getString(if ("ENETUNREACH" in "${e.message}") R.string.error_no_network else R.string.error_refused)
        is java.net.SocketException -> context.getString(R.string.error_lost)
        is app.schemaline.data.RowGone -> context.getString(R.string.error_row_gone)
        is app.schemaline.data.ThingGone -> context.getString(R.string.error_thing_gone)
        else -> e.message ?: e.javaClass.simpleName
    }
}

// shortcut: a script is saved as UTF-8 with plain line ends, whatever its file had; keep the old form when somebody needs it.
/** Text from a file: UTF-8, or UTF-16 as SQL Server's own tools write it, or the old Windows alphabet. */
fun decode(data: ByteArray): String {
    fun starts(vararg bytes: Int) = data.size >= bytes.size && bytes.indices.all { data[it] == bytes[it].toByte() }
    return when {
        starts(0xEF, 0xBB, 0xBF) -> String(data, 3, data.size - 3)
        starts(0xFF, 0xFE) -> String(data, 2, data.size - 2, Charsets.UTF_16LE)
        starts(0xFE, 0xFF) -> String(data, 2, data.size - 2, Charsets.UTF_16BE)
        else -> try {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(data)).toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            String(data, charset("windows-1252"))
        }
    }.replace("\r\n", "\n")
}
