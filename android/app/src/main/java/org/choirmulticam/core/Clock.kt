package org.choirmulticam.core

import android.os.SystemClock

/**
 * The two clocks the protocol cares about.
 *
 * - [elapsedRealtimeNanos] is monotonic (counts since boot) and is what the
 *   clock / alignment logic uses. Never wall-clock: phones' wall clocks drift
 *   and can jump.
 * - [epochMs] is only for naming / ordering / the manifest.
 */
object Clock {
    fun elapsedRealtimeNanos(): Long = SystemClock.elapsedRealtimeNanos()
    fun epochMs(): Long = System.currentTimeMillis()
}
