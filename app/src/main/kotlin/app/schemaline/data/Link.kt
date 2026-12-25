package app.schemaline.data

import app.schemaline.sql.quote
import app.schemaline.tds.Address
import app.schemaline.tds.Connection
import app.schemaline.tds.Listener
import app.schemaline.tds.Login
import app.schemaline.tds.SqlError
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** After this long without an answer a phone may have changed its network, and the connection is tried first. */
private const val STALE_NS = 15_000_000_000L

/** Azure has no USE; every database needs a connection of its own. */
private const val NO_USE = 40508

/** Runs blocking work on the connection. When the caller gives up, the server is told to stop. */
suspend fun <T> Connection.work(work: Connection.() -> T): T = coroutineScope {
    val result = async(Dispatchers.IO) { work() }
    try {
        result.await()
    } catch (e: CancellationException) {
        withContext(NonCancellable + Dispatchers.IO) { runCatching { cancel() } }
        throw e
    }
}

/** Whether the server still answers. Blocks for a few seconds at most. */
fun Connection.alive(): Boolean {
    if (closed) return false
    if (System.nanoTime() - heard < STALE_NS) return true
    val before = patience
    return try {
        patience = 4000
        execute("SELECT 1", object : Listener {})
        patience = before
        true
    } catch (_: IOException) {
        false
    }
}

fun Connection.enter(database: String) {
    // On some servers Sales and sales are two databases.
    if (this.database == database) return
    var error: SqlError? = null
    execute("USE ${quote(database)}", object : Listener {
        override fun message(message: app.schemaline.tds.Message) { if (message.error) error = SqlError(message) }
    })
    error?.let { throw it }
}

/** Brings the connection into [database]. Where the server cannot do that, a new one takes its place. */
fun Login.move(connection: Connection, database: String): Connection = try {
    connection.apply { enter(database) }
} catch (e: SqlError) {
    // The end of the connection would undo an open transaction.
    if (e.said.number != NO_USE || connection.inTransaction) throw e
    connection.close()
    Connection.open(copy(database = database))
}

/** Opens a connection that is in [database]. */
fun Login.open(database: String): Connection {
    // The database of the login stays the way in, because the user may not be welcome in the first one of the server.
    val connection = Connection.open(this)
    if (database.isEmpty()) return connection
    try {
        return move(connection, database)
    } catch (e: SqlError) {
        connection.close()
        throw e
    }
}

fun Server.login(password: String): Login {
    val address = Address.parse(address) ?: throw IOException("\"$address\" is not the address of a server")
    return Login(address.host, address.port, address.instance, user, password, database, encrypt, trust, certificate, pin, readOnly, seconds)
}

/** A server that is open for looking around. The queries have connections of their own. */
class Link(val login: Login, first: Connection) {
    private val one = Mutex()
    private var connection = first
    val version = first.version

    /** The database where the server puts this user first. */
    val home = first.database

    /** Runs reads or changes in a [database], one after the other. A connection that has died is opened again before that. */
    suspend fun <T> ask(database: String = "", work: Connection.() -> T): T = one.withLock {
        withContext(Dispatchers.IO) {
            if (!connection.alive()) connection = login.open(database.ifEmpty { home })
            else if (database.isNotEmpty()) connection = login.move(connection, database)
            connection.patience = 45_000
        }
        connection.work(work)
    }

    fun close() = connection.close()
}
