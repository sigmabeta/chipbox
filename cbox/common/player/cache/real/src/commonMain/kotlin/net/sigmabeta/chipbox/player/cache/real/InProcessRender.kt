package net.sigmabeta.chipbox.player.cache.real

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.common.LengthSearch
import net.sigmabeta.chipbox.player.common.LoopDetection
import net.sigmabeta.chipbox.player.common.NO_AUDIO_ERROR_MESSAGE
import net.sigmabeta.chipbox.player.common.RenderCommit
import net.sigmabeta.chipbox.player.common.RenderCommitGate
import net.sigmabeta.chipbox.player.common.renderStopError
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.RENDER_BUFFER_FRAMES
import net.sigmabeta.sage.logging.Hatchet
import okio.FileSystem
import okio.Path

/**
 * The default [LiveRenderLauncher]: the emulator runs in this process, on [emulatorDispatcher]
 * (tracks share one emulator per core, and it may be driven by one thread at a time), through an
 * [EmulatorPcmSource], and [InProcessCommittedRender] gates its buffers where the cache writer
 * runs. This is what Android and desktop execute.
 */
class InProcessRenderLauncher(
    private val fileSystem: FileSystem,
    private val hatchet: Hatchet,
    private val emulatorDispatcher: CoroutineDispatcher,
) : LiveRenderLauncher {

    // Loads the emulator's native library before a render starts. The in-process (JVM/Android)
    // cores load up front, so this is the default no-op there; selection may already have loaded a
    // backend whose extension list needs the module (vgmstream), and the call is idempotent. (Web
    // renders do not use this launcher: WorkerRenderLauncher loads the WASM module in the worker.)
    override suspend fun prepare(emulator: Emulator) = emulator.ensureNativeLibReady()

    override val searchesForLoops: Boolean get() = true

    override suspend fun start(
        emulator: Emulator,
        track: Track,
        stagedFile: Path,
        stagingTrackDir: Path,
    ): CommittedRender = start(emulator, track, stagedFile, stagingTrackDir, searchForLoop = false)

    override suspend fun start(
        emulator: Emulator,
        track: Track,
        stagedFile: Path,
        stagingTrackDir: Path,
        searchForLoop: Boolean,
    ): CommittedRender {
        // Construct on the emulator thread: the constructor calls into the native core
        // (loadTrack), which must not run concurrently with another track's generate/teardown of
        // the shared emulator.
        var built: EmulatorPcmSource? = null
        try {
            withContext(emulatorDispatcher) {
                built = EmulatorPcmSource(
                    emulator = emulator,
                    track = track,
                    stagedFile = stagedFile,
                    stagingTrackDir = stagingTrackDir,
                    fileSystem = fileSystem,
                    hatchet = hatchet,
                    emulatorDispatcher = emulatorDispatcher,
                    // The cache writer measures every committed buffer (after trailing-silence
                    // trimming) and stores/reports that figure; measuring the same frames again
                    // inside the emulator source would be a second full BS.1770 pass for an
                    // unused value.
                    measureLoudness = false,
                )
            }
            return InProcessCommittedRender(checkNotNull(built), searchForLoop)
        } catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) {
            // withContext throws if the caller was cancelled while the source was being built,
            // even when it was built: tear it down (which also deletes the directory). A source
            // that was never built leaves only the directory to delete.
            val orphan = built
            if (orphan != null) {
                tearDownOrphan(orphan, failure)
            } else {
                fileSystem.deleteRecursively(stagingTrackDir, mustExist = false)
            }
            throw failure
        }
    }

    /**
     * Closes a source nobody will own. A teardown that fails is logged and kept as suppressed on
     * [failure], which the caller still receives: a cancelled caller must see its cancellation.
     */
    private suspend fun tearDownOrphan(orphan: EmulatorPcmSource, failure: Throwable) {
        try {
            withContext(NonCancellable) { orphan.close() }
        } catch (@Suppress("TooGenericExceptionCaught") teardown: Throwable) {
            hatchet.e("Tearing down an abandoned render's emulator failed: ${teardown.message}")
            failure.addSuppressed(teardown)
        }
    }
}

/**
 * Gates an in-process live [PcmTrackSource] (an [EmulatorPcmSource] in production, a scripted fake
 * in tests) through [RenderCommitGate], one [RENDER_BUFFER_FRAMES]-frame buffer at a time.
 *
 * A source that stops producing frames with no error, not declared over, before any audible frame
 * was committed fails with [NO_AUDIO_ERROR_MESSAGE] instead of finishing an empty render; a
 * declared end or a stop after committed audio finishes normally (see [renderStopError]).
 *
 * With [searchForLoop] the committed audio, and nothing else, also feeds a [LengthSearch], whose
 * answer goes out as a [RenderStep.LoopSearched]. A source that reports no sample rate isn't searched.
 * While it is on, a source that throws ends the render with a [RenderStep.Failed] instead, so that the
 * writer learns how much had been rendered.
 */
