package net.sigmabeta.chipbox.player.cache.real

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.player.common.LOOP_DETECTOR_VERSION
import net.sigmabeta.chipbox.player.common.LOOP_SEARCH_LIMIT_SECONDS
import net.sigmabeta.chipbox.player.common.LoopDetection
import net.sigmabeta.chipbox.player.common.loopPlayLengthMs
import net.sigmabeta.chipbox.player.common.nextLoopEndMs
import net.sigmabeta.sage.logging.Hatchet

/**
 * Where a render's loop search saves its answer.
 *
 * Supplying one to [RealPcmTrackSourceFactory] is what turns loop searching on, as every
 * app does. Playback must then follow a length that changes while the track plays
 * ([net.sigmabeta.chipbox.player.cache.PcmTrackSource.playLengthMs]).
 */
fun interface LoopSearchStore {
    /**
     * Saves what detector version [detectorVersion] found: the length to play in milliseconds, without
     * the fade, or null when it found neither a loop nor an end. [track] is the track as it was opened, so
     * its `fileStamp` is the one from before the search. Called once the cache file is sealed at that
     * length, so the render is known to reach it; a search that ends before then saves nothing. Returns
     * false when the answer was refused. Refusals and exceptions are only logged; playback never waits for
     * this call.
     */
    suspend fun save(track: Track, detectorVersion: Int, detectedLengthMs: Long?): Boolean
}

/** Whether rendering this track should also search for its length: made-up length, not yet searched. */
internal val Track.needsLoopSearch: Boolean
    get() = hasMadeUpLength && loopDetectorVersion < LOOP_DETECTOR_VERSION

/** This track with enough length for its render to reach the detector's limit before it ends. */
internal fun Track.withLoopSearchBudget(): Track =
    copy(trackLengthMs = maxOf(trackLengthMs, LOOP_SEARCH_LIMIT_SECONDS * MILLIS_PER_SECOND + BUDGET_MARGIN_MS))

/**
 * The part of the cache file one play covers. The cursor and the end are one immutable value, so that
 * moving the cursor and ending the play early can't both happen on an outdated view of the other.
 */
internal data class PlayWindow(
    val cursor: Long = 0L,
    /** The play is over here, however much more is rendered. */
    val endFrame: Long = Long.MAX_VALUE,
    /** The length a loop search gave this play, or null while it has the track's own. */
    val lengthMs: Long? = null,
)

/** What becomes of a searching render that failed. */
internal enum class FailedRenderOutcome {
    /** The play lost audio it needed. */
    ERROR,

    /** The play has its audio, but the file isn't kept and nothing is saved. */
    ABANDON,

    /** Everything the file needs was rendered, as if the track had ended there. */
    SEAL,
}

/**
 * One render's loop search: the length [track] was planned to have, the answer once it is known, and
 * what both mean for the cache file and the play. Confined to the cache writer's coroutine, except for
 * [plannedWindow] and [plannedFrames].
 */
