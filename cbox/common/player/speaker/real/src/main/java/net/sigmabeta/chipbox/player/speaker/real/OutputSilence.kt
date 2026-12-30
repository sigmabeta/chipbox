package net.sigmabeta.chipbox.player.speaker.real

import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import net.sigmabeta.chipbox.player.speaker.OutputSilenceInfo
import net.sigmabeta.sage.audio.output.AudioOutput
import net.sigmabeta.sage.audio.output.AudioStreamFacts
import net.sigmabeta.sage.logging.Hatchet

/**
 * Tells the silence an [AudioOutput] is meant to play from the silence it plays because audio came late,
 * and reports the latter.
 *
 * To an output, a render that returns too few frames means that the source fell behind: it counts them
 * and warns. So while the speaker has nothing to queue ([expect]), [render] writes the silence itself.
 * Only later is it known what that silence was. If the speaker ran dry ([ranDry]) it has said so, and
 * otherwise, if more audio came after all ([audioQueued]), it was a gap in the music, which is added to the
 * output's own count. A gap may have a pause or a reopened stream in it ([interrupted]): what those add to
 * it, up to the first audio after them, is left out. If the stream is reopened in a gap, the gap counts for
 * the new stream once audio comes. But it may not be counted at all: the speaker can find the new stream with
 * nothing to play yet, and then reports that it ran dry.
 *
 * A render that is under way when the count is taken may leave its silence out: one render window at most for
 * each time a gap is interrupted, and one at its end.
 *
 * Threading: [render] runs on the output's render thread, and neither locks (but for the ring), logs nor
 * allocates. [interrupted], [closed] and [reopened] run there too, once the stream has failed. The rest is
 * for the consume coroutine.
 */
internal class OutputSilence(
    private val hatchet: Hatchet,
    private val timeSource: TimeSource,
    private val publish: (OutputSilenceInfo) -> Unit,
) {
    @Volatile
    private var isExpected = true

    private var isDry = true

    /** Silence written by [render] that is either a gap or not, depending on what comes next. */
    private val undecidedFrames = FrameTally()

    /** Guards what is reported, from here down. */
    private val reportLock = Any()

    /** Undecided silence from before an interruption. */
    private var heldFrames = 0L

    /** From [interrupted] until audio is queued: silence is the interruption's meanwhile, also once playback
     *  goes on, since the ring may be empty by then. */
    private var isInterrupted = false

    private var isOpen = false
    private var gapFrames = 0L
    private var logged = NONE
    private var lastLog: TimeMark? = null
    private var lastSample: TimeMark? = null

    /** Fills [target] from [ring], as an [net.sigmabeta.sage.audio.output.AudioRenderer] does. */
    fun render(ring: PcmRing, target: FloatArray, frames: Int): Int {
        // Both read before the ring is: audio is queued before the one is taken and the other cleared.
        val mark = undecidedFrames.mark()
        val mayFill = isExpected
        val read = ring.read(target, frames)
        if (read == frames || !mayFill) return read
        target.fill(0f, read * ring.channels, frames * ring.channels)
        undecidedFrames.add(frames - read, mark)
        return frames
    }

    /** The speaker has nothing to queue until [audioQueued]. */
    fun expect() {
        isExpected = true
    }

    /** The output is about to be paused or reopened: keep the silence so far, and leave out what comes now. */
    fun interrupted() = synchronized(reportLock) {
        val frames = undecidedFrames.take()
        if (!isInterrupted) heldFrames += frames
        isInterrupted = true
    }

    /** The speaker has reported that it ran dry, or dropped its audio, so silence before the next
     *  [audioQueued] is no gap. */
    fun ranDry() {
        isDry = true
    }

    /** Audio was put in the ring. */
    fun audioQueued() {
        if (!isExpected) return
        synchronized(reportLock) {
            isExpected = false
            val frames = undecidedFrames.take()
            if (!isDry) gapFrames += if (isInterrupted) heldFrames else heldFrames + frames
            heldFrames = 0L
            isInterrupted = false
        }
        isDry = false
    }

    /** The output has opened a stream, which counts from 0. A gap may have ended since the last one [closed]. */
    fun opened(facts: AudioStreamFacts) = synchronized(reportLock) {
        isOpen = true
        logged = NONE
        lastLog = null
        lastSample = timeSource.markNow()
        publish(facts.silence())
    }

    /** Publish the counts of [output], and log them if they grew, at most every [LOG_INTERVAL]. Does
     *  nothing within [SAMPLE_INTERVAL] of the last time, unless [isForced]. */
    fun sample(output: AudioOutput, isForced: Boolean = false) = synchronized(reportLock) {
        if (!isOpen || (!isForced && !lastSample.isOlderThan(SAMPLE_INTERVAL))) return@synchronized
        lastSample = timeSource.markNow()
        val silence = output.streamFacts.silence()
        publish(silence)
        if (silence.hasGrownSince(logged) && lastLog.isOlderThan(LOG_INTERVAL)) {
            hatchet.w("The audio output played silence in the music: ${silence.describe()}.")
            logged = silence
            lastLog = timeSource.markNow()
        }
    }

    /** The stream closes, or has closed; [facts] are its last. Logs the counts, once for each stream. */
    fun closed(facts: AudioStreamFacts) = synchronized(reportLock) {
        if (isOpen) {
            val silence = facts.silence()
            publish(silence)
            hatchet.i("Silence the audio output played in the music until it closed: ${silence.describe()}.")
        }
        isOpen = false
        // Also when it was closed already, for a gap that ended while it failed to reopen.
        gapFrames = 0L
    }

    /** The output has opened another stream after the last one [closed], while the speaker went on. */
    fun reopened(facts: AudioStreamFacts) = synchronized(reportLock) {
        // With audio on its way all along, no [audioQueued] would end the interruption.
        if (!isExpected) isInterrupted = false
        opened(facts)
    }

    private fun AudioStreamFacts.silence() = OutputSilenceInfo(shortfallFrames + gapFrames, underrunFrames)

    private fun OutputSilenceInfo.hasGrownSince(earlier: OutputSilenceInfo) =
        shortfallFrames > earlier.shortfallFrames || (underrunFrames ?: 0L) > (earlier.underrunFrames ?: 0L)

    private fun OutputSilenceInfo.describe() =
        "$shortfallFrames frames not there in time, ${underrunFrames ?: "an unknown number of"} frames underrun"

    private fun TimeMark?.isOlderThan(age: Duration) = this == null || elapsedNow() >= age

    private companion object {
        val NONE = OutputSilenceInfo(shortfallFrames = 0L, underrunFrames = null)

        /** Reading the facts takes the output's lock on the desktop, so not for every buffer. */
        val SAMPLE_INTERVAL = 1.seconds
        val LOG_INTERVAL = 10.seconds
    }
}
