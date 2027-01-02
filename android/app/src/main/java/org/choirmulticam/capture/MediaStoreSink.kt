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

    fun videoRelativePath(sessionId: String, deviceDir: String): String =
        "${Environment.DIRECTORY_MOVIES}/$ROOT_DIR/$sessionId/${Ids.sanitiseLabel(deviceDir)}"

    fun sidecarRelativePath(sessionId: String, deviceDir: String): String =
        "${Environment.DIRECTORY_DOWNLOADS}/$ROOT_DIR/$sessionId/${Ids.sanitiseLabel(deviceDir)}"

    /** Where the host writes `manifest.json`: `Download/ChoirMulticam/<sessionId>/`. */
    fun manifestRelativePath(sessionId: String): String =
        "${Environment.DIRECTORY_DOWNLOADS}/$ROOT_DIR/${Ids.sanitiseLabel(sessionId)}"

    /**
     * CameraX output options that write straight into
     * `Movies/ChoirMulticam/<session>/<deviceDir>/clip.mp4`, with CameraX
     * handling the IS_PENDING lifecycle for us.
     */
    fun videoOutputOptions(
        resolver: ContentResolver,
        sessionId: String,
        deviceDir: String,
    ): MediaStoreOutputOptions {
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "clip.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, videoRelativePath(sessionId, deviceDir))
        }
        return MediaStoreOutputOptions.Builder(resolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(values)
            .build()
    }

    /** Writes `take.json` into `Download/ChoirMulticam/<session>/<deviceDir>/`. */
    fun writeSidecar(
        resolver: ContentResolver,
        sessionId: String,
        deviceDir: String,
        json: String,
    ): Uri = writeJson(resolver, "take.json", sidecarRelativePath(sessionId, deviceDir), json)

    /**
     * Writes `manifest.json` into `Download/ChoirMulticam/<session>/`. The host
     * writes it once, at the end of the session (docs/session-format.md §1).
     *
     * MediaStore does not overwrite an existing `(name, relative path)` row, so
     * a re-run for the same session replaces the row instead of failing.
     */
    fun writeManifest(resolver: ContentResolver, sessionId: String, json: String): Uri {
        val rel = manifestRelativePath(sessionId)
        val existing = resolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Downloads._ID),
            "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?",
            arrayOf("manifest.json", rel),
            null,
        )?.use { c -> if (c.moveToFirst()) c.getLong(0) else null }
        if (existing != null) {
            return writeJson(resolver, "manifest.json", rel, json, replaceId = existing)
        }
        return writeJson(resolver, "manifest.json", rel, json)
    }

    private fun writeJson(
        resolver: ContentResolver,
        displayName: String,
        relativePath: String,
        json: String,
        replaceId: Long? = null,
    ): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, displayName)
            put(MediaStore.Downloads.MIME_TYPE, "application/json")
            put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
        }
        val uri = if (replaceId != null) {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI.buildUpon().appendPath(replaceId.toString()).build()
        } else {
            resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert failed for $displayName")
        }
        if (replaceId != null) resolver.update(uri, values, null, null)
        resolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(json.toByteArray(Charsets.UTF_8))
        } ?: error("Cannot open $uri for writing")
        return uri
    }
}