internal class InProcessCommittedRender(
    private val source: PcmTrackSource,
    searchForLoop: Boolean = false,
) : CommittedRender {

    override val sampleRate: Int = source.sampleRate

    override val totalFrames: Long? = source.totalFrames

    private val gate = RenderCommitGate(source.sampleRate)

    private val scratch = ShortArray(RENDER_BUFFER_FRAMES * 2)

    private var hasCommittedAudio = false

    /** Every frame the source produced, held silence included. */
    private var framesRendered = 0L

    private val searchesForLoop = searchForLoop && source.sampleRate > 0

    /** Null once it has answered. */
    private var search = if (searchesForLoop) LengthSearch(source.sampleRate) else null

    /** The step after the one last returned, when both came from the same buffer. */
    private var queued: RenderStep? = null

    override suspend fun next(): RenderStep {
        val ready = queued
        queued = null
        return ready ?: searched(if (searchesForLoop) renderOrFail() else render())
    }

    /** Feeds the loop search with [step], and returns the step to send for it. */
    private fun searched(step: RenderStep): RenderStep {
        val detection = search?.let { search(it, step) } ?: LoopDetection.Searching
        if (detection == LoopDetection.Searching) return step
        search = null
        val answer = RenderStep.LoopSearched(detection)
        // An answer follows the audio that decided it, but comes before the end of the render.
        val isAnswerNext = step is RenderStep.Chunk
        queued = if (isAnswerNext) answer else step
        return if (isAnswerNext) step else answer
    }

    private fun search(searching: LengthSearch, step: RenderStep): LoopDetection = when (step) {
        is RenderStep.Chunk -> {
            // A held gap is shorter than the silence timeout, so its frame count fits an Int.
            val _ = searching.onSilentFrames(step.zeroFramesBefore.toInt())
            searching.onBuffer(step.pcm, step.frames)
        }

        is RenderStep.Finished -> searching.onFinished()

        is RenderStep.Failed -> searching.onFailed()

        is RenderStep.LoopSearched -> LoopDetection.Searching
    }

    private suspend fun renderOrFail(): RenderStep = try {
        render()
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") crash: Throwable) {
        failed("Writer crash: ${crash.message}")
    }

    private suspend fun render(): RenderStep {
        var step: RenderStep? = null
        while (step == null) {
            // source.readFrames is effectively synchronous, so without an explicit cooperation
            // point the writer never observes cancelAndJoin from close() — the user's skip-track
            // request would stall until the whole track finished rendering. yield() also lets the
            // consumer coroutine run between buffers.
            yield()
            val framesGenerated = source.readFrames(scratch)
            framesRendered += framesGenerated.coerceAtLeast(0)
            step = if (framesGenerated <= 0) {
                endOfRender()
            } else {
                gated(gate.onBuffer(scratch, framesGenerated))
            }
        }
        return step
    }

    /** The emulator produced nothing: the track is over, ended cleanly, or failed. */
    private fun endOfRender(): RenderStep {
        val error = renderStopError(source.getLastError(), source.isOver, hasCommittedAudio)
        return if (error == null) finished(null) else failed(error)
    }

    /** The step for one gated buffer, or null to read on (a held silent buffer). */
    private fun gated(commit: RenderCommit): RenderStep? = when (commit) {
        // Hold this silent buffer — only commit it if audible audio follows.
        RenderCommit.Hold -> null

        // No audible buffer appeared before the shared timeout, so don't seal an empty,
        // "complete" cache entry that every future play would serve back instantly as a
        // silent track.
        RenderCommit.NoAudio -> failed(NO_AUDIO_ERROR_MESSAGE)

        is RenderCommit.Ended -> {
            hasCommittedAudio = true
            finished(commit)
        }

        is RenderCommit.Commit -> {
            hasCommittedAudio = true
            RenderStep.Chunk(
                zeroFramesBefore = commit.zeroFramesBefore,
                pcm = scratch,
                frames = commit.frames,
                loudnessLufs = gate.loudnessLufs,
                truePeakDbtp = gate.truePeakDbtp,
            )
        }
    }

    private fun failed(message: String) = RenderStep.Failed(message, framesRendered)

    private fun finished(trimmed: RenderCommit.Ended?) =
        RenderStep.Finished(gate.loudnessLufs, gate.truePeakDbtp, trimmed)

    override fun getDiagnostics(): String? = source.getDiagnostics()

    override suspend fun close() {
        // As the cache writer always closed its live source: a failed teardown is not the
        // caller's problem.
        try {
            source.close()
        } catch (_: Throwable) {
        }
    }
}
