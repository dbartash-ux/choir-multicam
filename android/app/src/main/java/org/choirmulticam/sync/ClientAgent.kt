package org.choirmulticam.sync

import org.choirmulticam.core.Clock
import org.json.JSONObject
import kotlin.concurrent.thread

/** A command the host sent to this phone. */
sealed class HostCommand {
    data class Arm(val sessionId: String) : HostCommand()
    data class Start(val t0HostNanos: Long) : HostCommand()
    data class Mark(val label: String, val kind: String, val hostEpochMs: Long) : HostCommand()
    object Stop : HostCommand()
    object Disconnected : HostCommand()
}

/**
 * Client side of the control channel: connects to the host, pings it to build a
 * clock estimate, and turns host commands into [HostCommand] callbacks for the
 * recording service.
 *
 * No Android types, so it can be exercised against a real [HostServer] over
 * loopback in a JVM test.
 */
class ClientAgent(
    private val deviceId: String,
    private val deviceLabel: String,
    private val position: String,
    private val nowNs: () -> Long = { Clock.elapsedRealtimeNanos() },
    private val log: (String) -> Unit = {},
) {

    private var connection: LineConnection? = null
    @Volatile private var running = false

    val clock = ClockSync()

    /** offsetMs = hostClock - clientClock from the best sample so far. */
    val estimate: ClockEstimate? get() = clock.estimate()

    /** Client-clock instant that corresponds to a host-clock nanos value. */
    fun clientNanos(hostNanos: Long): Long {
        val offsetMs = clock.estimate()?.offsetMs ?: 0.0
        return hostNanos - (offsetMs * 1_000_000.0).toLong()
    }

    fun connect(host: String, port: Int, onCommand: (HostCommand) -> Unit): Boolean {
        val conn = runCatching { LineTransport.connect(host, port) }.getOrElse {
            log("connect to $host:$port failed: $it")
            return false
        }
        connection = conn
        running = true

        conn.send(
            Protocol.encode(
                Msg.HELLO,
                JSONObject()
                    .put("deviceId", deviceId)
                    .put("deviceLabel", deviceLabel)
                    .put("position", position)
                    .put("protocolVersion", PROTOCOL_VERSION),
            ),
        )

        thread(isDaemon = true, name = "choir-client-read") {
            try {
                while (running) {
                    val line = conn.readLine() ?: break
                    handle(line, onCommand)
                }
            } catch (t: Throwable) {
                log("client read error: $t")
            } finally {
                running = false
                onCommand(HostCommand.Disconnected)
            }
        }

        thread(isDaemon = true, name = "choir-client-ping") {
            while (running) {
                runCatching { conn.send(Protocol.ping(nowNs())) }
                runCatching { Thread.sleep(PING_INTERVAL_MS) }
            }
        }
        return true
    }

    fun disconnect() {
        running = false
        runCatching { connection?.close() }
        connection = null
    }

    // ---- outbound ----------------------------------------------------------

    fun sendArmAck(ready: Boolean, error: String? = null) {
        val payload = JSONObject().put("deviceId", deviceId).put("ready", ready)
        clock.estimate()?.let { est ->
            payload.put("hostOffsetMs", est.offsetMs).put("rttMs", est.rttMs)
        }
        error?.let { payload.put("error", it) }
        send(Protocol.encode(Msg.ARM_ACK, payload))
    }

    fun sendStarted(elapsedRealtimeNanosAtStart: Long) {
        send(
            Protocol.encode(
                Msg.STARTED,
                JSONObject()
                    .put("deviceId", deviceId)
                    .put("elapsedRealtimeNanosAtStart", elapsedRealtimeNanosAtStart),
            ),
        )
    }

    fun sendStopped(take: JSONObject, sizeBytes: Long, durationMs: Long) {
        send(
            Protocol.encode(
                Msg.STOPPED,
                JSONObject()
                    .put("deviceId", deviceId)
                    .put("take", take)
                    .put("sizeBytes", sizeBytes)
                    .put("durationMs", durationMs),
            ),
        )
    }

    fun sendError(code: String, message: String) {
        send(Protocol.encode(Msg.ERROR, JSONObject().put("code", code).put("message", message)))
    }

    private fun send(text: String) {
        val conn = connection ?: return
        runCatching { conn.send(text) }.onFailure { log("send failed: $it") }
    }

    // ---- inbound -----------------------------------------------------------

    private fun handle(line: String, onCommand: (HostCommand) -> Unit) {
        val env = runCatching { Protocol.decode(line) }.getOrElse {
            log("bad frame ignored: $line")
            return
        }
        when (env.type) {
            Msg.HELLO_ACK -> log("joined ${env.optStr("sessionId")}")

            Msg.PONG -> {
                val estimate = clock.add(
                    ClockSample(
                        t1ClientNs = env.long("t1"),
                        t2HostNs = env.long("t2"),
                        t3HostNs = env.long("t3"),
                        t4ClientNs = nowNs(),
                    ),
                )
                if (estimate != null) {
                    log("clock offset=%.2fms rtt=%.2fms".format(estimate.offsetMs, estimate.rttMs))
                }
            }

            Msg.ARM -> onCommand(HostCommand.Arm(env.optStr("sessionId") ?: ""))

            Msg.START -> onCommand(HostCommand.Start(env.long("t0")))

            Msg.MARK -> onCommand(
                HostCommand.Mark(
                    label = env.optStr("label") ?: "",
                    kind = env.optStr("kind") ?: "",
                    hostEpochMs = env.long("hostEpochMs"),
                ),
            )

            Msg.STOP -> onCommand(HostCommand.Stop)

            Msg.ERROR -> log("host error: ${env.optStr("message")}")

            else -> log("unhandled ${env.type}")
        }
    }

    companion object {
        private const val PING_INTERVAL_MS = 500L
    }
}
