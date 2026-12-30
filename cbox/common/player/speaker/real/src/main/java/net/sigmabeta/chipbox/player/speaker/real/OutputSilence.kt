package net.sigmabeta.chipbox.player.speaker.real

import java.util.concurrent.atomic.AtomicLong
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
 * output's own count.
 *
 * Threading: [render] runs on the output's render thread, and neither locks (but for the ring), logs nor
 * allocates. [reopened] runs there too, once the stream has failed. The rest is for the consume coroutine.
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
    private val undecidedFrames = AtomicLong()

    /** Guards what is reported, from here down. */
    private val reportLock = Any()

    private var isOpen = false
    private var gapFrames = 0L
    private var logged = NONE
    private var lastLog: TimeMark? = null
    private var lastSample: TimeMark? = null

    /** Fills [target] from [ring], as an [net.sigmabeta.sage.audio.output.AudioRenderer] does. */
    fun render(ring: PcmRing, target: FloatArray, frames: Int): Int {
        // Read before the ring is: audio is queued before this is cleared, so it can't be missed.
        val mayFill = isExpected
        val read = ring.read(target, frames)
        if (read == frames || !mayFill) return read
        target.fill(0f, read * ring.channels, frames * ring.channels)
        undecidedFrames.addAndGet((frames - read).toLong())
        return frames
    }

    /** The speaker has nothing to queue until [audioQueued]. */
    fun expect() {
        isExpected = true
    }

    /** The output has played all that it was given, so silence up to [audioQueued] is no gap. */
    fun ranDry() {
        isDry = true
    }

    /** Forget the silence so far: playback was interrupted on purpose. */
    fun forgive() {
        undecidedFrames.set(0L)
    }

    /** Audio was put in the ring. */
    fun audioQueued() {
        if (!isExpected) return
        isExpected = false
        val frames = undecidedFrames.getAndSet(0L)
        if (!isDry) synchronized(reportLock) { gapFrames += frames }
        isDry = false
    }

    /** The output has opened a stream, which counts from 0. */
    fun opened(facts: AudioStreamFacts) = synchronized(reportLock) {
        isOpen = true
        gapFrames = 0L
        forgive()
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
        if (!isOpen) return@synchronized
        isOpen = false
        val silence = facts.silence()
        publish(silence)
        hatchet.i("Silence the audio output played in the music until it closed: ${silence.describe()}.")
    }

    /** The output closed a stream, whose last facts were [before], and opened another. */
    fun reopened(before: AudioStreamFacts, now: AudioStreamFacts) = synchronized(reportLock) {
        closed(before)
        opened(now)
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
