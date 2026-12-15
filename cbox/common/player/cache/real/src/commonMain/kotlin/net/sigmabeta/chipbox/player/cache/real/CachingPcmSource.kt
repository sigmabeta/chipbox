package net.sigmabeta.chipbox.player.cache.real

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.PcmCacheFormat
import net.sigmabeta.chipbox.player.cache.PcmCacheKey
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.utils.formatDecimal
import net.sigmabeta.chipbox.utils.ioDispatcher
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
    dispatcher: CoroutineDispatcher = ioDispatcher,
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
        dispatcher: CoroutineDispatcher = ioDispatcher,
    ) : this(
        render = InProcessCommittedRender(emulatorSource),
        writer = writer,
        fileSystem = fileSystem,
        track = track,
        key = key,
        hatchet = hatchet,
        onWriteComplete = onWriteComplete,
        onWriteAbort = onWriteAbort,
        dispatcher = dispatcher,
    )

    override val sampleRate: Int = render.sampleRate

    override val totalFrames: Long? = render.totalFrames

    override val isOver: Boolean
        get() = writerComplete && cursor >= writer.framesWritten

    /** Writer's high-water mark in frames — how much of this track is on disk and instantly
     *  readable. Reads cleanly even mid-render: the writer publishes to [watermark] after each
     *  buffer it appends. */
    override val cachedFrames: Long
        get() = watermark.value.coerceAtLeast(0L)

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
    private var cursor: Long = 0L

    @Volatile
    private var lastError: String? = null

    private val readHandle: FileHandle = fileSystem.openReadOnly(writer.tempPath)

    private val writerJob: Job = writerScope.launch {
        val writeStart = TimeSource.Monotonic.markNow()
        val zeroBuf = ShortArray(ZERO_BUFFER_FRAMES * 2)
        try {
            while (true) {
                when (val step = render.next()) {
                    is RenderStep.Chunk -> {
                        if (step.zeroFramesBefore > 0) {
                            // Mid-track silent gap shorter than the timeout; persist it as
                            // zero frames so it plays back in the right spot.
                            writeZeroFrames(writer, zeroBuf, step.zeroFramesBefore)
                            watermark.value = writer.framesWritten
                        }
                        measuredLufs = step.loudnessLufs
                        measuredTruePeakDbtp = step.truePeakDbtp
                        writer.appendFrames(step.pcm, step.frames)
                        watermark.value = writer.framesWritten
                    }

                    is RenderStep.Finished -> {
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
                        measuredLufs = step.loudnessLufs
                        measuredTruePeakDbtp = step.truePeakDbtp
                        break
                    }

                    is RenderStep.Failed -> {
                        writerError = step.message
                        break
                    }
                }
            }
            if (writerError == null) {
                writer.complete(
                    trackId = track.id,
                    trackLengthMs = track.trackLengthMs,
                    integratedLufs = measuredLufs,
                    truePeakDbtp = measuredTruePeakDbtp,
                )
                writerComplete = true
                watermark.value = writer.framesWritten
                logWriteComplete(writeStart)
                LoudnessLog.report(hatchet, track.title, measuredLufs, measuredTruePeakDbtp)
                runCatching { onWriteComplete() }.onFailure {
                    hatchet.w("onWriteComplete callback failed: ${it.message}")
                }
            } else {
                writer.abort()
                // Bump the watermark so the writer's failure is observable: a reader (or the
                // generator's render-progress poll) re-reads state and surfaces writerError
                // instead of spinning on a watermark that an all-silent track never moved.
                watermark.value = -1L
                val _ = runCatching { onWriteAbort() }
            }
        } catch (e: CancellationException) {
            // Caller discarded this track mid-render. Drop the partial .pcm.tmp instead of
            // sealing it as complete; next play of this track will cache-miss and start fresh.
            writer.abort()
            val _ = runCatching { onWriteAbort() }
            throw e
        } catch (t: Throwable) {
            writerError = "Writer crash: ${t.message}"
            writer.abort()
            val _ = runCatching { onWriteAbort() }
        }
    }

    override val awaitingRender: Boolean
        get() = writerError == null && !writerComplete && watermark.value < cursor + 1L

    override suspend fun readFrames(buffer: ShortArray): Int {
        val maxFramesPerCall = (buffer.size / 2).toLong()

        if (writerError != null) {
            lastError = writerError
            return 0
        }

        val available = (watermark.value - cursor).coerceAtMost(maxFramesPerCall).toInt()
        if (available <= 0) {
            // Nothing to hand back yet. Either the writer has sealed the track and we're at
            // end-of-stream (writerComplete -> isOver), or it simply hasn't rendered past the
            // cursor yet (awaitingRender). Either way return without blocking — the generator
            // polls and the director owns the "waited too long" decision, so a long-but-
            // progressing wait (an uncached seek rendering forward) isn't cut off here.
            return 0
        }

        val byteCount = available * PcmCacheFormat.BYTES_PER_FRAME
        val byteOffset = PcmCacheFormat.HEADER_SIZE_BYTES.toLong() +
            cursor * PcmCacheFormat.BYTES_PER_FRAME
        val bytes = ByteArray(byteCount)
        var totalRead = 0
        while (totalRead < byteCount) {
            val n = readHandle.read(byteOffset + totalRead, bytes, totalRead, byteCount - totalRead)
            if (n < 0) break
            totalRead += n
        }
        val shortsRead = totalRead / 2
        for (i in 0 until shortsRead) {
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt() and 0xFF
            buffer[i] = ((hi shl 8) or lo).toShort()
        }
        val framesRead = shortsRead / 2
        cursor += framesRead.toLong()
        return framesRead
    }

    override suspend fun seek(framePosition: Long) {
        cursor = framePosition.coerceAtLeast(0L)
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
            // The writer coroutine's finally block tears down the emulator and aborts/completes
            // the file. If we got cancelled before it ran, abort here as a safety net.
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

    companion object {
        /** Zero frames per write when persisting a held mid-track gap. */
        private const val ZERO_BUFFER_FRAMES = InProcessCommittedRender.WRITER_BUFFER_FRAMES
    }
}
