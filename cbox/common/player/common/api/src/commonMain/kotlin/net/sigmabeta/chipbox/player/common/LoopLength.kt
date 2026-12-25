package net.sigmabeta.chipbox.player.common

import kotlin.math.ceil
import kotlin.math.roundToLong

private const val MIN_LOOP_REPEATS = 2L
private const val MIN_PLAY_SECONDS = 45.0

/**
 * Total play length in milliseconds for a detected loop without the fade: the intro at
 * [loopStartSec] followed by the loop for the smallest whole number of repeats that is at least 2
 * and brings the total to at least 45 s. Loop times stay in seconds and are rounded to whole
 * milliseconds once, at the end.
 */
fun loopPlayLengthMs(loopStartSec: Double, loopLengthSec: Double): Long {
    require(loopStartSec.isFinite() && loopStartSec >= 0.0) { "loop start must be non-negative: $loopStartSec" }
    require(loopLengthSec.isFinite() && loopLengthSec > 0.0) { "loop length must be positive: $loopLengthSec" }
    val needed = ceil((MIN_PLAY_SECONDS - loopStartSec) / loopLengthSec).toLong()
    var repeats = maxOf(MIN_LOOP_REPEATS, needed)
    while (repeats > MIN_LOOP_REPEATS && loopStartSec + (repeats - 1) * loopLengthSec >= MIN_PLAY_SECONDS) {
        repeats--
    }
    while (loopStartSec + repeats * loopLengthSec < MIN_PLAY_SECONDS) repeats++
    return ((loopStartSec + repeats * loopLengthSec) * MILLIS_PER_SECOND).roundToLong()
}
