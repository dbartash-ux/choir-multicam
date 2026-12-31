package org.choirmulticam.capture

/**
 * The one capture configuration every phone uses, so that frames line up in the
 * editor without per-clip special cases. 1080p30 keeps phones cool enough for a
 * 40-minute session (4K/60 throttles mid-range hardware).
 */
data class CaptureConfig(
    val width: Int = 1920,
    val height: Int = 1080,
    val fps: Int = 30,
    val bitrateBps: Int = 10_000_000,
    val audioSampleRate: Int = 48_000,
    val audioChannels: Int = 2,
    val audioSourceLabel: String = "camcorder",
)
