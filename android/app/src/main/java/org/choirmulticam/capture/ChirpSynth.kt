package org.choirmulticam.capture

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sin

/**
 * The calibration chirp, "v1" in docs/session-format.md:
 * 250 ms logarithmic sine sweep 2 kHz -> 6 kHz, amplitude 0.8, 10 ms
 * raised-cosine fades, 48 kHz mono 16-bit.
 *
 * Pure Kotlin on purpose: the same definition is re-implemented in the editor
 * to build the matched filter, and the shape is unit-tested here.
 */
object ChirpSynth {

    const val SAMPLE_RATE = 48_000
    const val DURATION_MS = 250
    const val FREQ_START_HZ = 2_000.0
    const val FREQ_END_HZ = 6_000.0
    const val AMPLITUDE = 0.8
    const val FADE_MS = 10

    fun sampleCount(): Int = SAMPLE_RATE * DURATION_MS / 1000

    /** 16-bit PCM mono samples. */
    fun pcm16(): ShortArray {
        val n = sampleCount()
        val out = ShortArray(n)
        val totalSeconds = DURATION_MS / 1000.0
        val k = ln(FREQ_END_HZ / FREQ_START_HZ)
        val fadeSamples = SAMPLE_RATE * FADE_MS / 1000

        for (i in 0 until n) {
            val t = i.toDouble() / SAMPLE_RATE
            // f(t) = f0 * exp(k*t/T); phase = 2*pi * integral of f
            val phase = 2.0 * PI * FREQ_START_HZ * totalSeconds / k * (exp(k * t / totalSeconds) - 1.0)
            var envelope = 1.0
            if (i < fadeSamples) {
                envelope = 0.5 * (1.0 - cos(PI * i / fadeSamples))
            }
            val fromEnd = n - 1 - i
            if (fromEnd < fadeSamples) {
                envelope = minOf(envelope, 0.5 * (1.0 - cos(PI * fromEnd / fadeSamples)))
            }
            out[i] = (AMPLITUDE * envelope * sin(phase) * Short.MAX_VALUE).toInt().toShort()
        }
        return out
    }
}
