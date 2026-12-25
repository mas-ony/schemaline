package app.schemaline.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.schemaline.LocalApp
import app.schemaline.LocalConnector
import app.schemaline.LocalNav
import app.schemaline.Nav
import app.schemaline.R
import app.schemaline.Route
import app.schemaline.Schemaline
import app.schemaline.data.Group
import app.schemaline.data.Link
import app.schemaline.data.Server
import app.schemaline.data.login
import app.schemaline.data.parseConnection
import app.schemaline.tds.Address
import app.schemaline.tds.Connection
import app.schemaline.tds.Encrypt
import app.schemaline.tds.SqlError
import app.schemaline.tds.Untrusted
import app.schemaline.tds.print
import app.schemaline.ui.ChoiceRow
import app.schemaline.ui.Confirm
import app.schemaline.ui.Field
import app.schemaline.ui.GROUP_COLORS
import app.schemaline.ui.Heading
import app.schemaline.ui.ItemRow
import app.schemaline.ui.Page
import app.schemaline.ui.Password
import app.schemaline.ui.Prompt
import app.schemaline.ui.Scrolling
import app.schemaline.ui.Small
import app.schemaline.ui.SwitchRow
import app.schemaline.ui.t
import java.io.IOException
import java.security.cert.X509Certificate
import java.text.DateFormat
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val WRONG_PASSWORD = 18456
private val EXPIRED = setOf(18487, 18488)

/** What stands between the user and a server at the moment. */
sealed class Step(val server: Server) {
    class Busy(server: Server, val job: Job) : Step(server)
    class Ask(server: Server, val why: String?) : Step(server)
    class Renew(server: Server, val old: String, val remember: Boolean, val why: String) : Step(server)
    class Trust(server: Server, val certificate: X509Certificate, val password: String, val remember: Boolean) : Step(server)
    class Failed(server: Server, val why: String) : Step(server)
}

/** Opens servers, and asks for what is missing on the way: the password, trust in a certificate, or a new password. */
class Connector(private val app: Schemaline, val nav: Nav) {
    var step by mutableStateOf<Step?>(null)
    private var then: (Link) -> Unit = {}

    /** Does [then] with the open server, at once when it is open already. The [password] is needed only when it has just been typed. */
    fun open(server: Server, password: String? = null, then: (Link) -> Unit) {
        app.links[server.id]?.let { return then(it) }
        this.then = then
        val known = password ?: server.secret?.let(app.vault::open)
        if (known == null) step = Step.Ask(server, null) else connect(server, known, server.secret != null)
    }

    fun connect(server: Server, password: String, remember: Boolean, change: String? = null) {
        val job = app.scope.launch {
            val next = try {
                val login = server.login(password)
                // It goes on to its end after a cancel, too, so that no connection stays open that nobody knows about.
                val connection = withContext(NonCancellable + Dispatchers.IO) { Connection.open(login, change).also { if (!this@launch.isActive) it.close() } }
                if (!isActive) return@launch
                val now = change ?: password
                app.store.change(server.copy(used = System.currentTimeMillis(), secret = if (remember) app.vault.seal(now) else null))
                val link = Link(login.copy(password = now), connection)
                app.links[server.id] = link
                step = null
                return@launch then(link)
            } catch (e: Untrusted) {
                Step.Trust(server, e.certificate, password, remember)
            } catch (e: SqlError) {
                when (e.said.number) {
                    WRONG_PASSWORD -> Step.Ask(server, e.message)
                    in EXPIRED -> Step.Renew(server, password, remember, e.message.orEmpty())
                    else -> if (change != null) Step.Renew(server, password, remember, e.message.orEmpty()) else Step.Failed(server, app.why(e))
                }
            } catch (e: IOException) {
                Step.Failed(server, app.why(e))
            }
            // Who has cancelled does not want to hear how it ended.
            if (isActive) step = next
        }
        if (job.isActive) step = Step.Busy(server, job)
    }

    /** Tries once more what failed. */
    fun again(server: Server) {
        step = null
        open(server, then = then)
    }

    fun cancel() {
        (step as? Step.Busy)?.job?.cancel()
        step = null
    }
}

