package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.yield
import net.sigmabeta.chipbox.js.wasm.WasmModuleLoadError
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.NO_AUDIO_ERROR_MESSAGE
import net.sigmabeta.chipbox.player.common.RenderCommit
import net.sigmabeta.chipbox.player.common.RenderCommitGate
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import org.khronos.webgl.Int16Array
import org.khronos.webgl.Int8Array

/**
 * The worker's renders: each one stages a track, loads it on its core and renders it ahead for the
 * page's PCM cache, putting every buffer through the shared [RenderCommitGate] — the same commit
 * rule the in-process cache writer applies — and posting the committed PCM in chunks.
 *
 * Flow control is credit based: a render starts with `window` credits, spends one per chunk it
 * posts and stops rendering at zero until a `render-ack` returns some. So at most `window` chunks
 * are in flight, the page's main thread is never flooded, and the worker never holds more than a
 * window's worth of a track ahead of the cache. Between chunks (and every few buffers while
 * silence is held) the render yields, so credit and close messages are handled promptly.
 *
 * [register], [ack] and [close] run synchronously in the message handler; [run] is a coroutine.
 */
class WorkerRenders(
    private val fileSystem: FileSystem,
    private val cores: WorkerCores,
    private val post: (EmulatorWorkerResponse) -> Unit,
) {
    private val renders = mutableMapOf<Int, Render>()

    private class Render(val request: EmulatorWorkerRequest.OpenRender) {
        var credit = request.window
        var closeRequested = false
        var opened = false
        private var waiter: CompletableDeferred<Unit>? = null

        suspend fun awaitWake() {
            val wake = CompletableDeferred<Unit>()
            waiter = wake
            wake.await()
        }

        fun wake() {
            waiter?.complete(Unit)
            waiter = null
        }
    }

    /**
     * Records a newly requested render before its coroutine starts, so a `close-render` that
     * arrives while it waits for its core finds it. False for a render number already in use.
     */
    fun register(request: EmulatorWorkerRequest.OpenRender): Boolean {
        if (request.render in renders) return false
        renders[request.render] = Render(request)
        return true
    }

    /** Credit returned by the page. Credit for a render that is gone is dropped. */
    fun ack(request: EmulatorWorkerRequest.RenderAck) {
        val render = renders[request.render] ?: return
        render.credit += request.chunks
        render.wake()
    }

    /**
     * Stops a render. A running one is answered with `render-closed` after its teardown; one that
     * is already over (or was never opened) is answered at once.
     */
    fun close(request: EmulatorWorkerRequest.CloseRender) {
        val render = renders[request.render]
        if (render == null) {
            post(EmulatorWorkerResponse.RenderClosed(request.id, request.render))
            return
        }
        render.closeRequested = true
        render.wake()
    }

    /** Runs a [register]ed render from load to teardown, holding its core throughout. */
    suspend fun run(request: EmulatorWorkerRequest.OpenRender) {
        val render = renders.getValue(request.render)
        val directory = "$RENDER_ROOT/render-${request.render}".toPath()
        val lock = cores.lock(request.core)
        lock.lock()
        var loaded: Emulator? = null
        try {
            if (render.closeRequested) return
            if (!cores.isKnown(request.core)) {
                post(openFailure(request, "Unknown core '${request.core}'", null))
                return
            }
            val emulator = cores.emulator(request.core)
            try {
                emulator.ensureNativeLibReady()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (t: Throwable) {
                post(openFailure(request, t.message ?: t.toString(), (t as? WasmModuleLoadError)?.failure?.kind?.name))
                return
            }
            if (!emulator.nativeLibLoaded) {
                emulator.loadNativeLib()
                emulator.nativeLibLoaded = true
            }
            val mainFile = stage(directory, request)
            // As the in-process EmulatorPcmSource loads it: the same Emulator.loadTrack, so the
            // frame budget (length plus fade) and a rejected load behave the same. A rejected load
            // leaves the core unloaded; the first render call then reports the core's error.
            loaded = emulator
            emulator.loadTrack(playbackTrack(request, mainFile))
            if (render.closeRequested) return
            render.opened = true
            post(EmulatorWorkerResponse.RenderOpened(request.id, request.render, emulator.getSampleRateInternal()))
            RenderLoop(render, emulator).run()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            val message = t.message ?: t.toString()
            if (render.opened) {
                post(end(request, error = message, crashed = true, gate = null))
            } else {
                post(openFailure(request, message, null))
            }
        } finally {
            try {
                loaded?.teardown()
            } finally {
                fileSystem.deleteRecursively(directory, mustExist = false)
                renders.remove(request.render)
                lock.unlock()
                if (render.closeRequested) post(EmulatorWorkerResponse.RenderClosed(request.id, request.render))
            }
        }
    }

    /** Writes the request's files into [directory]; returns the track's own path. */
    private fun stage(directory: Path, request: EmulatorWorkerRequest.OpenRender): Path {
        val names = request.files.map { it.name }
        require(request.mainFile in names) { "The staged files do not include the track '${request.mainFile}'" }
        fileSystem.deleteRecursively(directory, mustExist = false)
        fileSystem.createDirectories(directory)
        for (file in request.files) {
            require(file.name.isNotEmpty() && '/' !in file.name && '\\' !in file.name && file.name != "..") {
                "A staged file needs a plain file name, not '${file.name}'"
            }
            fileSystem.write(directory / file.name) { write(Int8Array(file.bytes).unsafeCast<ByteArray>()) }
        }
        return directory / request.mainFile
    }

    /** One render's loop: generate, gate, batch into chunks, spend credit. */
    private inner class RenderLoop(private val render: Render, private val emulator: Emulator) {
        private val request = render.request
        private val chunkFrames = request.chunkFrames.coerceAtLeast(BUFFER_FRAMES)
        private val gate = RenderCommitGate(emulator.getSampleRateInternal())
        private val scratch = ShortArray(BUFFER_FRAMES * SHORTS_PER_FRAME)
        private var pending = ShortArray(chunkFrames * SHORTS_PER_FRAME)
        private var pendingFrames = 0
        private var pendingZeros = 0L
        private var seq = 0
        private var diagnostics: String? = null

        suspend fun run() {
            var buffersSinceYield = 0
            while (!render.closeRequested) {
                val frames = emulator.generateBuffer(scratch)
                diagnostics = emulator.getDiagnostics()
                if (frames <= 0) {
                    // As the in-process writer decides: over, or failed with the core's error.
                    val error = emulator.getLastError()
                    if (emulator.trackOver || error == null) {
                        flush()
                        post(end(request, error = null, crashed = false, gate = gate))
                    } else {
                        post(end(request, error = error, crashed = false, gate = gate))
                    }
                    return
                }
                if (!commit(gate.onBuffer(scratch, frames))) return
                buffersSinceYield++
                if (buffersSinceYield >= YIELD_EVERY_BUFFERS) {
                    buffersSinceYield = 0
                    yield()
                }
            }
        }

        /** Acts on one gated buffer; false once the render is over. */
        private suspend fun commit(commit: RenderCommit): Boolean = when (commit) {
            RenderCommit.Hold -> true

            RenderCommit.NoAudio -> {
                post(end(request, error = NO_AUDIO_ERROR_MESSAGE, crashed = false, gate = gate))
                false
            }

            is RenderCommit.Ended -> {
                flush()
                post(end(request, error = null, crashed = false, gate = gate, trimmed = commit))
                false
            }

            is RenderCommit.Commit -> {
                val fits = pendingFrames + commit.frames <= chunkFrames
                if (pendingFrames > 0 && (commit.zeroFramesBefore > 0 || !fits)) flush()
                if (pendingFrames == 0) pendingZeros = commit.zeroFramesBefore
                scratch.copyInto(pending, pendingFrames * SHORTS_PER_FRAME, 0, commit.frames * SHORTS_PER_FRAME)
                pendingFrames += commit.frames
                if (pendingFrames + BUFFER_FRAMES > chunkFrames) flush()
                true
            }
        }

        /** Posts the pending chunk, then waits for credit if the window is full. */
        private suspend fun flush() {
            if (pendingFrames == 0 && pendingZeros == 0L) return
            val shorts = pendingFrames * SHORTS_PER_FRAME
            // A Kotlin/JS ShortArray is an Int16Array; a fresh one owns its whole buffer, so the
            // buffer is exactly the chunk's PCM and can be transferred.
            val pcm = if (shorts == pending.size) pending else pending.copyOf(shorts)
            post(
                EmulatorWorkerResponse.RenderChunk(
                    id = request.id,
                    render = request.render,
                    seq = seq++,
                    zeroFramesBefore = pendingZeros,
                    frames = pendingFrames,
                    pcm = pcm.unsafeCast<Int16Array>().buffer,
                    loudnessLufs = gate.loudnessLufs,
                    truePeakDbtp = gate.truePeakDbtp,
                    diagnostics = diagnostics,
                ),
            )
            pending = ShortArray(chunkFrames * SHORTS_PER_FRAME)
            pendingFrames = 0
            pendingZeros = 0L
            render.credit--
            // Let credit and close messages in, then hold while the window is full.
            yield()
            while (render.credit <= 0 && !render.closeRequested) render.awaitWake()
        }
    }

    private fun end(
        request: EmulatorWorkerRequest.OpenRender,
        error: String?,
        crashed: Boolean,
        gate: RenderCommitGate?,
        trimmed: RenderCommit.Ended? = null,
    ) = EmulatorWorkerResponse.RenderEnd(
        id = request.id,
        render = request.render,
        error = error,
        crashed = crashed,
        loudnessLufs = gate?.loudnessLufs ?: Double.NaN,
        truePeakDbtp = gate?.truePeakDbtp ?: Double.NEGATIVE_INFINITY,
        droppedFrames = trimmed?.droppedFrames,
        silentFromFrame = trimmed?.silentFromFrame,
    )

    private fun openFailure(request: EmulatorWorkerRequest.OpenRender, message: String, kind: String?) =
        EmulatorWorkerResponse.Failed(request.id, EmulatorWorkerProtocol.OPEN_RENDER, message, kind)

    /** The track as `EmulatorPcmSource` hands it to the emulator: its staged path, number and budget. */
    private fun playbackTrack(request: EmulatorWorkerRequest.OpenRender, mainFile: Path) = Track(
        id = request.render.toLong(),
        path = mainFile.toString(),
        source = WORKER_SOURCE,
        title = request.title,
        trackLengthMs = request.trackLengthMs,
        trackNumber = request.trackNumber,
        fadeLengthMs = request.fadeLengthMs,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )

    private companion object {
        const val RENDER_ROOT = "/render"
        const val SHORTS_PER_FRAME = 2
        const val WORKER_SOURCE = "worker"

        /** Frames per core call, as the in-process cache writer renders (so the gate sees the same buffers). */
        const val BUFFER_FRAMES = 4096

        /** While silence is held no chunk is posted, so yield on a buffer count too. */
        const val YIELD_EVERY_BUFFERS = 4
    }
}
