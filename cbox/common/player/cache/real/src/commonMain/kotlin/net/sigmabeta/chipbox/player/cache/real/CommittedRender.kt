package net.sigmabeta.chipbox.player.cache.real

import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.LoopDetection
import net.sigmabeta.chipbox.player.common.RenderCommit
import net.sigmabeta.chipbox.player.common.RenderCommitGate
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.Path

/**
 * The live render behind a cache miss, already put through the cache writer's commit rule
 * ([RenderCommitGate]): a sequence of [RenderStep]s that the render-ahead cache writer appends to
 * the cache file as they come.
 *
 * Android and desktop render in process (an emulator source on the emulator thread, gated where
 * the writer runs); the web app renders in its emulator worker and receives the committed PCM as
 * messages. Either way the cache file, the watermark and the error texts are the same.
 */
interface CommittedRender {
    /** The emulator's output rate for this track, in Hz. */
    val sampleRate: Int

    /**
     * The track's length in frames, or null when unknown. A render that searches for a loop was given the
     * search's budget for a length, so what it reports, if anything, is that and not the track's.
     */
    val totalFrames: Long?

    /**
     * The next step of the render; suspends until there is one. After a [RenderStep.Finished] or
     * [RenderStep.Failed] there are no more. A [RenderStep.Chunk]'s PCM stays valid only until the
     * next call.
     */
    suspend fun next(): RenderStep

    /** The emulator's latest non-fatal diagnostics, or null. Polled for logging only. */
    fun getDiagnostics(): String?

    /** Stops the render and releases its emulator and staged files. Safe to call more than once. */
    suspend fun close()
}

/** One step of a [CommittedRender]. */
sealed interface RenderStep {
    /**
     * Committed audio: [zeroFramesBefore] zero frames (a held mid-track gap), then [frames]
     * interleaved stereo frames from [pcm]. [loudnessLufs] / [truePeakDbtp] are the measurement
     * of everything committed so far, this chunk included.
     */
    class Chunk(
        val zeroFramesBefore: Long,
        val pcm: ShortArray,
        val frames: Int,
        val loudnessLufs: Double,
        val truePeakDbtp: Double,
    ) : RenderStep

    /**
     * The track ended: the emulator reached its end, or trailing silence was trimmed ([trimmed],
     * whose held frames were never committed). [loudnessLufs] / [truePeakDbtp] are final.
     */
    class Finished(
        val loudnessLufs: Double,
        val truePeakDbtp: Double,
        val trimmed: RenderCommit.Ended? = null,
    ) : RenderStep

    /**
     * The render's loop search is over, with [detection] as its answer (never
     * [LoopDetection.Searching]). Only a render started with `searchForLoop` sends it, once: right
     * after the chunk that decided it, or before [Finished] when the track ended first. A render that
     * fails first sends it only if it had found a loop, or none, and was waiting to see whether the song
     * ends by itself ([net.sigmabeta.chipbox.player.common.LengthSearch]); [Failed] is next then.
     */
    class LoopSearched(val detection: LoopDetection) : RenderStep

    /**
     * The render failed with [message] (an emulator error, or the shared no-audio message).
     * [framesRendered] counts every frame rendered before that, held silence that was never committed
     * included; null when the render can't tell.
     */
    class Failed(val message: String, val framesRendered: Long? = null) : RenderStep

    companion object {
        /**
         * The step a render reported from elsewhere (the web emulator worker) ends with: finished
         * when [error] is null, with the trim when [droppedFrames] is set; failed after
         * [framesRendered] frames otherwise.
         */
        fun ofEnd(
            error: String?,
            loudnessLufs: Double,
            truePeakDbtp: Double,
            droppedFrames: Long?,
            silentFromFrame: Long?,
            framesRendered: Long? = null,
        ): RenderStep = if (error == null) {
            Finished(loudnessLufs, truePeakDbtp, droppedFrames?.let { RenderCommit.Ended(it, silentFromFrame ?: 0L) })
        } else {
            Failed(error, framesRendered)
        }
    }
}

/**
 * How a platform produces the [CommittedRender] for a cache miss. [RealPcmTrackSourceFactory]
 * calls [prepare] before staging the track and [start] once it is staged (or [startInMemory],
 * for a launcher that [takesTrackInMemory]); everything else (the
 * cache key, the warm-hit path, the re-check after staging, the janitor) stays in the factory.
 *
 * The default, [InProcessRenderLauncher], is what Android and desktop run.
 */
interface LiveRenderLauncher {
    /** Readies [emulator]'s backend before the track is staged (a browser module fetch, say). */
    suspend fun prepare(emulator: Emulator)

    /**
     * Starts rendering [track] (as the emulator should see it) from [stagedFile] with [emulator].
     * From this call on, the launcher owns [stagingTrackDir]: it is deleted before this returns or
     * when the returned render closes, and also when this throws.
     */
    suspend fun start(
        emulator: Emulator,
        track: Track,
        stagedFile: Path,
        stagingTrackDir: Path,
    ): CommittedRender

    /**
     * As the other [start]; with [searchForLoop] the render also searches its committed audio for a
     * loop and sends a [RenderStep.LoopSearched]. Only a launcher that [searchesForLoops] is asked to.
     */
    suspend fun start(
        emulator: Emulator,
        track: Track,
        stagedFile: Path,
        stagingTrackDir: Path,
        searchForLoop: Boolean,
    ): CommittedRender = start(emulator, track, stagedFile, stagingTrackDir)

    /**
     * True when [start], or [startInMemory] for a launcher that [takesTrackInMemory], honours
     * `searchForLoop`. The factory never searches with a launcher that
     * doesn't: its render would run for the search's 5 minutes and never answer.
     */
    val searchesForLoops: Boolean get() = false

    /**
     * True when this launcher takes a track's files as bytes ([startInMemory]) instead of staged
     * in a directory ([start]). The factory then never writes the track to its file system, and
     * fetches each chain file once for both the cache key and the render. False by default: the
     * in-process launcher (Android, desktop) stages to its file system as it always has.
     */
    val takesTrackInMemory: Boolean get() = false

    /**
     * Starts rendering [track] (as the emulator should see it) from [staged], the files
     * [stageTrack] would have written. Called instead of [start] when [takesTrackInMemory]. The
     * launcher may take over a file's bytes when [StagedTrackFile.exclusive], and must not
     * change the others.
     */
    suspend fun startInMemory(emulator: Emulator, track: Track, staged: StagedTrack): CommittedRender =
        throw UnsupportedOperationException("${this::class.simpleName} renders tracks staged on a file system")

    /**
     * As the other [startInMemory]; with [searchForLoop] as in [start]. Only a launcher that
     * [searchesForLoops] is asked to search.
     */
    suspend fun startInMemory(
        emulator: Emulator,
        track: Track,
        staged: StagedTrack,
        searchForLoop: Boolean,
    ): CommittedRender = startInMemory(emulator, track, staged)
}
