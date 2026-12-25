package app.schemaline.tds

import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.TimeZone
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedTrustManager

/** OPTIONAL protects only the sign-in, unless the server asks for more. STRICT is TDS 8, for SQL Server 2022 and later. */
@kotlinx.serialization.Serializable
enum class Encrypt { OPTIONAL, MANDATORY, STRICT }

/** Where a server is and how to sign in there. */
data class Login(
    val host: String,
    val port: Int? = null,
    val instance: String = "",
    val user: String,
    val password: String,
    val database: String = "",
    val encrypt: Encrypt = Encrypt.MANDATORY,
    /** Accept any certificate. */
    val trust: Boolean = false,
    /** The name in the certificate, when it is not [host]. */
    val certificate: String = "",
    /** The [print] of a certificate that is good although nobody has signed it. */
    val pin: String = "",
    val readOnly: Boolean = false,
    val seconds: Int = 30,
)

/** What the server says about a query: an error from level 11 on, otherwise information such as the output of PRINT. */
class Message(val number: Int, val state: Int, val level: Int, val text: String, val procedure: String, val line: Int) {
    val error get() = level > 10
}

class SqlError(val said: Message) : IOException(said.text)

/** Nobody that this phone trusts has signed the certificate of the server, or it is for another name. */
class Untrusted(val certificate: X509Certificate, why: String) : IOException(why)

/** What no other certificate has. */
val X509Certificate.print get() = MessageDigest.getInstance("SHA-256").digest(encoded).joinToString(":") { "%02X".format(it) }

/** What comes back while a query runs, in this order: columns, their rows, and how many there were. */
interface Listener {
    fun columns(columns: List<Column>) {}
    fun row(values: Array<String?>) {}

    /** A statement is done; [count] is the number of rows that it sent or changed, if it counts them. */
    fun done(count: Long?) {}
    fun message(message: Message) {}

    /** A value was longer than [VALUE_LIMIT]. */
    fun cut() {}
}

/** The parts of what people write as the name of a server: `host`, `host,1433`, `host\instance` or `tcp:host,1433`. */
class Address(val host: String, val instance: String, val port: Int?) {
    companion object {
        private val FORM = Regex("""(?:tcp:)?(?:\[([^]]+)]|((?:[0-9a-fA-F]*:){2,}[0-9a-fA-F.]*)|([^\\,:\s\[\]]+))(?:\\([^\\,\s]+))?(?:\s*[,:]\s*(\d{1,5}))?""", RegexOption.IGNORE_CASE)

        fun parse(text: String): Address? {
            val (six, bare, name, instance, port) = (FORM.matchEntire(text.trim()) ?: return null).destructured
            val number = port.toIntOrNull()
            if (number != null && number !in 1..65535) return null
            return Address(six + bare + name, if (instance.equals("MSSQLSERVER", true)) "" else instance, number)
        }
    }
}

/**
 * A connection to SQL Server that speaks TDS, its open protocol
 * (https://learn.microsoft.com/openspecs/windows_protocols/ms-tds). All calls block; only [cancel] and [close] may
 * come from another thread than the one that waits for an answer.
 */
class Connection private constructor(private val wire: Wire) : AutoCloseable {
    var database = ""
        private set

    /** The version of the server, such as 16.0.4135. */
    var version = ""
        private set
    val major get() = version.substringBefore('.').toIntOrNull() ?: 0

    @Volatile var closed = false
        private set

    /** How long one answer may stay silent, in milliseconds; 0 waits for ever. After that the connection ends. */
    var patience by wire::patience

    /** When the server answered last, on the clock of [System.nanoTime]. */
    @Volatile var heard = System.nanoTime()
        private set
    private var transaction = 0L
    private var collation = byteArrayOf(0x09, 0x04, 0xD0.toByte(), 0x00, 0x34)
    private var columns = emptyList<Column>()
    private var types = emptyList<Type>()
    private var route: Pair<String, Int>? = null

    private val lock = Any()
    private var busy = false
    private var stopping = false

    /** Whether a transaction is open that the user has not ended. */
    val inTransaction get() = transaction != 0L

