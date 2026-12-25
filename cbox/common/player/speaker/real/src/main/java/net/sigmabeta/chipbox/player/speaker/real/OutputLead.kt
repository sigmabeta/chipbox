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
 * Two limits, both from what happens before the output has first played what it was filled with:
 * - A seek then can add up to an output ring to [frames] on Android, where dropped frames never count as
 *   played. The wait is that much too long while the output stays open.
 * - An underrun of the output's own then makes [frames] too small by the silence it played, if the output
 *   wasn't seen full before. Only Android counts that silence, and it fills its ring before it starts.
 *
 * Threading: [onRender] runs on the output's render thread, [restart] there or on the consume
 * coroutine, the rest on the consume coroutine.
 */
internal class OutputLead {
    private val rendered = AtomicLong()

    /** Every frame the output has asked for, in all. It goes up whenever an output takes audio. */
    val renderedFrames: Long get() = rendered.get()

    /** What [renderedFrames] was ahead by when nothing was on its way: at the start. */
    @Volatile
    private var offset = 0L

    /** The clock from which played frames count towards [firstFill]. */
    @Volatile
    private var startedAt = 0L

    /** What had been measured at the first flush, or 0 before that. */
    @Volatile
    private var firstFill = 0L

    @Volatile
    private var isMeasuring = true

    /** The most frames seen on their way at once. */
    @Volatile
    var frames = 0L
        private set

    /** The output is about to start, empty, with its clock at [framesPlayed]. */
    fun restart(framesPlayed: Long) {
        offset = renderedFrames - framesPlayed
        startedAt = framesPlayed
        firstFill = 0L
        frames = 0L
        isMeasuring = true
    }

    fun onRender(frames: Int) {
        rendered.addAndGet(frames.toLong())
    }

    /** Takes a measurement, and returns the frames [output] has played. */
    fun measure(output: AudioOutput): Long {
        // Read first, so that a thread held up between the two reads measures too little, not too much.
        val renderedBefore = renderedFrames
        val played = output.framesPlayed
        if (isMeasuring) frames = maxOf(frames, renderedBefore - offset - played)
        return played
    }

    /**
     * Flushes [output]. Once it has played as much as it held at the first flush, it has been full, and the
     * measurement is complete. Not as much as [frames], which every flush before that can raise.
     */
    fun flush(output: AudioOutput) {
        val played = measure(output)
        if (firstFill == 0L) firstFill = frames
        if (firstFill > 0L && played - startedAt >= firstFill) isMeasuring = false
        output.flush()
        // Where dropped frames count as played, they are no sign that the output has been full.
        startedAt += output.framesPlayed - played
    }
}
