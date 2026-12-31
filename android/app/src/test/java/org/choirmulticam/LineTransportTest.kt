package org.choirmulticam

import org.choirmulticam.sync.LineConnection
import org.choirmulticam.sync.LineTransport
import org.choirmulticam.sync.Msg
import org.choirmulticam.sync.Protocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Loopback tests: real sockets, real framing, no Android involved. */
class LineTransportTest {

    @Test
    fun `one message per line round trips over a real socket`() {
        val received = LinkedBlockingQueue<String>()
        val server = LineTransport.listen(0) { conn ->
            thread(isDaemon = true) {
                val line = conn.readLine()
                if (line != null) {
                    received.add(line)
                    conn.send(Protocol.encode(Msg.PONG, JSONObject().put("t1", 7L)))
                }
                conn.close()
            }
        }
        try {
            Socket("127.0.0.1", server.localPort).use { socket ->
                val client = LineConnection(socket)
                client.send(Protocol.encode(Msg.PING, JSONObject().put("t1", 7L)))

                val reply = client.readLine()
                assertNotNull("server sent no reply", reply)
                val envelope = Protocol.decode(reply!!)
                assertEquals(Msg.PONG, envelope.type)
                assertEquals(7L, envelope.long("t1"))
            }

            val first = received.poll(3, TimeUnit.SECONDS)
            assertNotNull("server did not receive the ping", first)
            assertEquals(Msg.PING, Protocol.decode(first!!).type)
        } finally {
            server.close()
        }
    }

    @Test
    fun `messages stay framed when several arrive back to back`() {
        val server = LineTransport.listen(0) { conn ->
            thread(isDaemon = true) {
                while (true) {
                    val line = conn.readLine() ?: break
                    val t1 = Protocol.decode(line).long("t1")
                    conn.send(Protocol.encode(Msg.PONG, JSONObject().put("t1", t1)))
                }
                conn.close()
            }
        }
        try {
            Socket("127.0.0.1", server.localPort).use { socket ->
                val client = LineConnection(socket)
                for (i in 1..5) {
                    client.send(Protocol.encode(Msg.PING, JSONObject().put("t1", i.toLong())))
                }
                for (i in 1..5) {
                    val reply = client.readLine()
                    assertNotNull("missing reply #$i", reply)
                    assertEquals(i.toLong(), Protocol.decode(reply!!).long("t1"))
                }
            }
        } finally {
            server.close()
        }
    }

    @Test
    fun `readLine returns null when the peer goes away`() {
        val server = LineTransport.listen(0) { conn ->
            thread(isDaemon = true) {
                conn.readLine() // swallow the hello
                conn.close()
            }
        }
        try {
            Socket("127.0.0.1", server.localPort).use { socket ->
                val client = LineConnection(socket)
                client.send(Protocol.encode(Msg.HELLO, JSONObject().put("deviceId", "x")))
                assertNull("expected EOF", client.readLine())
            }
        } finally {
            server.close()
        }
    }
}
