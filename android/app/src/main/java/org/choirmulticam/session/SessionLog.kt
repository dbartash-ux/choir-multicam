package org.choirmulticam.session

import android.content.ContentResolver
import android.content.ContentValues
import android.provider.MediaStore
import android.util.Log
import org.choirmulticam.capture.MediaStoreSink
import org.choirmulticam.core.Clock
import java.io.OutputStream

/**
 * On-device diagnostics log.
 *
 * The Phase 1 device run has no `adb logcat` (the SDK's adb is an x86-64 binary
 * and cannot run on the ARM64 dev box), so the app writes its own log next to
 * take.json:
 *
 *     Download/ChoirMulticam/<sessionId>/<deviceDir>/session.log
 *
 * Every line is `<elapsedRealtimeMs> <event>`. Copy it back with the clip.
 */
class SessionLog(
    private val stream: OutputStream?,
    private val nowMs: () -> Long = { Clock.elapsedRealtimeNanos() / 1_000_000 },
) {

    private val lock = Any()
    private var closed = false

    fun log(event: String) {
        val line = "${nowMs()} $event"
        Log.i(TAG, line)
        val out = stream ?: return
        synchronized(lock) {
            if (closed) return
            runCatching {
                out.write((line + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
            }
        }
    }

    fun close() {
        val out = stream ?: return
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { out.close() }
        }
    }

    companion object {
        private const val TAG = "ChoirLog"

        fun noop(): SessionLog = SessionLog(null)

        /** Test hook: log into any stream with any clock. */
        fun toStream(out: OutputStream, nowMs: () -> Long): SessionLog = SessionLog(out, nowMs)

        fun open(resolver: ContentResolver, sessionId: String, deviceDir: String): SessionLog =
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, "session.log")
                    put(MediaStore.Downloads.MIME_TYPE, "text/plain")
                    put(
                        MediaStore.Downloads.RELATIVE_PATH,
                        MediaStoreSink.sidecarRelativePath(sessionId, deviceDir),
                    )
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: error("MediaStore insert returned null")
                SessionLog(resolver.openOutputStream(uri) ?: error("cannot open $uri"))
            }.onFailure { Log.e(TAG, "session.log unavailable, logcat only", it) }
                .getOrDefault(noop())
    }
}
