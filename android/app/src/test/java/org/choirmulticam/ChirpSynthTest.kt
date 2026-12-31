package org.choirmulticam

import org.choirmulticam.capture.ChirpSynth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ChirpSynthTest {

    @Test
    fun `chirp has the documented length and starts and ends at zero`() {
        val pcm = ChirpSynth.pcm16()
        assertEquals(12_000, pcm.size) // 250 ms at 48 kHz
        assertEquals(0, pcm.first().toInt())
        assertEquals(0, pcm.last().toInt())
    }

    @Test
    fun `peak amplitude is 0_8 of full scale`() {
        val peak = ChirpSynth.pcm16().maxOf { abs(it.toInt()) }
        val expected = (ChirpSynth.AMPLITUDE * Short.MAX_VALUE).toInt() // 26213
        assertTrue("peak was $peak, expected ~$expected", abs(peak - expected) < 600)
    }

    @Test
    fun `instantaneous frequency sweeps from 2 kHz to 6 kHz`() {
        val pcm = ChirpSynth.pcm16()
        val early = zeroCrossingFrequency(pcm, fromMs = 90, toMs = 110)
        val late = zeroCrossingFrequency(pcm, fromMs = 190, toMs = 210)

        // f(t) = 2000 * 3^(t / 0.25): 3103 Hz at 0.10 s, 4816 Hz at 0.20 s.
        assertTrue("early window measured $early Hz, expected ~3103", abs(early - 3103) < 200)
        assertTrue("late window measured $late Hz, expected ~4816", abs(late - 4816) < 250)
        assertTrue("frequency must rise: $early -> $late", late > early)
    }

    private fun zeroCrossingFrequency(pcm: ShortArray, fromMs: Int, toMs: Int): Double {
        val from = ChirpSynth.SAMPLE_RATE * fromMs / 1000
        val to = ChirpSynth.SAMPLE_RATE * toMs / 1000
        var crossings = 0
        for (i in from + 1 until to) {
            val a = pcm[i - 1].toInt()
            val b = pcm[i].toInt()
            if ((a < 0 && b >= 0) || (a > 0 && b <= 0)) crossings++
        }
        val seconds = (to - from).toDouble() / ChirpSynth.SAMPLE_RATE
        return crossings / 2.0 / seconds
    }
}
