package net.sigmabeta.chipbox.player.cache.real

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.PcmCacheFormat
import net.sigmabeta.chipbox.player.cache.PcmCacheKey
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.common.LoopDetection
import net.sigmabeta.chipbox.player.emulators.RENDER_BUFFER_FRAMES
import net.sigmabeta.chipbox.utils.formatDecimal
import net.sigmabeta.sage.logging.Hatchet
import kotlin.concurrent.Volatile
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
import okio.FileHandle
import okio.FileSystem

/**
 * Render-ahead [PcmTrackSource]. Owns:
 * - a [CommittedRender] (the live emulator, already put through the cache writer's
 *   [net.sigmabeta.chipbox.player.common.RenderCommitGate]) read by a writer coroutine that races
 *   as fast as the render allows — in process on Android/desktop, in the emulator worker on web
 * - a [PcmCacheFile.Writer] receiving the writer's frames into `<key>.pcm.tmp`
 * - a separate [RandomAccessFile] read handle on the same temp file for the consumer
 * - a [watermark] [MutableStateFlow] that publishes "frames available to read so far"
 *
 * The Generator's read loop calls [readFrames]; if the requested range is already on disk,
 * the call is a direct file read. If the cursor has caught up to the watermark, [readFrames]
 * returns 0 without blocking and reports [awaitingRender]; the generator polls and surfaces
 * render progress so the director — not this source — decides when a wait has stalled.
 *
 * On track end, the writer flips the header to "complete" (sealing `.pcm.tmp`). The `.pcm.tmp`
 * to `.pcm` rename is DEFERRED to [close] — Windows can't rename a file while our read handle is
 * open, so we promote only after it's closed. The next time this track plays,
 * [RealPcmTrackSourceFactory] finds the complete file and returns a [CachedFilePcmSource] instead
 * of going through this class.
 *
 * ### Loop search
 * With a [loopSearchStore] the render was given a longer budget than [track]'s length and sends a
 * [RenderStep.LoopSearched] when it knows the track's loop, or where the song ends by itself. Until then
 * this play is planned to end where [track] says. The answer decides where the file is sealed, and also
 * ends this play there if its cursor is still early enough. If not, the play ends with the loop it is in,
 * or goes on as planned ([LoopSearch]), and the writer renders to the later of the two ends. [window] is
 * what the reader and that decision share. Frames past the sealed end are cut off in [close].
 *
 * The answer is saved only once the file is sealed: a length the core can't render to must never be
 * stored. A render that fails is an error only if this play lost audio it needed; otherwise the file is
 * sealed if everything it needs was rendered ([LoopSearch.onFailed]), or dropped with nothing saved, and
 * the next play searches again.
 */
