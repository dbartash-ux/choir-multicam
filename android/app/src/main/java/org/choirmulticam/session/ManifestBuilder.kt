package org.choirmulticam.session

import org.json.JSONArray
import org.json.JSONObject

data class ManifestTake(
    val takeId: String,
    val file: String,
    val sizeBytes: Long,
    val durationMs: Long,
)

data class ManifestDevice(
    val deviceId: String,
    val label: String,
    val role: String,
    val positionLabel: String,
    val positionNote: String? = null,
    val takes: List<ManifestTake>,
)

data class ManifestChirp(
    val label: String,
    val hostElapsedNanos: Long?,
    val hostEpochMs: Long,
)

data class ManifestMarker(
    val label: String,
    val hostEpochMs: Long,
    val kind: String? = null,
)

data class ManifestFacts(
    val sessionId: String,
    val label: String? = null,
    val appVersion: String? = null,
    val hostDeviceId: String,
    val hostEpochMsAtStart: Long,
    val chirps: List<ManifestChirp>,
    val songMarkers: List<ManifestMarker> = emptyList(),
    val devices: List<ManifestDevice>,
)

/**
 * Builds the host's `manifest.json` (schema: protocol/manifest.schema.json).
 *
 * Like [TakeMetadata] it is free of Android types so the output can be checked
 * against the JSON schema in a plain JVM test. `devices[].takes[]` is also the
 * transfer checklist that tools/pull-sessions.sh verifies.
 */
object ManifestBuilder {

    const val SCHEMA_VERSION = 1

    fun toJson(f: ManifestFacts): JSONObject = JSONObject().apply {
        put("schemaVersion", SCHEMA_VERSION)
        put("sessionId", f.sessionId)
        f.label?.let { put("label", it) }
        f.appVersion?.let { put("appVersion", it) }
        put("hostDeviceId", f.hostDeviceId)
        put("hostEpochMsAtStart", f.hostEpochMsAtStart)

        put(
            "chirps",
            JSONArray().apply {
                for (chirp in f.chirps) {
                    put(
                        JSONObject().apply {
                            put("label", chirp.label)
                            chirp.hostElapsedNanos?.let { put("hostElapsedNanos", it) }
                            put("hostEpochMs", chirp.hostEpochMs)
                        },
                    )
                }
            },
        )

        if (f.songMarkers.isNotEmpty()) {
            put(
                "songMarkers",
                JSONArray().apply {
                    for (marker in f.songMarkers) {
                        put(
                            JSONObject().apply {
                                put("label", marker.label)
                                put("hostEpochMs", marker.hostEpochMs)
                                marker.kind?.let { put("kind", it) }
                            },
                        )
                    }
                },
            )
        }

        put(
            "devices",
            JSONArray().apply {
                for (device in f.devices) {
                    put(
                        JSONObject().apply {
                            put("deviceId", device.deviceId)
                            put("label", device.label)
                            put("role", device.role)
                            put(
                                "position",
                                JSONObject().apply {
                                    put("label", device.positionLabel)
                                    device.positionNote?.let { put("note", it) }
                                },
                            )
                            put(
                                "takes",
                                JSONArray().apply {
                                    for (take in device.takes) {
                                        put(
                                            JSONObject().apply {
                                                put("takeId", take.takeId)
                                                put("file", take.file)
                                                put("sizeBytes", take.sizeBytes)
                                                put("durationMs", take.durationMs)
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                }
            },
        )
    }
}
