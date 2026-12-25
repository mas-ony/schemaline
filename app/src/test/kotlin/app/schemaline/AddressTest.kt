package app.schemaline

import app.schemaline.tds.Address
import app.schemaline.tds.Connection
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AddressTest {
    private fun parts(text: String) = Address.parse(text)?.let { listOf(it.host, it.instance, it.port) }

    @Test fun readsWhatPeopleWrite() {
        assertEquals(listOf("db.example.com", "", null), parts(" db.example.com "))
        assertEquals(listOf("192.168.1.5", "", 14330), parts("192.168.1.5,14330"))
        assertEquals(listOf("192.168.1.5", "", 14330), parts("192.168.1.5:14330"))
        assertEquals(listOf("shop", "SQLEXPRESS", null), parts("shop\\SQLEXPRESS"))
        assertEquals(listOf("shop", "", null), parts("shop\\mssqlserver"))
        assertEquals(listOf("x.database.windows.net", "", 1433), parts("tcp:x.database.windows.net, 1433"))
        assertEquals(listOf("fe80::1", "", null), parts("fe80::1"))
        assertEquals(listOf("::1", "", 1433), parts("[::1],1433"))
        for (wrong in listOf("", "a b", "host,99999", "host,", "a\\b\\c")) assertNull(wrong, parts(wrong))
    }

    @Test fun asksForThePortOfAnInstance() = DatagramSocket(0, InetAddress.getLoopbackAddress()).use { browser ->
        thread {
            repeat(2) { round ->
                val question = DatagramPacket(ByteArray(64), 64).also(browser::receive)
                val name = String(question.data, 1, question.length - 2)
                val data = "ServerName;SHOP;InstanceName;$name;IsClustered;No;Version;16.0.1000.6;${if (round == 0) "tcp;51433;" else "np;\\\\SHOP\\pipe;"};".toByteArray()
                val answer = byteArrayOf(5, data.size.toByte(), 0) + data
                browser.send(DatagramPacket(answer, answer.size, question.socketAddress))
            }
        }
        assertEquals(51433, Connection.instancePort("127.0.0.1", "SQLEXPRESS", browser.localPort))
        assertThrows(IOException::class.java) { Connection.instancePort("127.0.0.1", "PIPES", browser.localPort) }
        assertThrows(IOException::class.java) { Connection.instancePort("127.0.0.1", "SILENT", browser.localPort, 50) }
        Unit
    }
}