internal class LoopSearch(
    private val track: Track,
    private val sampleRate: Int,
    private val store: LoopSearchStore,
    private val hatchet: Hatchet,
    dispatcher: CoroutineDispatcher,
) {
    private class LoudnessMark(val endFrame: Long, val loudnessLufs: Double, val truePeakDbtp: Double)

    /** The planned length without the fade. */
    val plannedFrames: Long = framesAt(track.trackLengthMs)

    private val plannedEndFrame = framesAt(track.trackLengthMs + track.fadeLengthMs)

    /** What the play covers until an answer changes it. */
    val plannedWindow = PlayWindow(endFrame = plannedEndFrame)

    private val marks = ArrayList<LoudnessMark>()

    // Not the writer's scope: closing the track must not cancel a save.
    private val saveScope = CoroutineScope(dispatcher)

    /** The track's length by the answer, without the fade, or null while there is none. */
    var finalLengthMs: Long? = null
        private set

    /** The cache file ends here, or where the audio does if that is earlier. */
    var sealFrame: Long = Long.MAX_VALUE
        private set

    /** Nothing at or past this frame is needed, by the file or by the play. */
    var writeUntilFrame: Long = Long.MAX_VALUE
        private set

    /** What to save once the file is sealed: the length found, or null for neither a loop nor an end. */
    private var detectedMs: Long? = null

    /** The song ends by itself at [sealFrame], so that whatever was rendered after that is silent. */
    private var endsAtSeal = false

    /**
     * Whether [frames] are all that a play ending at [playEndFrame] can't do without: its audio up to
     * there, but no more than it was planned to have before searching for loops existed.
     */
    fun coversPlay(frames: Long, playEndFrame: Long): Boolean = frames >= minOf(plannedEndFrame, playEndFrame)

    /**
     * Decides what a failure after [framesRendered] frames, held silence included, means for a play
     * ending at [playEndFrame]. With no answer yet it counts as no loop if the default length was
     * covered. A track with a detected length keeps it: a failure is no reason to withdraw it.
     */
    fun onFailed(framesRendered: Long, playEndFrame: Long): FailedRenderOutcome {
        if (!coversPlay(framesRendered, playEndFrame)) return FailedRenderOutcome.ERROR
        if (finalLengthMs == null && track.lengthSource != TrackLengthSource.DETECTED) {
            finalLengthMs = DEFAULT_LENGTH_MS
            sealFrame = framesAt(DEFAULT_LENGTH_MS + track.fadeLengthMs)
        }
        val sealable = finalLengthMs != null && framesRendered >= sealFrame
        return if (sealable) FailedRenderOutcome.SEAL else FailedRenderOutcome.ABANDON
    }

    /**
     * Takes the search's answer. [window] applies a change to the play atomically and returns the
     * result.
     */
    fun answer(detection: LoopDetection, window: ((PlayWindow) -> PlayWindow) -> PlayWindow) {
        detectedMs = when (detection) {
            is LoopDetection.Found -> loopPlayLengthMs(detection.loopStartSec, detection.loopLengthSec)
            is LoopDetection.Ended -> msUntil(detection.endFrame)
            LoopDetection.NoLoop, LoopDetection.Searching -> null
        }
        val lengthMs = detectedMs ?: DEFAULT_LENGTH_MS
        finalLengthMs = lengthMs
        val play = if (detection is LoopDetection.Ended) {
            endsAtSeal = true
            sealFrame = detection.endFrame
            // Also when the cursor is past that: there is only silence left to render.
            writeUntilFrame = sealFrame
            window { it.endingWithSong() }
        } else {
            sealFrame = framesAt(lengthMs + track.fadeLengthMs)
            window { it.endingWithFade(lengthMs, detection as? LoopDetection.Found) }
                .also { writeUntilFrame = maxOf(sealFrame, it.endFrame) }
        }
        val playLength = play.lengthMs?.let { "$it ms" } ?: "as planned"
        hatchet.i("Loop search of ${track.title}: $detection; $lengthMs ms, this play $playLength.")
    }

    /**
     * This play fading out after [lengthMs], or if its cursor has passed that, at the end of the next whole
     * [loop]. Unchanged when it is too late for that as well: that end is past the planned one, or the
     * cursor has reached the planned length, where the fade begins.
     */
    private fun PlayWindow.endingWithFade(lengthMs: Long, loop: LoopDetection.Found?): PlayWindow {
        val isInTime = cursor <= framesAt(lengthMs)
        return when {
            cursor >= plannedFrames -> this
            isInTime -> copy(endFrame = sealFrame, lengthMs = lengthMs)
            loop == null -> this
            else -> endingWithLoop(loop)
        }
    }

    private fun PlayWindow.endingWithLoop(loop: LoopDetection.Found): PlayWindow {
        val loopEndMs = nextLoopEndMs(loop.loopStartSec, loop.loopLengthSec, positionMs = msUntil(cursor))
        val end = framesAt(loopEndMs + track.fadeLengthMs)
        return if (end > plannedEndFrame) this else copy(endFrame = end, lengthMs = loopEndMs)
    }

    /**
     * This play ending where the song does, without a fade, or at the cursor if that is past it already.
     * Once the planned fade has begun it goes on, and the length stays the planned one.
     */
    private fun PlayWindow.endingWithSong(): PlayWindow {
        val songEnd = maxOf(sealFrame, cursor)
        return if (cursor >= plannedFrames) {
            copy(endFrame = minOf(plannedEndFrame, songEnd))
        } else {
            copy(endFrame = songEnd, lengthMs = msUntil(songEnd))
        }
    }

    /** Saves the answer on its own, without waiting. Call only once the file is sealed. */
    fun save() {
        val _ = saveScope.launch {
            runCatching { store.save(track, LOOP_DETECTOR_VERSION, detectedMs) }
                .onSuccess { saved -> if (!saved) hatchet.w("Loop search of ${track.title} was not saved: refused.") }
                .onFailure { hatchet.w("Loop search of ${track.title} was not saved: ${it.message}") }
        }
    }

    /** Remembers the loudness measured over everything written up to [endFrame]. */
    fun markLoudness(endFrame: Long, loudnessLufs: Double, truePeakDbtp: Double) {
        marks += LoudnessMark(endFrame, loudnessLufs, truePeakDbtp)
    }

    /**
     * Loudness and true peak of the audio that ends at or before [frame]. For a song that ends by itself
     * they include the silence after it in the same chunk, which counts for nothing: a song shorter than
     * a chunk would have no loudness otherwise.
     */
    fun loudnessAt(frame: Long): Pair<Double, Double> {
        val songEnd = if (endsAtSeal) marks.firstOrNull { it.endFrame >= frame } else null
        val mark = songEnd ?: marks.lastOrNull { it.endFrame <= frame }
        return (mark?.loudnessLufs ?: Double.NaN) to (mark?.truePeakDbtp ?: Double.NEGATIVE_INFINITY)
    }

    private fun framesAt(ms: Long): Long = ms * sampleRate / MILLIS_PER_SECOND

    /** The first whole millisecond by which [frame] frames have played. */
    private fun msUntil(frame: Long): Long = (frame * MILLIS_PER_SECOND + sampleRate - 1) / sampleRate
}

private const val MILLIS_PER_SECOND = 1_000L

/** Rendered beyond the detector's limit, so that a length rounded up past it is still reached. */
private const val BUDGET_MARGIN_MS = 5_000L