    /** Runs a batch. Gives false when [cancel] stopped it. Errors in the SQL go to [out]; only a lost connection throws. */
    fun execute(sql: String, out: Listener) = request(BATCH, Pack().headers(transaction).chars(sql), out)

    /** Runs one statement in which @p1, @p2 and so on stand for the [values]. */
    fun execute(sql: String, values: List<String?>, out: Listener): Boolean {
        val pack = Pack().headers(transaction).short(0xFFFF).short(SP_EXECUTESQL).short(0)
        fun text(value: String?) {
            pack.byte(0).byte(0).byte(0xE7).short(0xFFFF).write(collation)
            if (value == null) pack.long(-1L)
            else {
                pack.long(value.length * 2L)
                if (value.isNotEmpty()) pack.int(value.length * 2).chars(value)
                pack.int(0)
            }
        }
        text(sql)
        if (values.isNotEmpty()) text(values.indices.joinToString { "@p${it + 1} nvarchar(max)" })
        values.forEach(::text)
        return request(RPC, pack, out)
    }

    /** The rows of a short query. An error in it is thrown as a [SqlError]. */
    fun rows(sql: String, vararg values: String?): List<Array<String?>> {
        val rows = ArrayList<Array<String?>>()
        var error: Message? = null
        val out = object : Listener {
            override fun row(values: Array<String?>) { rows += values }
            override fun message(message: Message) { if (message.error && error == null) error = message }
        }
        if (values.isEmpty()) execute(sql, out) else execute(sql, values.asList(), out)
        error?.let { throw SqlError(it) }
        return rows
    }

    /** Asks the server to stop what runs now. */
    fun cancel() = synchronized(lock) {
        if (busy && !stopping) {
            stopping = true
            wire.send(ATTENTION, ByteArray(0))
        }
    }

    override fun close() {
        closed = true
        wire.close()
    }

    private fun request(type: Int, pack: Pack, out: Listener): Boolean = guard {
        synchronized(lock) {
            stopping = false
            wire.send(type, pack.toByteArray())
            busy = true
        }
        answer(out).also { heard = System.nanoTime() }
    }

    /** After a failure in the middle of an answer nobody knows what the next byte means, so the connection ends. */
    private inline fun <T> guard(work: () -> T): T = try {
        work()
    } catch (e: Throwable) {
        close()
        throw e
    }

    private fun answer(out: Listener): Boolean {
        val cut = out::cut
        var table = false
        while (true) when (val token = wire.byte()) {
            0x81 -> {
                describe()
                table = true
                out.columns(columns)
            }
            0xD1 -> out.row(Array(types.size) { read(types[it], cut) })
            0xD2 -> { // a row that says in front which values are NULL
                val nulls = wire.bytes((types.size + 7) / 8)
                out.row(Array(types.size) { if (nulls[it / 8].toInt() shr it % 8 and 1 == 1) null else read(types[it], cut) })
            }
            0xFD, 0xFE, 0xFF -> {
                val status = wire.short()
                val command = wire.short()
                val count = wire.long()
                if (status and DONE_STOPPED != 0) {
                    synchronized(lock) { busy = false }
                    return false
                }
                // The server counts a row for SET @x = 1, too, although nobody gets one.
                if (token != 0xFE) out.done(if (status and DONE_COUNT != 0 && (table || command != SELECT)) count else null)
                table = false
                // When a stop is on its way, the server still confirms it after the end of the answer.
                if (status and DONE_MORE == 0) synchronized(lock) {
                    if (!stopping) {
                        busy = false
                        return true
                    }
                }
            }
            0xAA, 0xAB -> {
                wire.short()
                val number = wire.int()
                val state = wire.byte()
                val level = wire.byte()
                val text = wire.text(long = true)
                wire.text()
                out.message(Message(number, state, level, text, wire.text(), wire.int()))
            }
            0xE3 -> change(ByteBuffer.wrap(wire.bytes(wire.short())).order(ByteOrder.LITTLE_ENDIAN))
            0xAD -> {
                val data = wire.bytes(wire.short())
                val at = data.size - 4
                version = "${data[at]}.${data[at + 1]}.${(data[at + 2].toInt() and 255 shl 8) or (data[at + 3].toInt() and 255)}"
            }
            0x79 -> wire.int()
            0xAC -> { // the value of an output parameter
                wire.short()
                wire.text()
                wire.skip(7)
                Type.read(wire).read(wire) {}
            }
            0xAE -> while (wire.byte() != 0xFF) wire.skip(wire.int().toLong())
            0xA4, 0xA5, 0xA9 -> wire.skip(wire.short().toLong())
            0xE4, 0xEE -> wire.skip(wire.int().toLong())
            else -> throw IOException("The server sent something that this app does not know (0x${token.toString(16)})")
        }
    }

