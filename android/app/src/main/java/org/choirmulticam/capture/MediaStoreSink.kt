package org.choirmulticam.capture

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.camera.video.MediaStoreOutputOptions
import org.choirmulticam.core.Ids

/**
 * Where the app puts its files (docs/session-format.md §1).
 *
 * Using MediaStore instead of app-private storage keeps the files reachable by
 * `adb pull` and by a file manager: on Android 11+ `Android/data/<pkg>/` is
 * invisible to both.
 */
object MediaStoreSink {

    const val ROOT_DIR = "ChoirMulticam"

    fun videoRelativePath(sessionId: String, deviceLabel: String): String =
        "${Environment.DIRECTORY_MOVIES}/$ROOT_DIR/$sessionId/${Ids.sanitiseLabel(deviceLabel)}"

    fun sidecarRelativePath(sessionId: String, deviceLabel: String): String =
        "${Environment.DIRECTORY_DOWNLOADS}/$ROOT_DIR/$sessionId/${Ids.sanitiseLabel(deviceLabel)}"

    /**
     * CameraX output options that write straight into
     * `Movies/ChoirMulticam/<session>/<device>/clip.mp4`, with CameraX handling
     * the IS_PENDING lifecycle for us.
     */
    fun videoOutputOptions(
        resolver: ContentResolver,
        sessionId: String,
        deviceLabel: String,
    ): MediaStoreOutputOptions {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "clip.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, videoRelativePath(sessionId, deviceLabel))
        }
        return MediaStoreOutputOptions.Builder(resolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values)
            .build()
    }

    /** Writes `take.json` into `Download/ChoirMulticam/<session>/<device>/`. */
    fun writeSidecar(
        resolver: ContentResolver,
        sessionId: String,
        deviceLabel: String,
        json: String,
    ): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, "take.json")
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
            put(MediaStore.Downloads.RELATIVE_PATH, sidecarRelativePath(sessionId, deviceLabel))
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert failed for take.json")
        resolver.openOutputStream(uri)?.use { out ->
            out.write(json.toByteArray(Charsets.UTF_8))
        } ?: error("Cannot open $uri for writing")
        return uri
    }
}
