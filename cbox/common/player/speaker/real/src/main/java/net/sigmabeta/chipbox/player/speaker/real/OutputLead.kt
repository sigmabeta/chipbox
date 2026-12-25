package net.sigmabeta.chipbox.player.speaker.real

import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.Volatile
import net.sigmabeta.sage.audio.output.AudioOutput

/**
 * How far an [AudioOutput] renders ahead of what it has played, at most: once it has played that many
 * more frames, everything rendered before is out.
 *
 * It is measured rather than computed, since an output reports neither its own queue nor the device's.
 * The difference between the frames rendered and [AudioOutput.framesPlayed] is exact only until the
 * first flush (whether the frames it drops count as played depends on the platform) or underrun (the
 * silence counts as played). But an output keeps the same distance for as long as it is open, so the most
 * seen before that holds from then on, and no error adds up.
 *
 * Threading: [onRender] runs on the output's render thread, [restart] there or on the consume coroutine,
 * the rest on the consume coroutine.
 */
internal class OutputLead {
    private val renderedFrames = AtomicLong()

    /** What [renderedFrames] was ahead by when nothing was on its way: at the start. */
    @Volatile
    private var offset = 0L

    @Volatile
    private var startedAt = 0L

    @Volatile
    private var isMeasuring = true

    /** The most frames seen on their way at once. */
    @Volatile
    var frames = 0L
        private set

    /** The output is about to start, empty, with its clock at [framesPlayed]. */
    fun restart(framesPlayed: Long) {
        offset = renderedFrames.get() - framesPlayed
        startedAt = framesPlayed
        frames = 0L
        isMeasuring = true
    }

    fun onRender(frames: Int) {
        renderedFrames.addAndGet(frames.toLong())
    }

    /** Takes a measurement, and returns the frames [output] has played. */
    fun measure(output: AudioOutput): Long {
        // Read first, so that a thread held up between the two reads measures too little, not too much.
        val rendered = renderedFrames.get()
        val played = output.framesPlayed
        if (isMeasuring) frames = maxOf(frames, rendered - offset - played)
        return played
    }

    /** [output] is about to be flushed. Unless it has yet to play what it was first filled with, the
     *  measurement is complete. */
    fun onFlush(output: AudioOutput) {
        val played = measure(output)
        if (frames > 0L && played - startedAt >= frames) isMeasuring = false
    }
}