    private fun read(type: Type, cut: () -> Unit) = type.read(wire, cut)?.let(type::text)

    private fun describe() {
        val count = wire.short()
        val types = ArrayList<Type>()
        columns = List(if (count == 0xFFFF) 0 else count) {
            wire.int()
            val flags = wire.short()
            val type = Type.read(wire)
            types += type
            if (type.old) repeat(wire.byte()) { wire.text(long = true) } // the table that it comes from
            Column(wire.text(), type.name, type.kind, flags and 1 == 1)
        }
        this.types = types
    }

    private fun change(data: ByteBuffer) {
        fun text() = String(ByteArray((data.get().toInt() and 255) * 2).also(data::get), Charsets.UTF_16LE)
        when (data.get().toInt()) {
            1 -> database = text()
            4 -> wire.packetSize = text().toIntOrNull() ?: wire.packetSize
            7 -> if (data.get().toInt() == 5) data.get(collation)
            8 -> if (data.get().toInt() == 8) transaction = data.getLong()
            9, 10, 12, 17 -> transaction = 0
            20 -> {
                data.getShort()
                data.get()
                val port = data.getShort().toInt() and 0xFFFF
                route = String(ByteArray(data.getShort() * 2).also(data::get), Charsets.UTF_16LE) to port
            }
        }
    }

    private fun signIn(login: Login, host: String, change: String?) {
        val checker = Checker(login.trust && login.encrypt != Encrypt.STRICT, login.pin)
        fun secure(protocols: Array<String>?) {
            val engine = checker.engine(login.certificate.ifBlank { host }, protocols)
            try {
                wire.secure(engine, inPackets = protocols != null)
            } catch (e: SSLException) {
                throw checker.failure ?: e
            } catch (e: EOFException) {
                throw if (protocols == null) IOException("The server closed the connection. Strict encryption needs SQL Server 2022 or later with a certificate of its own.") else e
            }
        }
        if (login.encrypt == Encrypt.STRICT) secure(null)
        wire.send(PRELOGIN, hello(login.encrypt != Encrypt.OPTIONAL))
        val encryption = encryptionOf(wire.whole())
        var whole = true
        if (login.encrypt != Encrypt.STRICT) {
            // Without TLS anyone on the way could read the password.
            if (encryption == ENCRYPT_IMPOSSIBLE) throw IOException("This server cannot encrypt, so the password was not sent")
            whole = login.encrypt == Encrypt.MANDATORY || encryption != ENCRYPT_OFF
            if (!whole) checker.lenient = true
            // shortcut: servers without TLS 1.2 (SQL Server 2014 and older without updates) cannot be used.
            secure(arrayOf("TLSv1.2"))
        }
        wire.send(LOGIN, letter(login, host, change))
        if (!whole) wire.plain()
        var error: Message? = null
        busy = true
        answer(object : Listener {
            override fun message(message: Message) { if (message.error && error == null) error = message }
        })
        error?.let { if (version.isEmpty()) throw SqlError(it) }
        if (version.isEmpty()) throw IOException("The server did not accept the sign-in")
    }

