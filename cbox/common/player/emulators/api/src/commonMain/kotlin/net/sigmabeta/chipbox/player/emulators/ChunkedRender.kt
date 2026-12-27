package net.sigmabeta.chipbox.player.emulators

import net.sigmabeta.chipbox.player.common.LengthSearch
import net.sigmabeta.chipbox.player.common.LoopDetection
import net.sigmabeta.chipbox.player.common.NO_AUDIO_ERROR_MESSAGE
import net.sigmabeta.chipbox.player.common.RenderCommit
import net.sigmabeta.chipbox.player.common.RenderCommitGate
import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import net.sigmabeta.chipbox.player.common.renderStopError

/**
 * A render driven one buffer at a time through [RenderCommitGate], with the committed frames
 * batched into chunks of up to [chunkFrames]: the web emulator worker's render, without its
 * messaging, so the same decisions can be compared with the in-process cache writer's.
 *
 * [emulator] must have its track loaded. Each [step] renders one [RENDER_BUFFER_FRAMES]-frame buffer and
 * returns what is ready to send, in order: nothing while frames accumulate or silence is held, a
 * [Output.Chunk] when a chunk is full (two when a held gap closes a partial chunk first), and an
 * [Output.End] as the render's last output. The end decisions match the in-process writer's: a
 * core that produces nothing ends cleanly when it declared its end or audio was already committed,
 * fails with its own error, or (with no error, not over and no committed audio) fails with the
 * shared [NO_AUDIO_ERROR_MESSAGE]; the gate's `NoAudio` fails with [NO_AUDIO_ERROR_MESSAGE]; its
 * `Ended` trims trailing silence. Pending frames are sent before any end, a failed one included:
 * the in-process writer has appended every committed buffer by the time the core fails, so
 * playback reaches the same point and the last loudness figure is the same.
 *
 * A chunk starts with the held zero frames that precede it ([Output.Chunk.zeroFramesBefore]), so a
 * gap ends any partial chunk before it. A chunk is sent as soon as another buffer might not fit.
 *
 * With [searchForLoop] the committed audio, held zero frames first, also feeds a [LengthSearch], as the
 * in-process render does. Its answer goes out once, as an [Output.LoopSearched]: right after the audio
 * that decided it, which closes the pending chunk early, or before the [Output.End]. A render that fails
 * sends one only if the search was holding it back. A core that reports no sample rate isn't searched. A
 * long held gap is searched over several [step]s that render nothing, because a caller can only
 * yield between steps and the detector would take most of a second for all of it.
 */
class ChunkedRender(private val emulator: Emulator, chunkFrames: Int, searchForLoop: Boolean = false) {
    /** What one [step] produced. */
    sealed interface Output {
        /**
         * [zeroFramesBefore] zero frames, then the [frames] interleaved stereo frames of [pcm] (an
         * array of its own, exactly that long). The loudness covers everything committed so far.
         */
        class Chunk(
            val zeroFramesBefore: Long,
            val frames: Int,
            val pcm: ShortArray,
            val loudnessLufs: Double,
            val truePeakDbtp: Double,
        ) : Output

        /** The loop search's answer, never [LoopDetection.Searching]. */
        class LoopSearched(val detection: LoopDetection) : Output

        /** The render is over: ended ([error] null, [trimmed] set when trailing silence was cut) or failed. */
        class End(
            val error: String?,
            val loudnessLufs: Double,
            val truePeakDbtp: Double,
            val trimmed: RenderCommit.Ended? = null,
        ) : Output
    }

    private val chunkFrames = chunkFrames.coerceAtLeast(RENDER_BUFFER_FRAMES)
    private val gate = RenderCommitGate(emulator.getSampleRateInternal())
    private val scratch = ShortArray(RENDER_BUFFER_FRAMES * SHORTS_PER_FRAME)
    private var pending = ShortArray(this.chunkFrames * SHORTS_PER_FRAME)
    private var pendingFrames = 0
    private var pendingZeros = 0L
    private var hasCommittedAudio = false

    /** Null once it has answered. */
    private var search = emulator.getSampleRateInternal()
        .takeIf { searchForLoop && it > 0 }
        ?.let(::LengthSearch)

    /** The buffer in [scratch], while the search hasn't taken all of the gap before it. */
    private var awaitingGap: RenderCommit.Commit? = null
    private var gapFramesToSearch = 0L

    /** Every frame the emulator produced so far, held silence included. */
    var framesRendered = 0L
        private set

    /** The emulator's diagnostics after the latest buffer. */
    var diagnostics: String? = null
        private set

