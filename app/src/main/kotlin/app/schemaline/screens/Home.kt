package app.schemaline.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.schemaline.LocalApp
import app.schemaline.LocalConnector
import app.schemaline.LocalNav
import app.schemaline.R
import app.schemaline.Route
import app.schemaline.data.Draft
import app.schemaline.data.Group
import app.schemaline.data.Server
import app.schemaline.open
import app.schemaline.ui.Confirm
import app.schemaline.ui.Empty
import app.schemaline.ui.Entry
import app.schemaline.ui.GROUP_COLORS
import app.schemaline.ui.Heading
import app.schemaline.ui.IconAction
import app.schemaline.ui.ItemRow
import app.schemaline.ui.Menu
import app.schemaline.ui.Page
import app.schemaline.ui.Prompt
import app.schemaline.ui.t

/** The first page: what is open, and the servers. */
@Composable
fun Home() {
    val app = LocalApp.current
    val nav = LocalNav.current
    val connector = LocalConnector.current
    val saved by app.store.saved.collectAsState()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) app.run { nav.go(app.open(uri)) } }
    var closing by remember { mutableStateOf<Draft?>(null) }
    var deleting by remember { mutableStateOf<Server?>(null) }
    var naming by remember { mutableStateOf<Group?>(null) }
    var painting by remember { mutableStateOf<Group?>(null) }
    val ending = rememberEnding()
    val add = { nav.go(Route.Form(Server(""))) }
    fun new(notebook: Boolean) = app.run {
        // The server that was used last is the likeliest one.
        val server = saved.servers.filter { it.id in app.links }.maxByOrNull { it.used }
        nav.open(app.new(app.freeTitle(app.context.getString(if (notebook) R.string.notebook else R.string.query)), server = server?.id, database = server?.let { app.links[it.id]?.home }.orEmpty(), notebook = notebook))
    }
    Page(
        t(R.string.app_name), main = true,
        actions = {
            IconAction(R.drawable.ic_folder_open, t(R.string.open_file)) { pick.launch(arrayOf("*/*")) }
            IconAction(R.drawable.ic_settings, t(R.string.settings)) { if (nav.stack.last() !is Route.Settings) nav.go(Route.Settings) }
            Menu(Entry(t(R.string.new_query), R.drawable.ic_terminal) { new(false) }, Entry(t(R.string.new_notebook), R.drawable.ic_notebook_text) { new(true) })
        },
        button = { if (saved.servers.isNotEmpty()) ExtendedFloatingActionButton({ Text(t(R.string.add_server)) }, { Icon(painterResource(R.drawable.ic_plus), t(R.string.add_server)) }, add) },
    ) { bars ->
        LazyColumn(Modifier.fillMaxSize().padding(bars), contentPadding = PaddingValues(bottom = 88.dp)) {
            if (saved.drafts.isNotEmpty()) {
                item(key = "open") { Heading(t(R.string.open_queries)) }
                items(saved.drafts, { it.id }) { draft ->
                    val server = saved.servers.find { it.id == draft.server }
                    val tab = app.tab(draft.id)
                    val close = { if (tab.unfinished || !tab.isSafe(draft)) closing = draft else { app.close(draft); nav.drop { it is Route.Open && it.draft == draft.id } } }
                    ItemRow(
                        draft.title, listOfNotNull(server?.title, draft.database.ifEmpty { null }).joinToString(" · ").ifEmpty { t(R.string.no_server_yet) }, if (draft.notebook) R.drawable.ic_notebook_text else R.drawable.ic_terminal,
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (tab.run?.going == true) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                IconAction(R.drawable.ic_x, t(R.string.close_named, draft.title), onClick = close)
                            }
                        },
                    ) { nav.open(draft) }
                }
            }
            val groups = saved.groups.filter { g -> saved.servers.any { it.group == g.id } }
            for (group in listOf<Group?>(null) + groups) {
                val servers = saved.servers.filter { s -> if (group == null) groups.none { it.id == s.group } else s.group == group.id }.sortedByDescending { it.used }
                if (servers.isEmpty()) continue
                item(key = group?.id ?: "servers") {
                    if (group == null) Heading(t(R.string.servers)) else Row(verticalAlignment = Alignment.CenterVertically) {
                        Heading(group.name, Modifier.weight(1f))
                        Menu(
                            Entry(t(R.string.rename), R.drawable.ic_pencil) { naming = group }, Entry(t(R.string.colour), R.drawable.ic_shapes) { painting = group },
                            Entry(t(R.string.delete_group), R.drawable.ic_trash_2) { app.store.change { copy(groups = this.groups.filter { it.id != group.id }) } },
                        )
                    }
                }
                items(servers, { it.id }) { server ->
                    val connected = server.id in app.links
                    ItemRow(
                        server.title, if (connected) t(R.string.connected_as, server.user) else "${server.user} · ${server.address}",
                        leading = {
                            val color = group?.let { GROUP_COLORS[it.color % GROUP_COLORS.size] }
                            Icon(painterResource(R.drawable.ic_server), null, Modifier.size(20.dp), color ?: if (connected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                        },
                        trailing = {
                            Menu(
                                Entry(t(R.string.edit), R.drawable.ic_pencil) { nav.go(Route.Form(server)) },
                                Entry(t(R.string.disconnect), R.drawable.ic_unplug, enabled = connected) { ending(app.unfinished(server.id)) { app.disconnect(server.id); nav.drop(server.id::owns) } },
                                Entry(t(R.string.delete), R.drawable.ic_trash_2) { deleting = server },
                            )
                        },
                    ) { connector.open(server) { link -> nav.drop { it !is Route.Open }; connector.show(server, link) } }
                }
            }
            if (saved.servers.isEmpty()) item(key = "empty") {
                Empty(R.drawable.ic_server, t(R.string.first_server), t(R.string.first_server_hint)) { OutlinedButton(add) { Text(t(R.string.add_server)) } }
            }
        }
    }
    closing?.let { draft ->
        val unfinished = app.tab(draft.id).unfinished
        Confirm(t(R.string.close_question, draft.title), t(R.string.close), t(if (unfinished) R.string.close_unfinished else R.string.close_unsaved), { closing = null }) {
            app.close(draft)
            nav.drop { it is Route.Open && it.draft == draft.id }
        }
    }
    deleting?.let { server ->
        Confirm(t(R.string.delete_question, server.title), t(R.string.delete), t(if (app.unfinished(server.id)) R.string.close_unfinished else R.string.delete_server_hint), { deleting = null }) {
            app.disconnect(server.id)
            nav.drop(server.id::owns)
            app.store.change { copy(servers = servers.filter { it.id != server.id }) }
        }
    }
    naming?.let { group -> Prompt(t(R.string.rename), group.name, t(R.string.save), { naming = null }) { name -> app.store.change { copy(groups = groups.map { if (it.id == group.id) it.copy(name = name) else it }) } } }
    painting?.let { group ->
        AlertDialog({ painting = null }, { TextButton({ painting = null }) { Text(t(R.string.cancel)) } }, title = { Text(t(R.string.colour)) }, text = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for ((i, color) in GROUP_COLORS.withIndex()) {
                    val name = t(R.string.colour_number, i + 1)
                    Box(Modifier.size(36.dp).clip(CircleShape).selectable(group.color == i, role = Role.RadioButton) {
                        app.store.change { copy(groups = groups.map { if (it.id == group.id) it.copy(color = i) else it }) }
                        painting = null
                    }.background(color).semantics { contentDescription = name }, Alignment.Center) { if (group.color == i) Icon(painterResource(R.drawable.ic_check), null, tint = androidx.compose.ui.graphics.Color.White) }
                }
            }
        })
    }
}

/** Whether a page belongs to this server. */
fun String.owns(route: Route) = when (route) {
    is Route.OfServer -> route.server == this
    is Route.OfDatabase -> route.server == this
    is Route.OfFolder -> route.server == this
    is Route.OfThing -> route.server == this
    is Route.Rows -> route.server == this
    else -> false
}
