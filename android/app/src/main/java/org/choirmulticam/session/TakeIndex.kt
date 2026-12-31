package org.choirmulticam.session

import android.content.ContentResolver
import android.provider.MediaStore
import org.choirmulticam.capture.MediaStoreSink

/** One clip already saved by this app, for the take list on the home screen. */
data class SavedTake(
    val displayName: String,
    val relativePath: String,
    val sizeBytes: Long,
    val durationMs: Long,
)

/**
 * Lists clips under `Movies/ChoirMulticam/…`. Files this app created are always
 * readable through MediaStore without any storage permission (Android 10+).
 */
object TakeIndex {

    fun list(resolver: ContentResolver, limit: Int = 20): List<SavedTake> {
        val projection = arrayOf(
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
        )
        val selection = "${MediaStore.Video.Media.RELATIVE_PATH} LIKE ?"
        val args = arrayOf("%${MediaStoreSink.ROOT_DIR}%")
        val out = mutableListOf<SavedTake>()
        resolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            selection,
            args,
            "${MediaStore.Video.Media.DATE_ADDED} DESC",
        )?.use { cursor ->
            while (cursor.moveToNext() && out.size < limit) {
                out += SavedTake(
                    displayName = cursor.getString(0) ?: "clip.mp4",
                    relativePath = cursor.getString(1) ?: "",
                    sizeBytes = cursor.getLong(2),
                    durationMs = cursor.getLong(3),
                )
            }
        }
        return out
    }
}
