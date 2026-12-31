package org.choirmulticam.sync

/**
 * One PING/PONG round trip. t1/t4 are on the client's monotonic clock,
 * t2/t3 on the host's (all nanoseconds, same units as
 * `SystemClock.elapsedRealtimeNanos()`).
 */
data class ClockSample(
    val t1ClientNs: Long,
    val t2HostNs: Long,
    val t3HostNs: Long,
    val t4ClientNs: Long,
)

/** `offsetMs = hostClock - clientClock`; `rttMs` is the round trip it came from. */
data class ClockEstimate(
    val offsetMs: Double,
    val rttMs: Double,
    val samplesUsed: Int,
)

/**
 * NTP-style offset estimation over the LAN control channel.
 *
 * Keeps a small window of samples and reports the one with the lowest round
 * trip: queueing delay shows up as extra RTT, so the tightest sample is the
 * least contaminated (Cristian's algorithm). LAN RTT is 1-5 ms, which puts the
 * offset good to ~1-3 ms — plenty, because the *fine* alignment is done from
 * the audio chirps in the editor, not from this clock.
 */
class ClockSync(private val capacity: Int = 8) {

    private val samples = ArrayDeque<ClockSample>()

    /** Returns the current estimate, or null if [sample] is not usable. */
    fun add(sample: ClockSample): ClockEstimate? {
        if (sample.t4ClientNs < sample.t1ClientNs) return null // time ran backwards
        if (sample.t3HostNs < sample.t2HostNs) return null // host clock jumped
        samples.addLast(sample)
        while (samples.size > capacity) samples.removeFirst()
        return estimate()
    }

    fun estimate(): ClockEstimate? {
        val best = samples.minByOrNull { rttNs(it) } ?: return null
        return ClockEstimate(
            offsetMs = offsetNs(best) / 1_000_000.0,
            rttMs = rttNs(best) / 1_000_000.0,
            samplesUsed = samples.size,
        )
    }

    fun clear() = samples.clear()

    companion object {
        /** offset = ((t2 - t1) + (t3 - t4)) / 2, i.e. host minus client. */
        fun offsetNs(s: ClockSample): Double =
            ((s.t2HostNs - s.t1ClientNs).toDouble() + (s.t3HostNs - s.t4ClientNs).toDouble()) / 2.0

        /** rtt = (t4 - t1) - (t3 - t2): the time spent on the wire only. */
        fun rttNs(s: ClockSample): Long =
            (s.t4ClientNs - s.t1ClientNs) - (s.t3HostNs - s.t2HostNs)
    }
}
