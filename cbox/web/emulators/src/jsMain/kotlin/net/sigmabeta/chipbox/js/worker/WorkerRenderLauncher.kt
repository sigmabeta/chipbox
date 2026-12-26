package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.sigmabeta.chipbox.js.emulators.WasmCores
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.real.CommittedRender
import net.sigmabeta.chipbox.player.cache.real.LiveRenderLauncher
import net.sigmabeta.chipbox.player.cache.real.RenderStep
import net.sigmabeta.chipbox.player.cache.real.StagedTrack
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.sage.logging.Hatchet
import okio.Path
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int16Array
import org.khronos.webgl.Int8Array

/**
 * The web app's [LiveRenderLauncher]: a cache miss renders in the emulator worker, not on the
 * page's main thread.
 *
 * [prepare] starts the worker if needed and loads the emulator's core there (the page never
 * fetches a core's module itself: selection reads vgmstream's extensions through
 * [workerExtensions] too); a missing or broken module fails here with the shared
 * classified `WasmLoadFailure` message, as it would in process. The factory hands it a track's
 * files as bytes ([startInMemory]), which it transfers to the worker to open a worker render
 * without staging them on the page. The page then only appends committed chunks to the cache
 * file.
 *
 * A render asked to search for a loop does so in the worker too, so the page does no detector work.
 *
 * Flow control: chunks of up to [chunkFrames] frames, at most [window] unacknowledged. The worker
 * renders at full speed until the window is full; the page returns one credit per chunk as the
 * cache writer takes it.
 *
 * There is no main-thread fallback: every browser that can run the app's AudioWorklet sink has
 * dedicated workers, and a worker that cannot start means a broken deployment (a missing
 * `chipbox-worker.js`), which surfaces as a playback error rather than silently bringing the
 * main-thread jank back.
 */
class WorkerRenderLauncher(
    private val client: EmulatorWorkerClient,
    private val hatchet: Hatchet,
    private val chunkFrames: Int = CHUNK_FRAMES,
    private val window: Int = WINDOW_CHUNKS,
    private val clock: () -> Double = ::performanceNow,
    // The worker's name for an emulator's core; a seam for tests, whose emulators are not WASM ones.
    private val coreName: (Emulator) -> String? = WasmCores::nameOf,
) : LiveRenderLauncher {

    override suspend fun prepare(emulator: Emulator) {
        val core = coreOf(emulator)
        when (val reply = client.request(EmulatorWorkerRequest.LoadCore(client.nextRequestId(), core), LOAD_TIMEOUT_MS)) {
            is EmulatorWorkerResponse.CoreLoaded -> Unit
            is EmulatorWorkerResponse.Failed -> throw EmulatorWorkerException(reply.message)
            else -> throw EmulatorWorkerException("The emulator worker answered load-core with $reply")
        }
    }

    override suspend fun start(
        emulator: Emulator,
        track: Track,
        stagedFile: Path,
        stagingTrackDir: Path,
    ): CommittedRender =
        throw UnsupportedOperationException("The worker launcher takes tracks in memory; use startInMemory")

    /** The web app's path: the factory hands the track's files over as bytes, never staged on the page. */
    override val takesTrackInMemory: Boolean get() = true

    override val searchesForLoops: Boolean get() = true

    override suspend fun startInMemory(emulator: Emulator, track: Track, staged: StagedTrack): CommittedRender =
        startInMemory(emulator, track, staged, searchForLoop = false)

    /**
     * Sends [staged]'s files to the worker without writing them to the page's file system. An
     * exclusive file's buffer is transferred as it is (the fetched `_lib` is not copied at all);
     * the caller's main-file bytes, and any buffer already being transferred, go as a copy.
     */
    override suspend fun startInMemory(
        emulator: Emulator,
        track: Track,
        staged: StagedTrack,
        searchForLoop: Boolean,
    ): CommittedRender {
        val core = coreOf(emulator)
        val transferred = mutableListOf<ArrayBuffer>()
        val files = staged.files.map { file ->
            val view = file.bytes.unsafeCast<Int8Array>()
            val whole = view.byteOffset == 0 && view.byteLength == view.buffer.byteLength
            // A transfer list may name a buffer only once.
            val buffer = if (file.exclusive && whole && transferred.none { it === view.buffer }) {
                view.buffer
            } else {
                copyOf(file.bytes)
            }
            transferred += buffer
            StagedFile(file.name, buffer)
        }
        return open(core, track, staged.mainFile, files, searchForLoop)
    }

    private suspend fun open(
        core: String,
        track: Track,
        mainFile: String,
        files: List<StagedFile>,
        searchForLoop: Boolean,
    ): CommittedRender {
        val render = WorkerCommittedRender(client, client.nextRenderNumber(), track, searchForLoop, hatchet, clock)
        render.open(
            EmulatorWorkerRequest.OpenRender(
                id = client.nextRequestId(),
                render = render.number,
                core = core,
                mainFile = mainFile,
                files = files,
                trackNumber = track.trackNumber,
                trackLengthMs = track.trackLengthMs,
                fadeLengthMs = track.fadeLengthMs,
                title = track.title,
                chunkFrames = chunkFrames,
                window = window,
                searchForLoop = searchForLoop,
            ),
        )
        return render
    }

    private fun coreOf(emulator: Emulator): String = coreName(emulator)
        ?: throw EmulatorWorkerException("${emulator::class.simpleName} has no core in the emulator worker")

    /** A new ArrayBuffer holding a copy of exactly [bytes]. */
    private fun copyOf(bytes: ByteArray): ArrayBuffer {
        val view = bytes.unsafeCast<Int8Array>()
        return view.buffer.slice(view.byteOffset, view.byteOffset + view.byteLength)
    }

    companion object {
        /**
         * Frames per chunk: 16 of the cache writer's 4096-frame buffers, ~1.5 s at 44.1 kHz, 256 KB.
         * Each chunk costs the page a fixed overhead (one message, one cache append, one credit
         * message, a watermark update), so fewer, larger chunks cost less in total. The append
         * itself is proportional to the chunk: the cache file lives in a `MemoryFileSystem`,
         * which grows a file in place. Larger chunks would delay the first playable audio and hold
         * more PCM in flight (`window` chunks).
         */
        const val CHUNK_FRAMES = 65_536

        /** Unacknowledged chunks: one being appended and one in flight, ~3 s at 44.1 kHz, 512 KB. */
        const val WINDOW_CHUNKS = 2

        /** The worker's loader gives up after 10 s; this only bounds a worker that stops answering. */
        const val LOAD_TIMEOUT_MS = 30_000L

        /** Opening stages and loads one track; this only bounds a worker that stops answering. */
        const val OPEN_TIMEOUT_MS = 30_000L

        /** Teardown is one core call; this only bounds a worker that stops answering. */
        const val CLOSE_TIMEOUT_MS = 5_000L
    }
}

