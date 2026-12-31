package org.choirmulticam.session

import org.choirmulticam.capture.CaptureConfig
import org.json.JSONArray
import org.json.JSONObject

/** Clock facts captured around one take. All monotonic unless stated. */
data class TakeClock(
    val elapsedRealtimeNanosAtStart: Long,
    val elapsedRealtimeNanosAtStop: Long,
    val estHostEpochMsAtStart: Long,
    val hostOffsetMs: Double? = null,
    val rttMs: Double? = null,
)

/** Everything needed to emit one `take.json` (schema: protocol/take.schema.json). */
data class TakeFacts(
    val sessionId: String,
    val takeId: String,
    val deviceId: String,
    val deviceLabel: String,
    val role: String,
    val file: String,
    val positionLabel: String,
    val positionNote: String? = null,
    val config: CaptureConfig = CaptureConfig(),
    val rotation: Int = 0,
    val clock: TakeClock,
    val exposureLocked: Boolean,
    val wbLocked: Boolean,
    val lensFacing: String? = "back",
    val issues: List<String> = emptyList(),
)

/**
 * Builds the take sidecar. Kept free of Android types (apart from org.json,
 * which exists on both Android and the JVM) so the output can be validated
 * against the JSON schema in a plain JVM unit test.
 */
object TakeMetadata {

    const val SCHEMA_VERSION = 1

    fun toJson(f: TakeFacts): JSONObject = JSONObject().apply {
        put("schemaVersion", SCHEMA_VERSION)
        put("sessionId", f.sessionId)
        put("takeId", f.takeId)
        put("deviceId", f.deviceId)
        put("deviceLabel", f.deviceLabel)
        put("role", f.role)
        put(
            "position",
            JSONObject().apply {
                put("label", f.positionLabel)
                f.positionNote?.let { put("note", it) }
            },
        )
        put("file", f.file)
        put(
            "video",
            JSONObject().apply {
                put("width", f.config.width)
                put("height", f.config.height)
                put("fps", f.config.fps)
                put("rotation", f.rotation)
                put("bitrateBps", f.config.bitrateBps)
            },
        )
        put(
            "audio",
            JSONObject().apply {
                put("sampleRate", f.config.audioSampleRate)
                put("channels", f.config.audioChannels)
                put("source", f.config.audioSourceLabel)
            },
        )
        put(
            "clock",
            JSONObject().apply {
                put("elapsedRealtimeNanosAtStart", f.clock.elapsedRealtimeNanosAtStart)
                put("elapsedRealtimeNanosAtStop", f.clock.elapsedRealtimeNanosAtStop)
                put("estHostEpochMsAtStart", f.clock.estHostEpochMsAtStart)
                f.clock.hostOffsetMs?.let { put("hostOffsetMs", it) }
                f.clock.rttMs?.let { put("rttMs", it) }
            },
        )
        put(
            "camera",
            JSONObject().apply {
                put("exposureLocked", f.exposureLocked)
                put("wbLocked", f.wbLocked)
                f.lensFacing?.let { put("lensFacing", it) }
            },
        )
        if (f.issues.isNotEmpty()) {
            put("issues", JSONArray(f.issues))
        }
    }
}
