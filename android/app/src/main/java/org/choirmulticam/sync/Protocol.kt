package org.choirmulticam.sync

import org.json.JSONObject

/** Message types of the control channel (docs/session-format.md §5). */
object Msg {
    const val BEACON = "BEACON"
    const val HELLO = "HELLO"
    const val HELLO_ACK = "HELLO_ACK"
    const val PING = "PING"
    const val PONG = "PONG"
    const val ARM = "ARM"
    const val ARM_ACK = "ARM_ACK"
    const val START = "START"
    const val STARTED = "STARTED"
    const val MARK = "MARK"
    const val STOP = "STOP"
    const val STOPPED = "STOPPED"
    const val ABORT = "ABORT"
    const val ERROR = "ERROR"

    /** Every message type documented in the protocol, for tests and for the router. */
    val ALL = listOf(
        BEACON, HELLO, HELLO_ACK, PING, PONG, ARM, ARM_ACK,
        START, STARTED, MARK, STOP, STOPPED, ABORT, ERROR,
    )
}

const val PROTOCOL_VERSION = 1

/** A decoded control frame: `{"t": "...", "v": 1, ...payload}`. */
class Envelope(val type: String, val version: Int, private val body: JSONObject) {

    fun str(key: String): String = body.getString(key)

    fun optStr(key: String): String? = if (body.has(key)) body.getString(key) else null

    fun long(key: String): Long = body.getLong(key)

    fun optLong(key: String): Long? = if (body.has(key)) body.getLong(key) else null

    fun optDouble(key: String): Double? = if (body.has(key)) body.getDouble(key) else null

    fun bool(key: String, default: Boolean = false): Boolean = body.optBoolean(key, default)

    fun json(): JSONObject = body
}

/** JSON encoding for the control channel. Transport is WebSocket, one frame per message. */
object Protocol {

    fun encode(type: String, payload: JSONObject = JSONObject()): String {
        val out = JSONObject()
        out.put("t", type)
        out.put("v", PROTOCOL_VERSION)
        for (key in payload.keys()) {
            // The envelope owns "t" and "v": a payload must not be able to
            // rewrite the message type or the protocol version.
            if (key == "t" || key == "v") continue
            out.put(key, payload.get(key))
        }
        return out.toString()
    }

    /** @throws org.json.JSONException if the frame is not valid JSON or has no type. */
    fun decode(text: String): Envelope {
        val obj = JSONObject(text)
        val type = obj.optString("t", "")
        require(type.isNotEmpty()) { "control frame without a type: $text" }
        return Envelope(type = type, version = obj.optInt("v", 0), body = obj)
    }

    // ---- helpers for the messages Phase 2 sends --------------------------------

    fun beacon(sessionId: String, port: Int, hostDeviceId: String, hostLabel: String): String =
        encode(
            Msg.BEACON,
            JSONObject()
                .put("sessionId", sessionId)
                .put("port", port)
                .put("hostDeviceId", hostDeviceId)
                .put("hostLabel", hostLabel),
        )

    fun ping(t1ClientNs: Long): String = encode(Msg.PING, JSONObject().put("t1", t1ClientNs))

    fun pong(t1ClientNs: Long, t2HostNs: Long, t3HostNs: Long): String =
        encode(Msg.PONG, JSONObject().put("t1", t1ClientNs).put("t2", t2HostNs).put("t3", t3HostNs))

    fun start(t0HostElapsedNanos: Long): String =
        encode(Msg.START, JSONObject().put("t0", t0HostElapsedNanos))

    fun stop(t1HostElapsedNanos: Long): String =
        encode(Msg.STOP, JSONObject().put("t1", t1HostElapsedNanos))
}
