package org.choirmulticam.sync

import org.json.JSONObject

/**
 * The `take` object carried inside a `STOPPED` message (docs/session-format.md §5).
 *
 * It is a deliberately small subset of `take.json`: just enough for the host to
 * build `manifest.json` and run the transfer checklist. The full sidecar stays
 * on the phone and is pulled later with tools/pull-sessions.sh.
 *
 * No Android types, so this round trip is unit-tested on the JVM.
 */
object TakeWire {

    fun from(takeJson: JSONObject): JSONObject {
        val position = takeJson.optJSONObject("position")
        return JSONObject()
            .put("schemaVersion", takeJson.optInt("schemaVersion", 1))
            .put("sessionId", takeJson.optString("sessionId"))
            .put("takeId", takeJson.optString("takeId"))
            .put("deviceId", takeJson.optString("deviceId"))
            .put("deviceLabel", takeJson.optString("deviceLabel"))
            .put("role", takeJson.optString("role").ifEmpty { "client" })
            .put("file", takeJson.optString("file").ifEmpty { "clip.mp4" })
            .put(
                "position",
                JSONObject().apply {
                    put("label", position?.optString("label").orEmpty())
                    position?.optString("note")?.takeIf { it.isNotEmpty() }?.let { put("note", it) }
                },
            )
    }
}