internal class CachingPcmSource(
    private val render: CommittedRender,
    private val writer: PcmCacheFile.Writer,
    fileSystem: FileSystem,
    private val track: Track,
    private val key: PcmCacheKey,
    private val hatchet: Hatchet,
    private val onWriteComplete: () -> Unit = {},
    private val onWriteAbort: () -> Unit = {},
    dispatcher: CoroutineDispatcher,
    loopSearchStore: LoopSearchStore? = null,
) : PcmTrackSource {

    /** Render-ahead over an in-process live [emulatorSource], gated where the writer runs. */
    constructor(
        emulatorSource: PcmTrackSource,
        writer: PcmCacheFile.Writer,
        fileSystem: FileSystem,
        track: Track,
        key: PcmCacheKey,
        hatchet: Hatchet,
        onWriteComplete: () -> Unit = {},
        onWriteAbort: () -> Unit = {},
        dispatcher: CoroutineDispatcher,
        loopSearchStore: LoopSearchStore? = null,
    ) : this(
        render = InProcessCommittedRender(emulatorSource, searchForLoop = loopSearchStore != null),
        writer = writer,
        fileSystem = fileSystem,
        track = track,
        key = key,
        hatchet = hatchet,
        onWriteComplete = onWriteComplete,
        onWriteAbort = onWriteAbort,
        dispatcher = dispatcher,
        loopSearchStore = loopSearchStore,
    )

    override val sampleRate: Int = render.sampleRate

    // A track without a sample rate has no frame positions to plan with, so it isn't searched.
    private val search: LoopSearch? = loopSearchStore
        ?.takeIf { sampleRate > 0 }
        ?.let { LoopSearch(track, sampleRate, it, hatchet, dispatcher) }

    // A searching render reports its longer budget, not the track's length.
    override val totalFrames: Long? = if (search == null) render.totalFrames else search.plannedFrames

    private val window = MutableStateFlow(search?.plannedWindow ?: PlayWindow())

    override val playLengthMs: Long? get() = window.value.lengthMs

    override val isOver: Boolean
        get() {
            val play = window.value
            return play.cursor >= play.endFrame || (writerComplete && play.cursor >= writer.framesWritten)
        }

    /** Writer's high-water mark in frames — how much of this track is on disk and instantly
     *  readable. Reads cleanly even mid-render: the writer publishes to [watermark] after each
     *  buffer it appends. Never more than this play covers. */
    override val cachedFrames: Long
        get() = watermark.value.coerceAtMost(window.value.endFrame).coerceAtLeast(0L)

    // BS.1770 figures of every committed (non-trimmed-silence) buffer, as the render reports them.
    // The writer races well past the play head, so [loudnessLufs]/[truePeakDbtp] settle within
    // the first 400 ms of playback; until then they're NaN / -Infinity and the speaker leaves
    // audio un-normalized.
    @Volatile
    private var measuredLufs: Double = Double.NaN

    @Volatile
    private var measuredTruePeakDbtp: Double = Double.NEGATIVE_INFINITY

    override val loudnessLufs: Double get() = measuredLufs

    override val truePeakDbtp: Double get() = measuredTruePeakDbtp

    private val writerScope = CoroutineScope(dispatcher)

    private val watermark = MutableStateFlow(0L)

    @Volatile
    private var writerComplete = false

    @Volatile
    private var writerError: String? = null

    @Volatile
    private var lastError: String? = null

    private val readHandle: FileHandle = fileSystem.openReadOnly(writer.tempPath)

    private val zeroBuf = ShortArray(RENDER_BUFFER_FRAMES * 2)

    /**
     * Where the last silent gap ends, written or not. Used only by the writer coroutine, which may run
     * as soon as it is launched, so this has to be declared before [writerJob].
     */
    private var gapEndFrame = 0L

    private val writerJob: Job = writerScope.launch {
        val writeStart = TimeSource.Monotonic.markNow()
        try {
            val failure = writeRender()
            when (if (failure == null) FailedRenderOutcome.SEAL else outcomeOf(failure)) {
                FailedRenderOutcome.SEAL -> {
                    seal()
                    search?.save()
                    logWriteComplete(writeStart)
                    LoudnessLog.report(hatchet, track.title, measuredLufs, measuredTruePeakDbtp)
                    runCatching { onWriteComplete() }.onFailure {
                        hatchet.w("onWriteComplete callback failed: ${it.message}")
                    }
                }

                FailedRenderOutcome.ABANDON -> abandonSearch(failure?.message)

                FailedRenderOutcome.ERROR -> {
                    writerError = failure?.message
                    writer.abort()
                    // Bump the watermark so the writer's failure is observable: a reader (or the
                    // generator's render-progress poll) re-reads state and surfaces writerError
                    // instead of spinning on a watermark that an all-silent track never moved.
                    watermark.value = -1L
                    val _ = runCatching { onWriteAbort() }
                }
            }
        } catch (e: CancellationException) {
            // Caller discarded this track mid-render. Drop the partial .pcm.tmp instead of
            // sealing it as complete; next play of this track will cache-miss and start fresh.
            writer.abort()
            val _ = runCatching { onWriteAbort() }
            throw e
        } catch (t: Throwable) {
            // Losing the rest of a silent gap costs this play nothing it would hear.
            val covered = maxOf(writer.framesWritten, gapEndFrame)
            if (search?.coversPlay(covered, window.value.endFrame) == true) {
                // Only the search's extra audio couldn't be written (a full disk, say).
                abandonSearch(t.message)
            } else {
                writerError = "Writer crash: ${t.message}"
                writer.abort()
                val _ = runCatching { onWriteAbort() }
            }
        }
    }

    /** What a failed render means: always an error, unless it was searching for a loop. */
    private fun outcomeOf(failure: RenderStep.Failed): FailedRenderOutcome {
        val rendered = failure.framesRendered ?: writer.framesWritten
        val outcome = search?.onFailed(rendered, window.value.endFrame) ?: FailedRenderOutcome.ERROR
        if (outcome == FailedRenderOutcome.SEAL) {
            hatchet.w("Render of ${track.title} failed after all it needed: ${failure.message}")
        }
        return outcome
    }

    /** Drops the file and the search, and lets this play end with what is written. */
    private fun abandonSearch(reason: String?) {
        hatchet.w("Loop search of ${track.title} stopped: $reason")
        val written = writer.framesWritten
        // A write that failed inside a silent gap left frames that were never published; the reader
        // would wait for them for good.
        watermark.value = written
        window.update { it.copy(endFrame = minOf(it.endFrame, written)) }
        writer.abort()
        val _ = runCatching { onWriteAbort() }
    }

    /**
     * Appends the render's steps until it ends, or until neither the file nor this play needs more.
     * Returns the failure that ended it, or null.
     */
    private suspend fun writeRender(): RenderStep.Failed? {
        var failure: RenderStep.Failed? = null
        var rendering = true
        while (rendering) {
            when (val step = nextStep()) {
                is RenderStep.Chunk -> append(step)

                is RenderStep.LoopSearched -> search?.let { onSearched(it, step.detection) }

                is RenderStep.Finished -> {
                    onFinished(step)
                    rendering = false
                }

                is RenderStep.Failed -> {
                    failure = step
                    rendering = false
                }
            }
            if (search != null && writer.framesWritten >= search.writeUntilFrame) rendering = false
        }
        return failure
    }

    /** The render's next step; one that throws during a loop search counts as failed. */
    private suspend fun nextStep(): RenderStep = try {
        render.next()
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        if (search == null) throw t
        RenderStep.Failed("Writer crash: ${t.message}")
    }

    private fun append(step: RenderStep.Chunk) {
        if (step.zeroFramesBefore > 0) {
            // Mid-track silent gap shorter than the timeout; persist it as
            // zero frames so it plays back in the right spot.
            gapEndFrame = writer.framesWritten + step.zeroFramesBefore
            writeZeroFrames(writer, zeroBuf, step.zeroFramesBefore)
            watermark.value = writer.framesWritten
        }
        if (search == null) {
            measuredLufs = step.loudnessLufs
            measuredTruePeakDbtp = step.truePeakDbtp
        }
        writer.appendFrames(step.pcm, step.frames)
        if (search != null) {
            search.markLoudness(writer.framesWritten, step.loudnessLufs, step.truePeakDbtp)
            reportLoudnessAt(search, window.value.endFrame)
        }
        watermark.value = writer.framesWritten
    }

    private fun onSearched(search: LoopSearch, detection: LoopDetection) {
        search.answer(detection) { change -> window.updateAndGet(change) }
        reportLoudnessAt(search, window.value.endFrame)
    }

    private fun onFinished(step: RenderStep.Finished) {
        step.trimmed?.let { trim ->
            // Trailing silence — the held silent buffers were never committed,
            // so the cache is sealed where the music actually ended. The last
            // written buffer keeps its own sub-threshold tail.
            hatchet.d(
                "Cache trim for ${track.title}: dropping " +
                    "${trim.droppedFrames} trailing silent frames " +
                    "(silent from frame ${trim.silentFromFrame})."
            )
        }
        if (search == null) {
            measuredLufs = step.loudnessLufs
            measuredTruePeakDbtp = step.truePeakDbtp
        }
    }

    /** Reports the loudness of the audio up to [frame], leaving out what only the search rendered. */
    private fun reportLoudnessAt(search: LoopSearch, frame: Long) {
        val (loudness, truePeak) = search.loudnessAt(frame)
        measuredLufs = loudness
        measuredTruePeakDbtp = truePeak
    }

    private fun seal() {
        if (search == null) {
            writer.complete(track.id, track.trackLengthMs, measuredLufs, measuredTruePeakDbtp)
        } else {
            val sealedFrames = minOf(search.sealFrame, writer.framesWritten)
            val (loudness, truePeak) = search.loudnessAt(sealedFrames)
            writer.complete(
                trackId = track.id,
                trackLengthMs = checkNotNull(search.finalLengthMs),
                integratedLufs = loudness,
                truePeakDbtp = truePeak,
                frameCount = sealedFrames,
            )
        }
        writerComplete = true
        watermark.value = writer.framesWritten
    }

    override val awaitingRender: Boolean
        get() {
            val play = window.value
            return writerError == null && !writerComplete &&
                play.cursor < play.endFrame && watermark.value < play.cursor + 1L
        }

    override suspend fun readFrames(buffer: ShortArray): Int {
        if (writerError != null) {
            lastError = writerError
            return 0
        }

        // The frames are claimed before they are read, so a loop search's answer that arrives in
        // between can't end this play before a frame it is about to return.
        var claimed = 0
        val start = window.getAndUpdate { play ->
            val readable = minOf(watermark.value, play.endFrame) - play.cursor
            claimed = readable.coerceIn(0L, (buffer.size / 2).toLong()).toInt()
            play.copy(cursor = play.cursor + claimed)
        }.cursor
        if (claimed == 0) {
            // Nothing to hand back yet. Either the writer has sealed the track and we're at
            // end-of-stream (writerComplete -> isOver), or it simply hasn't rendered past the
            // cursor yet (awaitingRender). Either way return without blocking — the generator
            // polls and the director owns the "waited too long" decision, so a long-but-
            // progressing wait (an uncached seek rendering forward) isn't cut off here.
            return 0
        }

        val byteCount = claimed * PcmCacheFormat.BYTES_PER_FRAME
        val byteOffset = PcmCacheFormat.HEADER_SIZE_BYTES.toLong() +
            start * PcmCacheFormat.BYTES_PER_FRAME
        val bytes = ByteArray(byteCount)
        var totalRead = 0
        while (totalRead < byteCount) {
            val n = readHandle.read(byteOffset + totalRead, bytes, totalRead, byteCount - totalRead)
            if (n < 0) break
            totalRead += n
        }
        val shortsRead = totalRead / 2
        decodeLittleEndianShorts(bytes, shortsRead, buffer)
        val framesRead = shortsRead / 2
        if (framesRead < claimed) {
            // Unless a seek moved the cursor meanwhile, give back what the file didn't have.
            window.update { if (it.cursor == start + claimed) it.copy(cursor = start + framesRead) else it }
        }
        return framesRead
    }

    override suspend fun seek(framePosition: Long) {
        window.update { it.copy(cursor = framePosition.coerceAtLeast(0L)) }
    }

    private fun logWriteComplete(writeStart: TimeSource.Monotonic.ValueTimeMark) {
        val frames = writer.framesWritten
        val wallSec = writeStart.elapsedNow().toDouble(DurationUnit.SECONDS)
        val audioSec = if (sampleRate > 0) frames.toDouble() / sampleRate else 0.0
        val ratio = if (wallSec > 0) audioSec / wallSec else 0.0
        hatchet.i(
            "Cache write complete for ${track.title}: $frames frames " +
                "(${formatDecimal(audioSec, 1)}s audio) in ${formatDecimal(wallSec, 2)}s " +
                "(${formatDecimal(ratio, 1)}x realtime)."
        )
    }

    override fun getLastError(): String? = lastError ?: writerError

    override fun getDiagnostics(): String? = render.getDiagnostics()

    override suspend fun close() {
        try {
            writerJob.cancelAndJoin()
        } finally {
            try {
                readHandle.close()
            } catch (_: Throwable) {
            }
            // The writer coroutine aborts or completes the file. If we got cancelled before it ran,
            // abort here as a safety net; also where Windows refused to delete the temp file while
            // our readHandle was open.
            if (!writerComplete) {
                writer.abort()
                val _ = runCatching { onWriteAbort() }
            } else {
                // The writer sealed the temp file's header on completion but deferred the
                // `.pcm.tmp` -> `.pcm` rename to here: Windows can't rename a file while our
                // readHandle is open, so promote only now that it's closed (just above).
                runCatching { writer.promote() }.onFailure {
                    hatchet.w("Cache promote failed for ${track.title}: ${it.message}")
                }
            }
            render.close()
            writerScope.coroutineContext[Job]?.cancel()
        }
    }

    private fun writeZeroFrames(
        writer: PcmCacheFile.Writer,
        zeroBuf: ShortArray,
        totalFrames: Long,
    ) {
        val maxPerWrite = (zeroBuf.size / 2).toLong()
        var remaining = totalFrames
        while (remaining > 0) {
            val chunk = minOf(remaining, maxPerWrite).toInt()
            writer.appendFrames(zeroBuf, chunk)
            remaining -= chunk.toLong()
        }
    }
}
