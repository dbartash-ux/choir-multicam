package org.choirmulticam

import org.choirmulticam.sync.ClockSample
import org.choirmulticam.sync.ClockSync
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockSyncTest {

    private val ms = 1_000_000L

    /**
     * A round trip for a host whose clock is [offsetNs] ahead of the client's,
     * with [d1Ns] outbound and [d2Ns] return delay. t4 is derived from the true
     * offset, exactly as the real exchange does.
     */
    private fun sample(
        offsetNs: Long,
        d1Ns: Long,
        d2Ns: Long,
        t1Ns: Long = 1_000 * ms,
        hostHoldNs: Long = 0,
    ): ClockSample {
        val t2 = t1Ns + offsetNs + d1Ns
        val t3 = t2 + hostHoldNs
        val t4 = t3 + d2Ns - offsetNs
        return ClockSample(t1ClientNs = t1Ns, t2HostNs = t2, t3HostNs = t3, t4ClientNs = t4)
    }

    @Test
    fun `symmetric round trip recovers the exact offset and rtt`() {
        val estimate = ClockSync().add(sample(offsetNs = 123_456_789, d1Ns = ms, d2Ns = ms))
        assertNotNull(estimate)
        assertEquals(123.456789, estimate!!.offsetMs, 1e-6)
        assertEquals(2.0, estimate.rttMs, 1e-6)
        assertEquals(1, estimate.samplesUsed)
    }

    @Test
    fun `client ahead of host yields a negative offset`() {
        val estimate = ClockSync().add(sample(offsetNs = -250_500_000, d1Ns = ms, d2Ns = ms))!!
        assertEquals(-250.5, estimate.offsetMs, 1e-6)
        assertEquals(2.0, estimate.rttMs, 1e-6)
    }

    @Test
    fun `host processing time does not leak into the offset`() {
        val estimate = ClockSync().add(
            sample(offsetNs = 10 * ms, d1Ns = ms, d2Ns = ms, hostHoldNs = 500 * ms),
        )!!
        assertEquals(10.0, estimate.offsetMs, 1e-6)
        // rtt counts only wire time, not the host's 500 ms think time.
        assertEquals(2.0, estimate.rttMs, 1e-6)
    }

    @Test
    fun `asymmetric delay costs half the difference`() {
        // 3 ms out, 1 ms back: the offset is biased by +1 ms, and rtt is 4 ms.
        val estimate = ClockSync().add(sample(offsetNs = 0, d1Ns = 3 * ms, d2Ns = ms))!!
        assertEquals(1.0, estimate.offsetMs, 1e-6)
        assertEquals(4.0, estimate.rttMs, 1e-6)
    }

    @Test
    fun `the lowest rtt sample wins`() {
        val sync = ClockSync()
        sync.add(sample(offsetNs = 50 * ms, d1Ns = 40 * ms, d2Ns = 40 * ms)) // congested, 80 ms rtt
        val estimate = sync.add(sample(offsetNs = 52 * ms, d1Ns = ms, d2Ns = ms))!!
        assertEquals(52.0, estimate.offsetMs, 1e-6)
        assertEquals(2.0, estimate.rttMs, 1e-6)
        assertEquals(2, estimate.samplesUsed)
    }

    @Test
    fun `samples where time ran backwards are rejected`() {
        val sync = ClockSync()
        val bogus = ClockSample(t1ClientNs = 10 * ms, t2HostNs = 10 * ms, t3HostNs = 10 * ms, t4ClientNs = 5 * ms)
        assertNull(sync.add(bogus))
        assertNull("no usable sample yet", sync.estimate())
    }

    @Test
    fun `window is bounded`() {
        val sync = ClockSync(capacity = 3)
        repeat(10) { sync.add(sample(offsetNs = it * ms, d1Ns = ms, d2Ns = ms)) }
        val estimate = sync.estimate()!!
        assertEquals(3, estimate.samplesUsed)
        // Only the newest three survive: their offsets are 7, 8 and 9 ms.
        assertTrue("stale sample leaked in: ${estimate.offsetMs}", estimate.offsetMs in 7.0..9.0)
    }
}