@Composable
fun ConnectorDialogs(connector: Connector) {
    val close = connector::cancel
    @Composable
    fun Ask(title: String, confirm: String, onConfirm: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit) = AlertDialog(
        close, { TextButton(onConfirm, enabled = enabled) { Text(confirm) } }, dismissButton = { TextButton(close) { Text(t(R.string.cancel)) } },
        title = { Text(title) }, text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { content() } },
    )
    when (val step = connector.step) {
        null -> Unit
        is Step.Busy -> AlertDialog(close, { TextButton(close) { Text(t(R.string.cancel)) } }, text = {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Text(t(R.string.connecting_to, step.server.title))
            }
        })
        is Step.Ask -> {
            var user by remember(step) { mutableStateOf(step.server.user) }
            var password by remember(step) { mutableStateOf("") }
            var keep by remember(step) { mutableStateOf(step.server.secret != null) }
            val go = { connector.connect(step.server.copy(user = user.trim()), password, keep) }
            Ask(t(R.string.sign_in_to, step.server.title), t(R.string.connect), go, user.isNotBlank()) {
                if (step.why != null) Text(step.why)
                Column(Modifier.toEdges()) {
                    Field(t(R.string.user), user, { user = it })
                    Password(t(R.string.password), password, { password = it }, last = true, onDone = go)
                    SwitchRow(t(R.string.remember_password), keep) { keep = it }
                }
            }
        }
        is Step.Renew -> {
            var password by remember(step) { mutableStateOf("") }
            val go = { connector.connect(step.server, step.old, step.remember, password) }
            Ask(t(R.string.new_password), t(R.string.change_password), go, password.isNotEmpty()) {
                Text(step.why)
                Column(Modifier.toEdges()) { Password(t(R.string.new_password), password, { password = it }, last = true, onDone = go) }
            }
        }
        is Step.Trust -> Ask(t(R.string.unknown_certificate), t(R.string.trust_and_connect), { connector.connect(step.server.copy(pin = step.certificate.print), step.password, step.remember) }) {
            Text(t(if (step.server.pin.isEmpty()) R.string.unknown_certificate_hint else R.string.other_certificate_hint, step.server.address))
            val c = step.certificate
            Small(t(R.string.certificate_facts, c.subjectX500Principal.name, c.issuerX500Principal.name, DateFormat.getDateInstance().format(c.notAfter), c.print))
        }
        is Step.Failed -> AlertDialog(
            close, { TextButton({ connector.again(step.server) }) { Text(t(R.string.try_again)) } },
            dismissButton = {
                TextButton({
                    connector.step = null
                    connector.nav.go(Route.Form(step.server))
                }) { Text(t(R.string.edit)) }
            },
            title = { Text(t(R.string.not_connected)) }, text = { Text(step.why) },
        )
    }
}

/** Fields and rows bring an edge of their own. In a dialog, which has one already, they would stand too far inside. */
private fun Modifier.toEdges() = layout { content, space ->
    val edge = 16.dp.roundToPx()
    val placed = content.measure(space.copy(minWidth = 0, maxWidth = space.maxWidth + 2 * edge))
    layout(placed.width - 2 * edge, placed.height) { placed.place(-edge, 0) }
}

/** Does what ends a connection, and asks first when a transaction is open on it. */
@Composable
fun rememberEnding(): (unfinished: Boolean, end: () -> Unit) -> Unit {
    var waiting by remember { mutableStateOf<(() -> Unit)?>(null) }
    waiting?.let { end -> Confirm(t(R.string.disconnect_question), t(R.string.disconnect), t(R.string.close_unfinished), { waiting = null }, end) }
    return { unfinished, end -> if (unfinished) waiting = end else end() }
}

fun Connector.show(server: Server, link: Link) = nav.go(Route.OfServer(server.id, link))

