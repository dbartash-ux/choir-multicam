package org.choirmulticam.core

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

/**
 * Session / take identifiers. The formats are part of the protocol contract
 * (see protocol/take.schema.json and docs/session-format.md), so they are
 * unit-tested.
 */
object Ids {

    private val SESSION_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm", Locale.US)
    private val NOT_ALNUM = Regex("[^a-z0-9]+")
    private val HEX = "0123456789abcdef"

    /** `YYYY-MM-DD_HHMM[_label]` — the pattern enforced by the schemas. */
    fun newSessionId(now: LocalDateTime, label: String? = null): String {
        val base = SESSION_TIME.format(now)
        val clean = sanitiseLabel(label.orEmpty())
        return if (clean.isEmpty()) base else "${base}_$clean"
    }

    fun newTakeId(random: Random = Random.Default): String {
        val sb = StringBuilder("t-")
        repeat(8) { sb.append(HEX[random.nextInt(HEX.length)]) }
        return sb.toString()
    }

    /** Lowercase `[a-z0-9-]` label safe for a MediaStore RELATIVE_PATH segment. */
    fun sanitiseLabel(raw: String): String =
        raw.trim().lowercase(Locale.US).replace(NOT_ALNUM, "-").trim('-')

    /**
     * Folder name for one phone inside a session: `<deviceId[0:8]>-<label slug>`.
     * The id prefix matters: two phones of the same model share `Build.MODEL`,
     * and without it their clips would land in the same MediaStore folder.
     */
    fun deviceDir(deviceId: String, deviceLabel: String): String {
        val id = sanitiseLabel(deviceId).take(8).ifEmpty { "nodevice" }
        val label = sanitiseLabel(deviceLabel).ifEmpty { "phone" }
        return "$id-$label"
    }
}