    /** Whether an [Output.End] has been returned; [step] must not be called after that. */
    var ended = false
        private set

    fun step(): List<Output> {
        check(!ended) { "The render has already ended" }
        return awaitingGap?.let(::searchGap) ?: renderBuffer()
    }

    private fun renderBuffer(): List<Output> {
        val frames = emulator.generateBuffer(scratch)
        framesRendered += frames.coerceAtLeast(0)
        diagnostics = emulator.getDiagnostics()
        if (frames <= 0) {
            val error = renderStopError(emulator.getLastError(), emulator.trackOver, hasCommittedAudio)
            return finish(null, error)
        }
        return when (val commit = gate.onBuffer(scratch, frames)) {
            RenderCommit.Hold -> emptyList()

            // Nothing was committed before NoAudio, so there is nothing pending to send.
            RenderCommit.NoAudio -> finish(null, NO_AUDIO_ERROR_MESSAGE)

            is RenderCommit.Ended -> {
                hasCommittedAudio = true
                finish(commit)
            }

            is RenderCommit.Commit -> {
                hasCommittedAudio = true
                gapFramesToSearch = if (search == null) 0L else commit.zeroFramesBefore
                searchGap(commit)
            }
        }
    }

    /**
     * After [step] threw (the core failed inside a buffer): the frames committed before that
     * buffer as a last chunk, if there are any, and then the answer the search was holding back, if it
     * was. Ends the render. The in-process writer has appended those buffers by the time its core throws,
     * so the worker sends this before reporting the crash, and playback reaches the same point.
     */
    fun takePendingAfterFailure(): List<Output> {
        ended = true
        return listOfNotNull(takePending(), search?.onFailed()?.let(::takeAnswer))
    }

    /** Feeds the search up to a buffer's worth of the gap before [commit], and commits it after the last. */
    private fun searchGap(commit: RenderCommit.Commit): List<Output> {
        val frames = minOf(gapFramesToSearch, RENDER_BUFFER_FRAMES.toLong())
        val _ = search?.onSilentFrames(frames.toInt())
        gapFramesToSearch -= frames
        awaitingGap = commit.takeIf { gapFramesToSearch > 0L }
        return if (awaitingGap == null) commitAndSearch(commit) else emptyList()
    }

    /** Commits the buffer in [scratch] and feeds it to the search, which has taken the gap before it. */
    private fun commitAndSearch(commit: RenderCommit.Commit): List<Output> {
        val committed = commit(commit)
        val answer = search?.onBuffer(scratch, commit.frames)?.let(::takeAnswer) ?: return committed
        return committed + listOfNotNull(takePending(), answer)
    }

    /** The output for [detection], which ends the search, or null while it goes on. */
    private fun takeAnswer(detection: LoopDetection): Output.LoopSearched? {
        if (detection == LoopDetection.Searching) return null
        search = null
        return Output.LoopSearched(detection)
    }

    private fun commit(commit: RenderCommit.Commit): List<Output> {
        var before: Output? = null
        val fits = pendingFrames + commit.frames <= chunkFrames
        if (pendingFrames > 0 && (commit.zeroFramesBefore > 0 || !fits)) before = takeChunk()
        if (pendingFrames == 0) pendingZeros = commit.zeroFramesBefore
        scratch.copyInto(pending, pendingFrames * SHORTS_PER_FRAME, 0, commit.frames * SHORTS_PER_FRAME)
        pendingFrames += commit.frames
        val after = if (pendingFrames + RENDER_BUFFER_FRAMES > chunkFrames) takeChunk() else null
        return listOfNotNull(before, after)
    }

    private fun takePending(): Output.Chunk? = if (pendingFrames > 0 || pendingZeros > 0L) takeChunk() else null

    private fun takeChunk(): Output.Chunk {
        val shorts = pendingFrames * SHORTS_PER_FRAME
        val pcm = if (shorts == pending.size) pending else pending.copyOf(shorts)
        val chunk = Output.Chunk(pendingZeros, pendingFrames, pcm, gate.loudnessLufs, gate.truePeakDbtp)
        pending = ShortArray(chunkFrames * SHORTS_PER_FRAME)
        pendingFrames = 0
        pendingZeros = 0L
        return chunk
    }

    private fun finish(trimmed: RenderCommit.Ended?, error: String? = null): List<Output> {
        val last = takePending()
        val detection = if (error == null) search?.onFinished() else search?.onFailed()
        ended = true
        val answer = detection?.let(::takeAnswer)
        return listOfNotNull(last, answer, Output.End(error, gate.loudnessLufs, gate.truePeakDbtp, trimmed))
    }
}
