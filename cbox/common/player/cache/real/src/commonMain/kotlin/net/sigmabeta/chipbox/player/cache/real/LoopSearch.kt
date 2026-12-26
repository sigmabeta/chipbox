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
import net.sigmabeta.sage.logging.Hatchet

/**
 * Where a render's loop search saves its answer.
 *
 * Supplying one to [RealPcmTrackSourceFactory] is what turns loop searching on. No app does yet: it
 * stays off until playback follows a length that changes while the track plays
 * ([net.sigmabeta.chipbox.player.cache.PcmTrackSource.playLengthMs]).
 */
fun interface LoopSearchStore {
    /**
     * Saves what detector version [detectorVersion] found: the length to play in milliseconds, without
     * the fade, or null for no loop. [track] is the track as it was opened, so its `fileStamp` is the
     * one from before the search. Called once the cache file is sealed at that length, so the render is
     * known to reach it; a search that ends before then saves nothing. Returns false when the answer
     * was refused. Refusals and exceptions are only logged; playback never waits for this call.
     */
    suspend fun save(track: Track, detectorVersion: Int, detectedLengthMs: Long?): Boolean
}

/** Whether rendering this track should also search for its loop: made-up length, not yet searched. */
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

    /** What to save once the file is sealed: the length found, or null for no loop. */
    private var detectedMs: Long? = null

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
        detectedMs = (detection as? LoopDetection.Found)
            ?.let { loopPlayLengthMs(it.loopStartSec, it.loopLengthSec) }
        val lengthMs = detectedMs ?: DEFAULT_LENGTH_MS
        finalLengthMs = lengthMs
        sealFrame = framesAt(lengthMs + track.fadeLengthMs)
        val play = window { it.endingAt(lengthMs) }
        writeUntilFrame = maxOf(sealFrame, play.endFrame)
        val applied = if (play.lengthMs == null) "from the next play" else "from this play"
        hatchet.i("Loop search of ${track.title}: $detection; $lengthMs ms $applied.")
    }

    /**
     * This play ending at the answer's length, or unchanged when it is too late for that: the cursor
     * has passed the new length, or has reached the planned one, where the fade begins.
     */
    private fun PlayWindow.endingAt(lengthMs: Long): PlayWindow =
        if (cursor <= framesAt(lengthMs) && cursor < plannedFrames) {
            copy(endFrame = sealFrame, lengthMs = lengthMs)
        } else {
            this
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

    /** Loudness and true peak of the audio that ends at or before [frame]. */
    fun loudnessAt(frame: Long): Pair<Double, Double> {
        val mark = marks.lastOrNull { it.endFrame <= frame }
        return (mark?.loudnessLufs ?: Double.NaN) to (mark?.truePeakDbtp ?: Double.NEGATIVE_INFINITY)
    }

    private fun framesAt(ms: Long): Long = ms * sampleRate / MILLIS_PER_SECOND
}

private const val MILLIS_PER_SECOND = 1_000L

/** Rendered beyond the detector's limit, so that a length rounded up past it is still reached. */
private const val BUDGET_MARGIN_MS = 5_000L