    companion object {
        private const val SP_EXECUTESQL = 10
        private const val DONE_MORE = 0x1
        private const val DONE_COUNT = 0x10
        private const val DONE_STOPPED = 0x20
        private const val SELECT = 0xC1
        private const val ENCRYPT_OFF = 0
        private const val ENCRYPT_IMPOSSIBLE = 2
        private const val PACKET = 8000

        /** Signs in. With [change] the password becomes that one, which is the only way in when the old one has expired. */
        fun open(login: Login, change: String? = null): Connection {
            var host = login.host
            var port = login.port ?: if (login.instance.isEmpty()) 1433 else instancePort(host, login.instance)
            repeat(4) {
                val socket = connect(host, port, login.seconds * 1000)
                val connection = Connection(Wire(socket))
                val (next, nextPort) = connection.guard {
                    connection.wire.patience = login.seconds * 1000
                    connection.signIn(login, host, change)
                    connection.wire.patience = 0
                    connection.route ?: return connection
                }
                connection.close()
                host = next
                port = nextPort
            }
            throw IOException("The servers keep sending this app from one to the next")
        }

        /** Tries every address that the name stands for. */
        private fun connect(host: String, port: Int, patience: Int): Socket {
            var failure: IOException? = null
            for (address in InetAddress.getAllByName(host)) {
                val socket = Socket()
                try {
                    socket.tcpNoDelay = true
                    socket.keepAlive = true
                    socket.connect(InetSocketAddress(address, port), patience)
                    return socket
                } catch (e: IOException) {
                    socket.close()
                    failure = e
                }
            }
            throw failure!!
        }

        /** Asks the SQL Server Browser of a computer for the port of a named instance. */
        internal fun instancePort(host: String, instance: String, browser: Int = 1434, patience: Int = 2000): Int = DatagramSocket().use { socket ->
            socket.soTimeout = patience
            val question = byteArrayOf(4) + instance.toByteArray() + 0
            val answer = DatagramPacket(ByteArray(2048), 2048)
            repeat(3) {
                try {
                    socket.send(DatagramPacket(question, question.size, InetAddress.getByName(host), browser))
                    socket.receive(answer)
                    val parts = String(answer.data, 0, answer.length, Charsets.ISO_8859_1).split(';')
                    return parts.getOrNull(parts.indexOf("tcp") + 1)?.toIntOrNull() ?: throw IOException("The instance \"$instance\" does not accept connections over TCP")
                } catch (_: SocketTimeoutException) {
                    // It is only one packet, and it can get lost.
                }
            }
            throw IOException("Nobody at \"$host\" knows the port of the instance \"$instance\". Write the port instead: $host,port")
        }

        private fun hello(encrypt: Boolean): ByteArray {
            // What it holds, where, and how long: a version, whether to encrypt, no instance, no thread, no second stream.
            val options = listOf(0 to byteArrayOf(0, 1, 0, 0, 0, 0), 1 to byteArrayOf(if (encrypt) 1 else 0), 2 to byteArrayOf(0), 3 to ByteArray(4), 4 to byteArrayOf(0))
            val out = ByteArrayOutputStream()
            var at = options.size * 5 + 1
            for ((token, data) in options) {
                out.write(byteArrayOf(token.toByte(), (at shr 8).toByte(), at.toByte(), 0, data.size.toByte()))
                at += data.size
            }
            out.write(0xFF)
            for ((_, data) in options) out.write(data)
            return out.toByteArray()
        }

        private fun encryptionOf(hello: ByteArray): Int {
            var i = 0
            while (i + 4 < hello.size && hello[i].toInt() and 255 != 0xFF) {
                val at = (hello[i + 1].toInt() and 255 shl 8) or (hello[i + 2].toInt() and 255)
                if (hello[i].toInt() == 1 && at < hello.size) return hello[at].toInt()
                i += 5
            }
            throw IOException("This is not a SQL Server")
        }

        private fun letter(login: Login, host: String, change: String?): ByteArray {
            val fields = Pack()
            val data = Pack()
            fun field(bytes: ByteArray) {
                fields.short(LETTER_HEAD + data.size()).short(bytes.size / 2)
                data.write(bytes)
            }
            fun text(text: String) = text.take(128).toByteArray(Charsets.UTF_16LE)
            // Not a protection, only what the protocol asks for. TLS protects it.
            fun hidden(text: String) = text(text).map { b -> (((b.toInt() and 15 shl 4) or (b.toInt() shr 4 and 15)) xor 0xA5).toByte() }.toByteArray()
            field(text("Android"))
            field(text(login.user))
            field(hidden(login.password))
            field(text("Schemaline"))
            field(text(host))
            val extension = fields.size()
            fields.int(0)
            field(text("Schemaline"))
            field(text(""))
            field(text(login.database))
            fields.write(ByteArray(6))
            field(ByteArray(0))
            field(ByteArray(0))
            field(if (change == null) ByteArray(0) else hidden(change))
            fields.int(0)
            val at = LETTER_HEAD + data.size()
            data.int(at + 4).byte(0x0A).int(1).byte(1).byte(0xFF) // this app can read UTF-8
            val letter = Pack().int(LETTER_HEAD + data.size()).int(0x74000004).int(PACKET).int(1).int(0).int(0)
                .byte(0xE0).byte(0x03).byte(if (login.readOnly) 0x20 else 0).byte(if (change == null) 0x18 else 0x19)
                .int(-TimeZone.getDefault().rawOffset / 60_000).int(0x0409)
            val places = fields.toByteArray()
            Pack().short(at).short(4).toByteArray().copyInto(places, extension)
            letter.write(places)
            letter.write(data.toByteArray())
            return letter.toByteArray()
        }

        private const val LETTER_HEAD = 94
    }
}

