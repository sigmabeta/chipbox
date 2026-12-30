package net.sigmabeta.chipbox.player.speaker.real

import java.util.concurrent.atomic.AtomicLong

/**
 * Frames that a render thread adds up and another thread takes, without a lock or an allocation.
 *
 * A render can be held up between looking for audio and adding what it missed, and meanwhile the count may
 * have been taken. So it says with [mark] since when it was looking, and what it adds after a [take] in
 * between is dropped rather than put in the next count.
 */
internal class FrameTally {
    /** How many times it was taken, above the lowest [FRAME_BITS] bits, which are the frames since. */
    private val state = AtomicLong()

    /** To be passed to [add]. */
    fun mark(): Long = state.get() ushr FRAME_BITS

    /** Adds [frames], unless [take] was called since [mark]. */
    fun add(frames: Int, mark: Long) {
        var current = state.get()
        while (current ushr FRAME_BITS == mark && !state.compareAndSet(current, current + frames)) {
            current = state.get()
        }
    }

    /** Returns the frames added since the last time, and starts over. */
    fun take(): Long {
        var current = state.get()
        while (!state.compareAndSet(current, (current ushr FRAME_BITS) + 1 shl FRAME_BITS)) current = state.get()
        return current and FRAME_MASK
    }

    private companion object {
        /** Over 200 days at 48 kHz. */
        const val FRAME_BITS = 40
        const val FRAME_MASK = (1L shl FRAME_BITS) - 1
    }
}
