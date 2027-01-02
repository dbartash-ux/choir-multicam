package org.choirmulticam.sync

import org.choirmulticam.capture.CaptureConfig
import org.choirmulticam.session.ManifestDevice
import org.choirmulticam.session.ManifestTake
import org.json.JSONObject

enum class HostPhase { IDLE, ARMED, RECORDING, STOPPING, STOPPED }

/** What the host knows about one client phone. */
data class Participant(
    val deviceId: String,
    val label: String = "",
    val position: String = "",
    val ready: Boolean = false,
    val hostOffsetMs: Double? = null,
    val rttMs: Double? = null,
    val startedNanos: Long? = null,
    val stopped: Boolean = false,
    val take: JSONObject? = null,
    val sizeBytes: Long = 0,
    val durationMs: Long = 0,
)

/** An outbound message: [deviceId] null means "to every participant". */
data class Outbound(val deviceId: String?, val text: String)

data class HostMarker(val label: String, val kind: String, val hostEpochMs: Long)

/**
 * The host's session logic, deliberately free of sockets and clocks: every
 * method takes the timestamps it needs and returns the messages to send. That
 * makes the Phase 2 choreography unit-testable before any phone talks to
 * another.
 *
 * Phase order: IDLE -> ARMED -> RECORDING -> STOPPING -> STOPPED.
 */
class HostSession(
    val sessionId: String,
    val hostDeviceId: String,
    val startLeadNs: Long = 3_000_000_000L,
) {

    private val members = LinkedHashMap<String, Participant>()

    var phase: HostPhase = HostPhase.IDLE
        private set

    /** The host-clock instant every phone should start recording at. */
    var t0HostNanos: Long? = null
        private set

    private val markers = mutableListOf<HostMarker>()

    val participants: List<Participant> get() = members.values.toList()
    val songMarkers: List<HostMarker> get() = markers.toList()
    val allReady: Boolean get() = members.isNotEmpty() && members.values.all { it.ready }
    val allStopped: Boolean get() = members.isNotEmpty() && members.values.all { it.stopped }

    /** True when every phone that ever joined has reported its take. A host
     *  recording alone (no phones joined) counts as complete once STOPPING. */
    private val everyoneReported: Boolean get() = members.values.all { it.stopped }

    // ---- inbound ---------------------------------------------------------

    fun onHello(deviceId: String, label: String, position: String): List<Outbound> {
        val known = members[deviceId]
        members[deviceId] = (known ?: Participant(deviceId)).copy(
            label = label.ifEmpty { known?.label ?: "" },
            position = position.ifEmpty { known?.position ?: "" },
        )
        val ack = Protocol.encode(
            Msg.HELLO_ACK,
            JSONObject()
                .put("sessionId", sessionId)
                .put("role", "client")
                .put("clockSyncRequired", true),
        )
        return listOf(Outbound(deviceId, ack))
    }

    /** Client pinged at [t1ClientNs]; we stamp it at [t2HostNs] and reply at [t3HostNs]. */
    fun onPing(deviceId: String, t1ClientNs: Long, t2HostNs: Long, t3HostNs: Long): List<Outbound> =
        listOf(Outbound(deviceId, Protocol.pong(t1ClientNs, t2HostNs, t3HostNs)))

    fun onArmAck(deviceId: String, ready: Boolean, hostOffsetMs: Double?, rttMs: Double?) {
        val p = members[deviceId] ?: return
        members[deviceId] = p.copy(ready = ready, hostOffsetMs = hostOffsetMs, rttMs = rttMs)
    }

    fun onStarted(deviceId: String, elapsedRealtimeNanos: Long) {
        val p = members[deviceId] ?: return
        members[deviceId] = p.copy(startedNanos = elapsedRealtimeNanos)
    }

    fun onStopped(deviceId: String, take: JSONObject, sizeBytes: Long, durationMs: Long) {
        val p = members[deviceId] ?: return
        members[deviceId] = p.copy(stopped = true, take = take, sizeBytes = sizeBytes, durationMs = durationMs)
    }

    fun onDisconnected(deviceId: String) {
        val p = members[deviceId] ?: return
        members[deviceId] = p.copy(ready = false)
    }

    // ---- operator commands ------------------------------------------------

    /** Ask every client to pre-warm its camera. Allowed from IDLE and STOPPED. */
    fun arm(): List<Outbound> {
        if (phase == HostPhase.RECORDING || phase == HostPhase.STOPPING) return emptyList()
        phase = HostPhase.ARMED
        t0HostNanos = null
        for ((id, p) in members) {
            members[id] = p.copy(ready = false, startedNanos = null, stopped = false, take = null)
        }
        val config = CaptureConfig()
        val msg = Protocol.encode(
            Msg.ARM,
            JSONObject()
                .put("sessionId", sessionId)
                .put(
                    "config",
                    JSONObject()
                        .put("width", config.width)
                        .put("height", config.height)
                        .put("fps", config.fps)
                        .put("bitrateBps", config.bitrateBps),
                ),
        )
        return members.keys.map { Outbound(it, msg) }
    }

    /** Fix `t0` a lead time in the future and tell everyone. */
    fun start(nowHostNs: Long): List<Outbound> {
        if (phase != HostPhase.ARMED) return emptyList()
        val t0 = nowHostNs + startLeadNs
        t0HostNanos = t0
        phase = HostPhase.RECORDING
        return members.keys.map { Outbound(it, Protocol.start(t0)) }
    }

    fun mark(label: String, kind: String, hostEpochMs: Long): List<Outbound> {
        if (phase != HostPhase.RECORDING) return emptyList()
        markers += HostMarker(label, kind, hostEpochMs)
        val msg = Protocol.encode(
            Msg.MARK,
            JSONObject().put("label", label).put("kind", kind).put("hostEpochMs", hostEpochMs),
        )
        return members.keys.map { Outbound(it, msg) }
    }

    fun stop(nowHostNs: Long): List<Outbound> {
        if (phase != HostPhase.RECORDING) return emptyList()
        phase = HostPhase.STOPPING
        return members.keys.map { Outbound(it, Protocol.stop(nowHostNs)) }
    }

    /** Move to STOPPED once every participant has reported its take. */
    fun complete(): Boolean {
        if (phase == HostPhase.STOPPING && everyoneReported) {
            phase = HostPhase.STOPPED
            return true
        }
        return false
    }

    // ---- manifest ---------------------------------------------------------

    /** Manifest entries for the clients that reported a take. */
    fun manifestDevices(): List<ManifestDevice> = members.values.mapNotNull { p ->
        val take = p.take ?: return@mapNotNull null
        val position = take.optJSONObject("position")
        ManifestDevice(
            deviceId = p.deviceId,
            label = take.optString("deviceLabel").ifEmpty { p.label.ifEmpty { "android" } },
            role = "client",
            positionLabel = position?.optString("label").orEmpty()
                .ifEmpty { p.position.ifEmpty { "unknown" } },
            positionNote = position?.optString("note")?.takeIf { it.isNotEmpty() },
            takes = listOf(
                ManifestTake(
                    takeId = take.optString("takeId"),
                    file = take.optString("file").ifEmpty { "clip.mp4" },
                    sizeBytes = p.sizeBytes,
                    durationMs = p.durationMs,
                ),
            ),
        )
    }
}