/** Puts numbers and texts together the way TDS wants them. */
private class Pack : ByteArrayOutputStream() {
    fun byte(value: Int) = apply { write(value) }
    fun short(value: Int) = byte(value).byte(value shr 8)
    fun int(value: Int) = short(value).short(value shr 16)
    fun long(value: Long) = int(value.toInt()).int((value shr 32).toInt())
    fun chars(text: String) = apply { write(text.toByteArray(Charsets.UTF_16LE)) }

    /** In front of every request: which transaction it belongs to. */
    fun headers(transaction: Long) = int(22).int(18).short(2).long(transaction).int(1)
}

/** Lets the phone decide about a certificate, and remembers what it did not like. */
private class Checker(var lenient: Boolean, private val pin: String) : X509ExtendedTrustManager() {
    var failure: Untrusted? = null

    fun engine(host: String, protocols: Array<String>?): SSLEngine {
        val engine = SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@Checker), null) }.createSSLEngine(host, 1433)
        engine.useClientMode = true
        if (protocols != null) engine.enabledProtocols = protocols
        engine.sslParameters = engine.sslParameters.apply {
            if (!lenient) endpointIdentificationAlgorithm = "HTTPS"
            // Strict servers want to hear inside TLS what will be spoken.
            if (protocols == null && Build.VERSION.SDK_INT >= 29) applicationProtocols = arrayOf("tds/8.0")
        }
        return engine
    }

    private fun check(chain: Array<X509Certificate>, work: () -> Unit) {
        if (!lenient && chain[0].print != pin) try {
            work()
        } catch (e: CertificateException) {
            failure = Untrusted(chain[0], e.message ?: "The certificate is not trusted")
            throw e
        }
    }

    override fun checkServerTrusted(chain: Array<X509Certificate>, type: String, engine: SSLEngine) = check(chain) { SYSTEM.checkServerTrusted(chain, type, engine) }
    override fun checkServerTrusted(chain: Array<X509Certificate>, type: String, socket: Socket) = check(chain) { SYSTEM.checkServerTrusted(chain, type, socket) }
    override fun checkServerTrusted(chain: Array<X509Certificate>, type: String) = check(chain) { SYSTEM.checkServerTrusted(chain, type) }
    override fun checkClientTrusted(chain: Array<X509Certificate>, type: String, engine: SSLEngine) = throw CertificateException()
    override fun checkClientTrusted(chain: Array<X509Certificate>, type: String, socket: Socket) = throw CertificateException()
    override fun checkClientTrusted(chain: Array<X509Certificate>, type: String) = throw CertificateException()
    override fun getAcceptedIssuers(): Array<X509Certificate> = SYSTEM.acceptedIssuers

    private companion object {
        val SYSTEM = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(null as KeyStore?) }
            .trustManagers.firstNotNullOf { it as? X509ExtendedTrustManager }
    }
}
