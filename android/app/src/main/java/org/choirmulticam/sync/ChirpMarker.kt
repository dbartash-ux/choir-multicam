package org.choirmulticam.sync

/** Label "A" right after START; label "B" right before STOP (docs/session-format.md §4). */
enum class ChirpLabel { A, B }

/**
 * When the host should play the calibration chirp so that it is **inside** the
 * recording on every phone, including phones whose clocks are off by the
 * control-channel estimate's error (~1-3 ms) — the chirp only has to be somewhere
 * in the take; the editor finds it with a matched filter and the manifest says
 * where the *host* thinks it played.
 */
object ChirpPlan {

    /**
     * @param t0HostNanos the scheduled recording start (START message `t0`)
     * @param nowHostNanos host clock at the moment of the decision
     * @param marginNs how far after t0 the chirp may still be scheduled
     * @return host-clock instant at which to start chirp A, or null if the take
     *         is already too far in (the operator started late / STOP arrived early)
     */
    fun markerANanos(t0HostNanos: Long, nowHostNanos: Long, marginNs: Long = 1_500_000_000L): Long? {
        if (nowHostNanos > t0HostNanos + marginNs) return null
        // A little after t0: all cameras are recording by then.
        return t0HostNanos + MARKER_A_DELAY_NS
    }

    /**
     * Before STOP the chirp is played first and the stop is delayed by the chirp
     * length plus a short tail, so the marker B is fully inside the clip on every
     * phone. Returns the host-clock instant the host should call STOP at.
     */
    fun stopAfterB(nowHostNanos: Long, tailMs: Long = 400L): Long =
        nowHostNanos + (CHIRP_MS + tailMs) * 1_000_000L

    const val MARKER_A_DELAY_NS: Long = 500_000_000L
    const val CHIRP_MS: Long = 250L
}
