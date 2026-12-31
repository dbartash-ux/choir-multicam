package org.choirmulticam.sync

import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.Closeable
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Control-channel framing: **newline-delimited JSON over TCP**, i.e. one
 * [Protocol] message per line. Both ends are this app and the traffic never
 * leaves the LAN, so a WebSocket handshake would buy nothing.
 */
class LineConnection(private val socket: Socket) : Closeable {

    private val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
    private val writer = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), Charsets.UTF_8))
    private val writeLock = Any()

    fun send(text: String) {
        synchronized(writeLock) {
            writer.write(text)
            writer.write("\n")
            writer.flush()
        }
    }

    /** Blocking read of one message; null when the peer closed the connection. */
    fun readLine(): String? = reader.readLine()

    override fun close() {
        runCatching { socket.close() }
    }
}

object LineTransport {

    /** Accept loop on [port] (0 picks a free port — used by tests). */
    fun listen(port: Int, onAccept: (LineConnection) -> Unit): ServerSocket {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(port))
        thread(isDaemon = true, name = "choir-accept-$port") {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (t: Throwable) {
                    break // server closed
                }
                runCatching { socket.tcpNoDelay = true }
                onAccept(LineConnection(socket))
            }
        }
        return server
    }

    fun connect(host: String, port: Int, timeoutMs: Int = 3_000): LineConnection {
        val socket = Socket()
        socket.tcpNoDelay = true
        socket.connect(InetSocketAddress(host, port), timeoutMs)
        return LineConnection(socket)
    }
}
