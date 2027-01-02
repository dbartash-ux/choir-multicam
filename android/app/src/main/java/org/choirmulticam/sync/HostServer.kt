package org.choirmulticam.sync

import org.choirmulticam.core.Clock
import java.net.ServerSocket
import kotlin.concurrent.thread

/**
 * TCP side of the host's control channel: accepts the client phones, turns
 * their lines into [HostSession] calls and writes the session's outbound
 * messages back.
 *
 * Sockets + the pure state machine only — no Android types — so the whole
 * host<->client conversation is testable over loopback (see HostServerClientTest).
 */
class HostServer(
    private val session: HostSession,
    private val port: Int = CONTROL_PORT,
    private val nowNs: () -> Long = { Clock.elapsedRealtimeNanos() },
    private val log: (String) -> Unit = {},
    private val onSessionComplete: () -> Unit = {},
) {

    private var server: ServerSocket? = null
    private val connections = LinkedHashMap<String, LineConnection>()

    /** Binds and starts accepting connections; returns the port actually bound. */
    fun bind(): Int {
        val socket = LineTransport.listen(port) { conn -> onAccept(conn) }
        server = socket
        return socket.localPort
    }

    fun close() {
        runCatching { server?.close() }
        server = null
        synchronized(connections) {
            connections.values.forEach { it.close() }
            connections.clear()
        }
    }

    // ---- operator side -----------------------------------------------------

    /** @return number of ARM messages actually sent. */
    fun arm(): Int = dispatch(session.arm())

    /** Fixes `t0` a lead time ahead and tells the phones. Null if not armed. */
    fun start(): Long? {
        if (session.phase != HostPhase.ARMED) return null
        val outgoing = session.start(nowNs())
        dispatch(outgoing)
        // Null only when the session was not armed; a host with no client
        // phones still gets a t0 (it records alone).
        return session.t0HostNanos
    }

    fun mark(label: String, kind: String, hostEpochMs: Long): Int =
        dispatch(session.mark(label, kind, hostEpochMs))

    fun stop(): Int {
        val sent = dispatch(session.stop(nowNs()))
        // A solo host (no client phones joined) has nobody to report a take, so
        // the session completes as soon as STOP is dispatched; with clients,
        // complete() runs when the last STOPPED arrives.
        if (session.complete()) {
            log("session complete (no client phones)")
            onSessionComplete()
        }
        return sent
    }

    // ---- inbound -----------------------------------------------------------

    private fun onAccept(conn: LineConnection) {
        thread(isDaemon = true, name = "choir-host-conn") {
            var deviceId: String? = null
            try {
                while (true) {
                    val line = conn.readLine() ?: break
                    deviceId = handleLine(conn, deviceId, line)
                }
            } catch (t: Throwable) {
                log("connection error: $t")
            } finally {
                val id = deviceId
                if (id != null) {
                    val stillCurrent = synchronized(connections) {
                        if (connections[id] === conn) connections.remove(id) else null
                    }
                    if (stillCurrent != null) {
                        session.onDisconnected(id)
                        log("disconnected $id")
                    }
                }
                conn.close()
            }
        }
    }

    private fun handleLine(conn: LineConnection, known: String?, line: String): String? {
        val env = runCatching { Protocol.decode(line) }.getOrElse {
            log("bad frame ignored: $line")
            return known
        }
        val deviceId = known ?: env.optStr("deviceId") ?: ""

        when (env.type) {
            Msg.HELLO -> {
                val id = env.str("deviceId")
                synchronized(connections) { connections[id] = conn }
                val replies = session.onHello(
                    deviceId = id,
                    label = env.optStr("deviceLabel") ?: "",
                    position = env.optStr("position") ?: "",
                )
                replies.forEach { reply -> runCatching { conn.send(reply.text) } }
                log("hello $id")
                return id
            }

            Msg.PING -> {
                val t2 = nowNs()
                val replies = session.onPing(deviceId, env.long("t1"), t2, nowNs())
                replies.forEach { reply -> runCatching { conn.send(reply.text) } }
            }

            Msg.ARM_ACK -> session.onArmAck(
                deviceId = deviceId,
                ready = env.bool("ready"),
                hostOffsetMs = env.optDouble("hostOffsetMs"),
                rttMs = env.optDouble("rttMs"),
            )

            Msg.STARTED -> session.onStarted(deviceId, env.long("elapsedRealtimeNanosAtStart"))

            Msg.STOPPED -> {
                val take = env.json().optJSONObject("take")
                if (take == null) {
                    log("STOPPED without a take from $deviceId")
                } else {
                    session.onStopped(
                        deviceId = deviceId,
                        take = take,
                        sizeBytes = env.optLong("sizeBytes") ?: 0L,
                        durationMs = env.optLong("durationMs") ?: 0L,
                    )
                    if (session.complete()) {
                        log("session complete")
                        onSessionComplete()
                    }
                }
            }

            Msg.ERROR -> log("client error from $deviceId: ${env.optStr("message")}")

            else -> log("unhandled ${env.type} from $deviceId")
        }
        return known
    }

    private fun dispatch(outgoing: List<Outbound>): Int {
        var sent = 0
        for (out in outgoing) {
            val targets = if (out.deviceId == null) {
                synchronized(connections) { connections.values.toList() }
            } else {
                listOfNotNull(synchronized(connections) { connections[out.deviceId] })
            }
            for (conn in targets) {
                runCatching { conn.send(out.text) }.onSuccess { sent++ }.onFailure { log("send failed: $it") }
            }
        }
        return sent
    }
}
