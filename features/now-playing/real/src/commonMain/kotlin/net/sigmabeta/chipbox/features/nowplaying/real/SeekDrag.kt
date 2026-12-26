package net.sigmabeta.chipbox.features.nowplaying.real

/**
 * A drag of the seek bar, at [positionMs] by now. The bar keeps the [lengthMs] it had when the drag began, so
 * that a length which changes meanwhile doesn't move the time under the finger.
 */
internal data class SeekDrag(val lengthMs: Long, val positionMs: Long) {
    /** Where to seek on release, or null when a track that is [trackLengthMs] long by now has no such place. */
    fun target(trackLengthMs: Long): Long? = positionMs.takeIf { it <= trackLengthMs }
}
