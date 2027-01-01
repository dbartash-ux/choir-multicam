package org.choirmulticam

import org.choirmulticam.capture.VideoStallDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoStallDetectorTest {

    @Test
    fun `no transition while bytes keep growing`() {
        val d = VideoStallDetector(stallAfterMs = 2_000)
        var transition: VideoStallDetector.Transition? = null
        for (i in 1..10) {
            transition = d.onBytes(i * 1_000L, i * 500L)
        }
        assertNull(transition)
        assertFalse(d.isStalled)
    }

    @Test
    fun `a stall is reported once bytes stop for the threshold`() {
        val d = VideoStallDetector(stallAfterMs = 2_000)
        assertNull(d.onBytes(1_000, 0))
        assertNull(d.onBytes(2_000, 500))

        // 1.5 s without growth is not a stall yet
        assertNull(d.onBytes(2_000, 2_000))

        val transition = d.onBytes(2_000, 2_600)
        assertTrue("expected Stalled, was $transition", transition is VideoStallDetector.Transition.Stalled)
        assertEquals(2_600L, (transition as VideoStallDetector.Transition.Stalled).atMs)
        assertTrue(d.isStalled)

        assertNull("a stall is reported only once", d.onBytes(2_000, 9_000))
    }

    @Test
    fun `resume is reported when bytes grow again`() {
        val d = VideoStallDetector(stallAfterMs = 2_000)
        d.onBytes(1_000, 0)
        d.onBytes(2_000, 500)
        d.onBytes(2_000, 2_600) // stalled

        val transition = d.onBytes(2_100, 5_000)
        assertTrue("expected Resumed, was $transition", transition is VideoStallDetector.Transition.Resumed)
        assertEquals(5_000L, (transition as VideoStallDetector.Transition.Resumed).atMs)
        assertFalse(d.isStalled)
    }

    @Test
    fun `growth resets the stall timer`() {
        val d = VideoStallDetector(stallAfterMs = 2_000)
        d.onBytes(1_000, 0)
        d.onBytes(2_000, 1_500) // growth: timer restarts at 1 500
        assertNull("only 1.5 s since the last growth", d.onBytes(2_000, 3_000))
        assertNotNull(d.onBytes(2_000, 3_600)) // 2.1 s since the last growth
    }

    @Test
    fun `reset clears the state so a new take starts clean`() {
        val d = VideoStallDetector(stallAfterMs = 1_000)
        d.onBytes(1_000, 0)
        d.onBytes(1_000, 2_000) // stalled
        assertTrue(d.isStalled)

        d.reset()
        assertFalse(d.isStalled)
        assertNull("first sample after reset is never a stall", d.onBytes(5_000, 10_000))
    }

    private fun assertNotNull(value: Any?) = assertTrue("expected a transition", value != null)
}
