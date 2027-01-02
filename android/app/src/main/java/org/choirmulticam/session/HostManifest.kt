package org.choirmulticam.session

import org.choirmulticam.sync.HostSession
import org.json.JSONObject

/**
 * Turns the end-of-session [HostSession] state into the `manifest.json`
 * payload (schema: protocol/manifest.schema.json).
 *
 * Kept in `session/` and free of Android types so the schema check covers the
 * *real* mapping too, not just hand-written facts.
 */
object HostManifest {

    fun from(
        session: HostSession,
        hostDeviceId: String,
        hostDeviceLabel: String,
        hostPositionLabel: String,
        hostTakeSizeBytes: Long,
        hostTakeDurationMs: Long,
        hostTakeId: String,
        hostEpochMsAtStart: Long,
        chirps: List<ManifestChirp>,
        appVersion: String? = null,
        label: String? = null,
    ): JSONObject {
        val hostDevice = ManifestDevice(
            deviceId = hostDeviceId,
            label = hostDeviceLabel.ifEmpty { "android" },
            role = "host",
            positionLabel = hostPositionLabel.ifEmpty { "centre-wide" },
            takes = listOf(
                ManifestTake(
                    takeId = hostTakeId,
                    file = "clip.mp4",
                    sizeBytes = hostTakeSizeBytes,
                    durationMs = hostTakeDurationMs,
                ),
            ),
        )
        val facts = ManifestFacts(
            sessionId = session.sessionId,
            label = label,
            appVersion = appVersion,
            hostDeviceId = hostDeviceId,
            hostEpochMsAtStart = hostEpochMsAtStart,
            chirps = chirps,
            songMarkers = session.songMarkers.map {
                ManifestMarker(label = it.label, hostEpochMs = it.hostEpochMs, kind = it.kind)
            },
            devices = listOf(hostDevice) + session.manifestDevices(),
        )
        return ManifestBuilder.toJson(facts)
    }
}