/** Everything about a saved server, or about a new one. */
@Composable
fun ServerForm(start: Server) {
    val app = LocalApp.current
    val nav = LocalNav.current
    val connector = LocalConnector.current
    val saved by app.store.saved.collectAsState()
    var server by remember { mutableStateOf(start) }
    val before = remember { start.secret?.let(app.vault::open).orEmpty() }
    var password by remember { mutableStateOf(before) }
    var keep by remember { mutableStateOf(start.id.isEmpty() || start.secret != null) }
    var tried by remember { mutableStateOf(false) }
    var newGroup by remember { mutableStateOf(false) }
    val address = Address.parse(server.address)
    val ending = rememberEnding()

    fun save(then: (Server) -> Unit = {}) {
        tried = true
        if (address == null || server.user.isBlank()) return
        val new = server.copy(
            id = server.id.ifEmpty { UUID.randomUUID().toString() }, name = server.name.trim(), address = server.address.trim(), user = server.user.trim(), database = server.database.trim(),
            certificate = server.certificate.trim(), secret = if (keep && password.isNotEmpty()) app.vault.seal(password) else null,
        )
        // The open connection still uses what it was opened with. Only what the app alone knows can change under it.
        val same = new.copy(name = start.name, group = start.group, secret = start.secret) == start && password == before
        ending(!same && app.unfinished(new.id)) {
            app.store.change(new)
            if (!same) app.disconnect(new.id)
            nav.drop(new.id::owns)
            nav.back()
            then(new)
        }
    }
    Page(t(if (start.id.isEmpty()) R.string.add_server else R.string.edit_server), actions = { TextButton({ save() }) { Text(t(R.string.save)) } }) { bars ->
        Scrolling(Modifier.padding(bars).imePadding()) {
            Field(
                t(R.string.server), server.address,
                { text ->
                    val pasted = if ('=' in text) parseConnection(text) else null
                    if (pasted == null) server = server.copy(address = text, pin = "")
                    else {
                        server = pasted.first.copy(id = server.id, name = server.name, group = server.group)
                        pasted.second?.let { password = it }
                    }
                },
                hint = t(R.string.server_hint), wrong = if (tried && address == null) t(R.string.error_address) else null,
            )
            Field(t(R.string.user), server.user, { server = server.copy(user = it) }, hint = t(R.string.user_hint), wrong = if (tried && server.user.isBlank()) t(R.string.error_user) else null)
            Password(t(R.string.password), password, { password = it })
            SwitchRow(t(R.string.remember_password), keep, t(R.string.remember_password_hint)) { keep = it }
            Field(t(R.string.database), server.database, { server = server.copy(database = it) }, hint = t(R.string.database_hint))
            Heading(t(R.string.encryption))
            ChoiceRow(t(R.string.encrypt), server.encrypt, listOf(Encrypt.MANDATORY to t(R.string.encrypt_mandatory), Encrypt.STRICT to t(R.string.encrypt_strict), Encrypt.OPTIONAL to t(R.string.encrypt_optional))) { server = server.copy(encrypt = it) }
            if (server.encrypt != Encrypt.STRICT) SwitchRow(t(R.string.trust_certificate), server.trust, t(R.string.trust_certificate_hint)) { server = server.copy(trust = it) }
            if (server.pin.isNotEmpty()) ItemRow(t(R.string.trusted_certificate), server.pin, trailing = { TextButton({ server = server.copy(pin = "") }) { Text(t(R.string.forget)) } })
            Field(t(R.string.certificate_name), server.certificate, { server = server.copy(certificate = it) }, hint = t(R.string.certificate_name_hint))
            Heading(t(R.string.more_options))
            Field(t(R.string.name), server.name, { server = server.copy(name = it) }, hint = t(R.string.name_hint), keyboard = KeyboardType.Text)
            ChoiceRow(t(R.string.group), server.group, listOf(null to t(R.string.no_group)) + saved.groups.map { it.id to it.name } + ("" to t(R.string.new_group))) { if (it == "") newGroup = true else server = server.copy(group = it) }
            SwitchRow(t(R.string.read_only), server.readOnly, t(R.string.read_only_hint)) { server = server.copy(readOnly = it) }
            ChoiceRow(t(R.string.patience), server.seconds, listOf(15, 30, 60, 120).map { it to t(R.string.seconds, it) }) { server = server.copy(seconds = it) }
            Button(
                { save { new -> connector.open(new, password.ifEmpty { null }) { connector.show(new, it) } } },
                Modifier.fillMaxWidth().padding(16.dp),
            ) { Text(t(R.string.save_and_connect)) }
        }
    }
    if (newGroup) Prompt(t(R.string.new_group), "", t(R.string.save), { newGroup = false }) { name ->
        val group = Group(UUID.randomUUID().toString(), name, saved.groups.size % GROUP_COLORS.size)
        app.store.change { copy(groups = groups + group) }
        server = server.copy(group = group.id)
    }
}