/**
 * A worker render seen from the page: a [CommittedRender] whose steps arrive as worker messages.
 * Chunks queue in an unbounded channel, bounded in practice by the worker's credit window; [next]
 * returns one credit per chunk it hands to the cache writer.
 *
 * With [searchForLoop] a render that threw in the worker ends with a [RenderStep.Failed], as an
 * in-process one does, so that the cache writer learns how much had been rendered. A lost worker always
 * throws: nobody can tell then.
 */
internal class WorkerCommittedRender(
    private val client: EmulatorWorkerClient,
    val number: Int,
    private val track: Track,
    private val searchForLoop: Boolean,
    private val hatchet: Hatchet,
    private val clock: () -> Double,
) : CommittedRender,
    EmulatorWorkerClient.RenderListener {

    override var sampleRate: Int = 0
        private set

    // A searching render's track has the search's budget for a length, which says nothing about the track.
    override val totalFrames: Long?
        get() = if (track.trackLengthMs > 0 && !searchForLoop) {
            (track.trackLengthMs.toDouble() * sampleRate / MILLIS_PER_SECOND).toLong()
        } else {
            null
        }

    private sealed interface Event {
        class Message(val response: EmulatorWorkerResponse) : Event

        class Lost(val message: String) : Event
    }

    private val events = Channel<Event>(Channel.UNLIMITED)

    private val closedByWorker = CompletableDeferred<Unit>()

    private var closed = false

    private var workerLost = false

    private var diagnostics: String? = null

    // Main-thread cost of each chunk: from handing it to the cache writer until the writer asks
    // for the next one (its zero fill, append and watermark update run in between, synchronously).
    private var chunks = 0
    private var handedOutAt = Double.NaN
    private var handlingTotalMs = 0.0
    private var handlingMaxMs = 0.0

    /** Opens the render in the worker; throws with the worker's message when it cannot. */
    suspend fun open(request: EmulatorWorkerRequest.OpenRender) {
        client.register(number, this)
        val reply = try {
            client.request(request, WorkerRenderLauncher.OPEN_TIMEOUT_MS)
        } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
            // Cancelled, timed out or lost: make sure the worker lets the core go.
            client.post(EmulatorWorkerRequest.CloseRender(client.nextRequestId(), number))
            client.unregister(number)
            throw t
        }
        when (reply) {
            is EmulatorWorkerResponse.RenderOpened -> sampleRate = reply.sampleRate

            is EmulatorWorkerResponse.Failed -> {
                client.unregister(number)
                throw EmulatorWorkerException(reply.message)
            }

            else -> {
                client.post(EmulatorWorkerRequest.CloseRender(client.nextRequestId(), number))
                client.unregister(number)
                throw EmulatorWorkerException("The emulator worker answered open-render with $reply")
            }
        }
    }

    override fun onMessage(response: EmulatorWorkerResponse) {
        if (response is EmulatorWorkerResponse.RenderClosed) {
            closedByWorker.complete(Unit)
        } else {
            events.trySend(Event.Message(response))
        }
    }

    override fun onWorkerLost(message: String) {
        workerLost = true
        closedByWorker.complete(Unit)
        events.trySend(Event.Lost(message))
    }

    // The worker still runs: next() fails, and close() still asks the worker to free the core.
    override fun onRenderBroken(message: String) {
        events.trySend(Event.Lost(message))
    }

    override suspend fun next(): RenderStep {
        if (!handedOutAt.isNaN()) {
            val handling = clock() - handedOutAt
            handlingTotalMs += handling
            if (handling > handlingMaxMs) handlingMaxMs = handling
            handedOutAt = Double.NaN
        }
        while (true) {
            when (val event = events.receive()) {
                // The cache writer reports a throw as a writer crash, as it does for an in-process
                // render that throws.
                is Event.Lost -> throw EmulatorWorkerException(event.message)

                is Event.Message -> when (val response = event.response) {
                    is EmulatorWorkerResponse.RenderChunk -> return chunk(response)
                    is EmulatorWorkerResponse.RenderLoopSearched -> return RenderStep.LoopSearched(response.detection)
                    is EmulatorWorkerResponse.RenderEnd -> return end(response)
                    else -> hatchet.w("Worker render $number: unexpected $response")
                }
            }
        }
    }

    private fun chunk(chunk: EmulatorWorkerResponse.RenderChunk): RenderStep {
        client.post(EmulatorWorkerRequest.RenderAck(client.nextRequestId(), number, 1))
        diagnostics = chunk.diagnostics
        chunks++
        handedOutAt = clock()
        // A transferred Int16Array buffer is exactly the chunk's PCM; a Kotlin/JS ShortArray is an
        // Int16Array, so this is a view, not a copy.
        return RenderStep.Chunk(
            zeroFramesBefore = chunk.zeroFramesBefore,
            pcm = Int16Array(chunk.pcm).unsafeCast<ShortArray>(),
            frames = chunk.frames,
            loudnessLufs = chunk.loudnessLufs,
            truePeakDbtp = chunk.truePeakDbtp,
        )
    }

    private fun end(end: EmulatorWorkerResponse.RenderEnd): RenderStep {
        hatchet.i(
            "Worker render $number (${track.title}): $chunks chunk(s); main-thread handling per chunk " +
                "max ${formatMs(handlingMaxMs)} ms, total ${formatMs(handlingTotalMs)} ms.",
        )
        val error = end.error
        if (error != null && end.crashed) {
            if (!searchForLoop) throw EmulatorWorkerException(error)
            return RenderStep.Failed("Writer crash: $error", end.framesRendered)
        }
        return RenderStep.ofEnd(
            error = error,
            loudnessLufs = end.loudnessLufs,
            truePeakDbtp = end.truePeakDbtp,
            droppedFrames = end.droppedFrames,
            silentFromFrame = end.silentFromFrame,
            framesRendered = end.framesRendered,
        )
    }

    override fun getDiagnostics(): String? = diagnostics

    override suspend fun close() {
        if (closed) return
        closed = true
        withContext(NonCancellable) {
            if (!workerLost && client.isRunning) {
                client.post(EmulatorWorkerRequest.CloseRender(client.nextRequestId(), number))
                withTimeoutOrNull(WorkerRenderLauncher.CLOSE_TIMEOUT_MS) { closedByWorker.await() }
                    ?: hatchet.w("Worker render $number did not confirm its close in time.")
            }
        }
        client.unregister(number)
        events.close()
    }

    private fun formatMs(ms: Double): String = (kotlin.math.round(ms * 100) / 100).toString()

    private companion object {
        const val MILLIS_PER_SECOND = 1_000.0
    }
}
