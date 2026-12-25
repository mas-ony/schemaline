package app.schemaline

import android.app.Application
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.schemaline.data.Draft
import app.schemaline.data.Folder
import app.schemaline.data.Link
import app.schemaline.data.Server
import app.schemaline.data.Theme
import app.schemaline.data.Thing
import app.schemaline.screens.Asked
import app.schemaline.screens.Connector
import app.schemaline.screens.ConnectorDialogs
import app.schemaline.screens.DatabasePage
import app.schemaline.screens.EditPage
import app.schemaline.screens.FolderPage
import app.schemaline.screens.Home
import app.schemaline.screens.NotebookPage
import app.schemaline.screens.PlanPage
import app.schemaline.screens.QueryPage
import app.schemaline.screens.ServerForm
import app.schemaline.screens.ServerPage
import app.schemaline.screens.SettingsPage
import app.schemaline.screens.ThingPage
import app.schemaline.ui.Empty
import app.schemaline.ui.SchemalineTheme
import app.schemaline.ui.t
import java.io.Closeable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SchemalineApp : Application() {
    val app by lazy { Schemaline(this) }
}

/** A page with what it is about. [held] keeps what the page has read while others lie on top of it. */
sealed class Route {
    val held = HashMap<Any, Asked<*>>()

    /** Lets go of rows that lie in a file. */
    fun close() = held.values.forEach { (it.value as? Closeable)?.close() }

    object Home : Route()
    class Form(val server: Server) : Route()
    class OfServer(val server: String, val link: Link) : Route()
    class OfDatabase(val server: String, val link: Link, val database: String) : Route()
    class OfFolder(val server: String, val link: Link, val database: String, val folder: Folder) : Route()
    class OfThing(val server: String, val link: Link, val database: String, val thing: Thing) : Route()
    class Rows(val server: String, val link: Link, val database: String, val thing: Thing) : Route()
    class Open(val draft: String, val notebook: Boolean) : Route()
    class Plan(val title: String, val xml: String) : Route()
    object Settings : Route()
}

/** The pages that lie on top of each other. */
class Nav {
    val stack = mutableStateListOf<Route>(Route.Home)
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex).close() }

    /** Shows a page. An open query has only one, and what lies on top of it is taken away. */
    fun go(route: Route) {
        val at = if (route is Route.Open) stack.indexOfFirst { it is Route.Open && it.draft == route.draft } else -1
        if (at < 0) stack += route else while (stack.size > at + 1) back()
    }

    fun open(draft: Draft) = go(Route.Open(draft.id, draft.notebook))

    /** Takes away the pages that no longer have something to show. */
    fun drop(gone: (Route) -> Boolean) {
        for (route in stack.filter { it !is Route.Home && gone(it) }) {
            stack.remove(route)
            route.close()
        }
    }
}

val LocalNav = staticCompositionLocalOf<Nav> { error("No pages") }
val LocalConnector = staticCompositionLocalOf<Connector> { error("No connector") }

/** The page at hand, for what it keeps. */
val LocalRoute = staticCompositionLocalOf<Route> { Route.Home }

/** Whether the list of servers stands beside the page. */
val LocalWide = staticCompositionLocalOf { false }

class MainActivity : ComponentActivity() {
    private val app get() = (application as SchemalineApp).app
    private val nav = Nav()
    private var dark = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val left = savedInstanceState?.getString("open")
        app.store.saved.value.drafts.find { it.id == left }?.let(nav::open)
        if (savedInstanceState == null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) take(intent)
        val bars = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
        setContent {
            Root(app, nav) {
                SideEffect {
                    dark = it
                    enableEdgeToEdge(bars, bars)
                }
            }
        }
    }

    /** Android may end the app while another one is in front. The query that was in sight comes back then. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("open", (nav.stack.last() as? Route.Open)?.draft)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent) {
        val uri = intent.data?.takeIf { intent.action == Intent.ACTION_VIEW } ?: return
        app.run { nav.go(app.open(uri)) }
    }
}

/** Opens a script, a notebook or a plan from outside the app. */
suspend fun Schemaline.open(uri: Uri): Route {
    val name = nameOf(uri) ?: uri.lastPathSegment.orEmpty()
    val notebook = name.endsWith(".ipynb", true)
    val text = script(uri, notebook)
    // Without this the app may not save to the file after its next start. Not every file allows it.
    runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
    if (name.endsWith(".sqlplan", true) || text.trimStart('\uFEFF', ' ', '\n').take(300).contains("<ShowPlanXML")) return Route.Plan(name, text)
    val old = store.saved.value.drafts.find { it.uri == uri.toString() }
        ?: return withContext(Dispatchers.IO) { new(name.ifEmpty { freeTitle() }, text, notebook = notebook, uri = uri) }.let { Route.Open(it.id, notebook) }
    // Not opened twice: saving one copy would undo what was saved from the other. What was typed stays, and saving it asks.
    val tab = tab(old.id)
    if (tab.isSafe(old) && tab.written() != text) {
        tab.put(text)
        store.change(old.copy(saved = text.hashCode()))
    }
    return Route.Open(old.id, old.notebook)
}

/** The whole interface. [onTheme] hears whether it is dark. */
@Composable
fun Root(app: Schemaline, nav: Nav, onTheme: @Composable (dark: Boolean) -> Unit = {}) {
    val saved by app.store.saved.collectAsState()
    val dark = when (saved.settings.theme) {
        Theme.SYSTEM -> isSystemInDarkTheme()
        Theme.LIGHT -> false
        Theme.DARK -> true
    }
    onTheme(dark)
    val connector = remember(app) { Connector(app, nav) }
    val states = rememberSaveableStateHolder()
    BackHandler(nav.stack.size > 1, nav::back)
    SchemalineTheme(dark) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // On a phone that lies on its side, bars and the camera are at the sides.
            BoxWithConstraints(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
                // A phone on its side is wide, too, but too low for this.
                val wide = maxWidth >= 840.dp && maxHeight >= 480.dp
                CompositionLocalProvider(LocalApp provides app, LocalNav provides nav, LocalConnector provides connector, LocalWide provides wide) {
                    val route = nav.stack.last()
                    // The page stands at the same place in both layouts. Otherwise turning a tablet would empty a form.
                    Row {
                        if (wide) {
                            Box(Modifier.width(320.dp).fillMaxHeight()) { Home() }
                            VerticalDivider()
                        }
                        Box(Modifier.weight(1f)) {
                            if (wide && route is Route.Home) Box(Modifier.fillMaxSize(), Alignment.Center) { Empty(R.drawable.ic_database, t(R.string.pick_server), t(R.string.pick_server_hint)) }
                            else states.SaveableStateProvider(route.hashCode()) { Show(route) }
                        }
                    }
                    ConnectorDialogs(connector)
                }
            }
        }
    }
}

@Composable
private fun Show(route: Route) = CompositionLocalProvider(LocalRoute provides route) {
    when (route) {
        Route.Home -> Home()
        Route.Settings -> SettingsPage()
        is Route.Form -> ServerForm(route.server)
        is Route.OfServer -> ServerPage(route)
        is Route.OfDatabase -> DatabasePage(route)
        is Route.OfFolder -> FolderPage(route)
        is Route.OfThing -> ThingPage(route)
        is Route.Rows -> EditPage(route)
        is Route.Open -> if (route.notebook) NotebookPage(route.draft) else QueryPage(route.draft)
        is Route.Plan -> PlanPage(route)
    }
}
