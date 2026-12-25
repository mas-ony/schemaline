package app.schemaline.tds

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.nio.ByteBuffer
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status

internal const val BATCH = 1
internal const val RPC = 3
internal const val ATTENTION = 6
internal const val LOGIN = 16
internal const val PRELOGIN = 18

private const val HEADER = 8

/** The bytes of one connection: TDS packets on a socket, with TLS in between when it is on. */
internal class Wire(private val socket: Socket) : AutoCloseable {
    private var input: InputStream = socket.getInputStream()
    private var output: OutputStream = socket.getOutputStream()
    var packetSize = 4096

    private var packet = ByteArray(0)
    private var at = 0
    private var end = 0
    private val header = ByteArray(HEADER)

    /** How long to wait for the next packet, in milliseconds; 0 waits for ever. */
    var patience by socket::soTimeout

    fun send(type: Int, data: ByteArray) {
        var from = 0
        var number = 1
        do {
            val size = minOf(data.size - from, packetSize - HEADER)
            val last = from + size == data.size
            val out = ByteArray(HEADER + size)
            out[0] = type.toByte()
            out[1] = if (last) 1 else 0
            out[2] = (out.size shr 8).toByte()
            out[3] = out.size.toByte()
            out[6] = number++.toByte()
            data.copyInto(out, HEADER, from, from + size)
            output.write(out)
            from += size
        } while (!last)
        output.flush()
    }

    private fun next() {
        input.fully(header, HEADER)
        val size = (header[2].toInt() and 255 shl 8 or (header[3].toInt() and 255)) - HEADER
        if (size < 0) throw IOException("This is not a SQL Server")
        if (packet.size < size) packet = ByteArray(size)
        input.fully(packet, size)
        at = 0
        end = size
    }

    fun byte(): Int {
        while (at == end) next()
        return packet[at++].toInt() and 255
    }

    fun short(): Int = byte() or (byte() shl 8)
    fun int(): Int = short() or (short() shl 16)
    fun long(): Long = (int().toLong() and 0xFFFFFFFFL) or (int().toLong() shl 32)

    fun bytes(count: Int): ByteArray = ByteArray(count).also { into(it, 0, count) }

    fun into(target: ByteArray, offset: Int, count: Int) {
        var done = 0
        while (done < count) {
            while (at == end) next()
            val size = minOf(count - done, end - at)
            packet.copyInto(target, offset + done, at, at + size)
            at += size
            done += size
        }
    }

    fun skip(count: Long) {
        var left = count
        while (left > 0) {
            while (at == end) next()
            val size = minOf(left, (end - at).toLong()).toInt()
            at += size
            left -= size
        }
    }

    /** A text whose length in characters comes first, in one byte or two. */
    fun text(long: Boolean = false) = String(bytes((if (long) short() else byte()) * 2), Charsets.UTF_16LE)

    /** Everything that is left of the packet at hand, or the next packet. */
    fun whole(): ByteArray {
        if (at == end) next()
        return bytes(end - at)
    }

    /** Switches TLS on. [inPackets] is how TDS 7 does it: the handshake travels inside packets, and only that. */
    fun secure(engine: SSLEngine, inPackets: Boolean) {
        val tls = Tls(engine, input, output)
        if (inPackets) tls.handshake(::whole) { send(PRELOGIN, it) }
        else tls.handshake(input::some) {
            output.write(it)
            output.flush()
        }
        input = tls.reader
        output = tls.writer
    }

    /** Goes on without TLS, after a login that was the only thing to protect. */
    fun plain() {
        input = socket.getInputStream()
        output = socket.getOutputStream()
    }

    override fun close() = socket.close()
}

private fun InputStream.fully(target: ByteArray, count: Int) {
    var done = 0
    while (done < count) {
        val size = read(target, done, count - done)
        if (size < 0) throw EOFException("The server closed the connection")
        done += size
    }
}

private fun InputStream.some(): ByteArray {
    val buffer = ByteArray(8192)
    val size = read(buffer)
    if (size < 0) throw EOFException("The server closed the connection")
    return buffer.copyOf(size)
}

/** TLS between two streams. One thread may read while another one writes. */
private class Tls(private val engine: SSLEngine, private val input: InputStream, private val output: OutputStream) {
    /** What came and is not decrypted yet, and what is decrypted and not read yet. Both are ready to be read from. */
    private var sealed = ByteBuffer.allocate(engine.session.packetBufferSize).apply { flip() }
    private var open = ByteBuffer.allocate(engine.session.applicationBufferSize).apply { flip() }

    fun handshake(receive: () -> ByteArray, send: (ByteArray) -> Unit) {
        val flight = ByteArrayOutputStream()
        fun flush() {
            if (flight.size() > 0) send(flight.toByteArray())
            flight.reset()
        }
        engine.beginHandshake()
        while (true) when (engine.handshakeStatus) {
            HandshakeStatus.NEED_TASK -> while (true) (engine.delegatedTask ?: break).run()
            HandshakeStatus.NEED_WRAP -> flight.write(wrap(ByteBuffer.allocate(0)))
            HandshakeStatus.FINISHED, HandshakeStatus.NOT_HANDSHAKING, null -> return flush()
            else -> { // NEED_UNWRAP, also under the name that newer Java versions have for it
                flush()
                unwrap(receive)
            }
        }
    }

    private fun wrap(data: ByteBuffer): ByteArray {
        var out = ByteBuffer.allocate(engine.session.packetBufferSize)
        while (true) when (engine.wrap(data, out).status) {
            Status.BUFFER_OVERFLOW -> out = ByteBuffer.allocate(out.capacity() * 2)
            Status.CLOSED -> throw EOFException("The connection is closed")
            else -> return out.array().copyOf(out.position())
        }
    }

    private fun unwrap(receive: () -> ByteArray) {
        while (true) {
            open.compact()
            val result = try {
                engine.unwrap(sealed, open)
            } finally {
                open.flip()
            }
            when (result.status) {
                Status.BUFFER_UNDERFLOW -> {
                    val more = receive()
                    sealed = ByteBuffer.allocate(maxOf(sealed.remaining() + more.size, engine.session.packetBufferSize)).put(sealed).put(more).apply { flip() }
                }
                Status.BUFFER_OVERFLOW -> open = ByteBuffer.allocate(open.capacity() * 2).put(open).apply { flip() }
                Status.CLOSED -> throw EOFException("The server closed the connection")
                else -> return
            }
        }
    }

    val reader = object : InputStream() {
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) < 0) -1 else it[0].toInt() and 255 }

        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            while (!open.hasRemaining()) unwrap { input.some() }
            val size = minOf(length, open.remaining())
            open.get(target, offset, size)
            return size
        }
    }

    val writer = object : OutputStream() {
        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()))

        override fun write(data: ByteArray, offset: Int, length: Int) {
            val left = ByteBuffer.wrap(data, offset, length)
            while (left.hasRemaining()) output.write(wrap(left))
            output.flush()
        }
    }
}
