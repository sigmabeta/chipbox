package net.sigmabeta.chipbox.player.speaker.real

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min

/**
 * A bounded queue of interleaved 16-bit PCM frames between the speaker's consume loop (the writer)
 * and an audio output's render thread (the reader).
 *
 * The consume loop pushes whole buffers with [offer] and waits for room with [awaitSpace]; the
 * output's renderer pulls with [read], which converts to the `-1.0..1.0` floats SAGE's outputs take.
 * A short [read] (the queue ran dry) returns the frames it had, and the output pads the rest of its
 * window with silence, as a starved `AudioTrack` or `SourceDataLine` would play silence.
 *
 * One lock guards the indices; the reader holds it only to copy at most one render window, so the
 * render thread never waits on the writer for longer than a copy. [clear] drops everything queued
 * (for a seek or a teardown) and wakes a waiting writer.
 */
internal class PcmRing(val capacityFrames: Int, val channels: Int) {
    init {
        require(capacityFrames > 0) { "capacityFrames must be positive, was $capacityFrames." }
        require(channels > 0) { "channels must be positive, was $channels." }
    }

    private val samples = ShortArray(capacityFrames * channels)
    private val lock = ReentrantLock()
    private val spaceFreed = lock.newCondition()

    // Monotonic frame counts; their difference is what is queued, and modulo the capacity they are
    // the positions in [samples].
    private var writtenFrames = 0L
    private var readFrames = 0L

    /** Frames queued and not yet read. */
    val bufferedFrames: Int
        get() = lock.withLock { queued() }

    /**
     * Copies up to [frames] frames of [source], starting at frame [offsetFrames], into the queue,
     * as many as fit without queueing more than [limitFrames] in all. Returns how many it copied; never waits.
     */
    fun offer(
        source: ShortArray,
        offsetFrames: Int,
        frames: Int,
        limitFrames: Int = capacityFrames,
    ): Int = lock.withLock {
        val count = min(frames, min(limitFrames, capacityFrames) - queued())
        if (count <= 0) return@withLock 0
        val start = ((writtenFrames % capacityFrames) * channels).toInt()
        val sampleCount = count * channels
        val firstPart = min(sampleCount, samples.size - start)
        val sourceStart = offsetFrames * channels
        source.copyInto(samples, start, sourceStart, sourceStart + firstPart)
        source.copyInto(samples, 0, sourceStart + firstPart, sourceStart + sampleCount)
        writtenFrames += count
        count
    }

    /**
     * Fills [target] with up to [frames] queued frames as floats in `-1.0..1.0` and returns how many
     * it wrote, fewer when the queue holds fewer.
     */
    fun read(target: FloatArray, frames: Int): Int = lock.withLock {
        val count = min(frames, queued())
        if (count <= 0) return@withLock 0
        var index = ((readFrames % capacityFrames) * channels).toInt()
        for (sample in 0 until count * channels) {
            target[sample] = toFloat(samples[index])
            index++
            if (index == samples.size) index = 0
        }
        readFrames += count
        spaceFreed.signalAll()
        count
    }

    /**
     * Waits up to [timeoutNanos] for room to queue at least one frame within [limitFrames]. Returns whether
     * there is room. An interrupt ends the wait early and stays set on the thread.
     */
    fun awaitSpace(timeoutNanos: Long, limitFrames: Int = capacityFrames): Boolean = lock.withLock {
        if (queued() < limitFrames) return@withLock true
        try {
            spaceFreed.await(timeoutNanos, TimeUnit.NANOSECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        queued() < limitFrames
    }

    /** Drops every queued frame and wakes a writer waiting for room. */
    fun clear() = lock.withLock {
        readFrames = writtenFrames
        spaceFreed.signalAll()
    }

    private fun queued(): Int = (writtenFrames - readFrames).toInt()

    companion object {
        /**
         * The 16-bit to float scale. SAGE's desktop output converts back with `× 32767` and rounds,
         * so every sample but `-32768` (which clamps to `-32767`) comes back bit-identical.
         */
        const val PCM_FULL_SCALE = 32_767f

        fun toFloat(sample: Short): Float = sample / PCM_FULL_SCALE
    }
}
