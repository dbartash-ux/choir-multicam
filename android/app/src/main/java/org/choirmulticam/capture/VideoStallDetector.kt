package org.choirmulticam.capture

/**
 * Watches the encoder's byte counter to detect when video frames stop flowing
 * and when they come back.
 *
 * This exists because of a real device finding: on a Galaxy S22 Ultra the
 * video track only received frames while the display was on (2 010 frames over
 * 30 minutes while the audio track ran continuously). Feed [onBytes] a sample
 * of `VideoRecordEvent.Status.recordingStats.numBytesRecorded` and it reports
 * the transitions; the service logs them and flags the take.
 */
class VideoStallDetector(private val stallAfterMs: Long = 2_000) {

    sealed class Transition {
        data class Stalled(val atMs: Long) : Transition()
        data class Resumed(val atMs: Long) : Transition()
    }

    private var lastBytes = -1L
    private var lastGrowthMs = -1L
    private var stalled = false

    val isStalled: Boolean get() = stalled

    /** Returns a transition when the state changes, null otherwise. */
    fun onBytes(bytes: Long, nowMs: Long): Transition? {
        if (lastBytes < 0) {
            lastBytes = bytes
            lastGrowthMs = nowMs
            return null
        }
        if (bytes > lastBytes) {
            lastBytes = bytes
            lastGrowthMs = nowMs
            if (stalled) {
                stalled = false
                return Transition.Resumed(nowMs)
            }
            return null
        }
        if (!stalled && nowMs - lastGrowthMs >= stallAfterMs) {
            stalled = true
            return Transition.Stalled(nowMs)
        }
        return null
    }

    fun reset() {
        lastBytes = -1L
        lastGrowthMs = -1L
        stalled = false
    }
}
