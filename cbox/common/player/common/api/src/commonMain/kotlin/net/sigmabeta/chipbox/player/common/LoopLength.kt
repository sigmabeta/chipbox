package net.sigmabeta.chipbox.player.common

import kotlin.math.roundToLong

private const val MIN_LOOPS = 2
private const val MAX_LOOPS = 3
private const val WANTED_SECONDS = 45.0

/**
 * Total play length in milliseconds for a detected loop without the fade: the intro at [loopStartSec]
 * followed by the loop twice, or three times when twice doesn't bring the total to 45 s. So a short loop
 * plays for less than that. Loop times stay in seconds and are rounded to whole milliseconds once, at the
 * end.
 */
fun loopPlayLengthMs(loopStartSec: Double, loopLengthSec: Double): Long {
    requireLoop(loopStartSec, loopLengthSec)
    val loops = if (loopStartSec + MIN_LOOPS * loopLengthSec >= WANTED_SECONDS) MIN_LOOPS else MAX_LOOPS
    return loopEndMs(loopStartSec, loopLengthSec, loops.toLong())
}

/**
 * The first moment at or after [positionMs] at which a whole number of loops, at least one, has played,
 * in milliseconds from the start of the track: where a play that is already there can still fade out as
 * [loopPlayLengthMs] would have it.
 */
fun nextLoopEndMs(loopStartSec: Double, loopLengthSec: Double, positionMs: Long): Long {
    requireLoop(loopStartSec, loopLengthSec)
    val played = (positionMs.toDouble() / MILLIS_PER_SECOND - loopStartSec) / loopLengthSec
    var loops = played.toLong().coerceAtLeast(1L)
    while (loopEndMs(loopStartSec, loopLengthSec, loops) < positionMs) loops++
    return loopEndMs(loopStartSec, loopLengthSec, loops)
}

private fun loopEndMs(loopStartSec: Double, loopLengthSec: Double, loops: Long): Long =
    ((loopStartSec + loops * loopLengthSec) * MILLIS_PER_SECOND).roundToLong()

private fun requireLoop(loopStartSec: Double, loopLengthSec: Double) {
    require(loopStartSec.isFinite() && loopStartSec >= 0.0) { "loop start must be non-negative: $loopStartSec" }
    require(loopLengthSec.isFinite() && loopLengthSec > 0.0) { "loop length must be positive: $loopLengthSec" }
}
