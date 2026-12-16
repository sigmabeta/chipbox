package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.CancellationException
import net.sigmabeta.chipbox.js.emulators.WasmCores
import net.sigmabeta.chipbox.js.wasm.WasmModuleLoadError
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem
import okio.Path.Companion.toPath
import org.khronos.webgl.Int16Array
import org.khronos.webgl.Int8Array

/**
 * Answers the one-shot requests: `ping`, `load-core`, `list-extensions` and `render-probe`. Worker renders are
 * [WorkerRenders]'. A `load-core` and a `render-probe` hold their core's lock ([WorkerCores]) for
 * their whole run, so they never overlap a worker render on the same core.
 *
 * A `render-probe` stages its bytes in [fileSystem] the way the app's track stager lays out a
 * track (`<dir>/main.<ext>` and its siblings), drives the core's own `Wasm*Emulator` through load
 * and render, and removes the staged file again.
 */
class EmulatorWorkerHandler(
    private val fileSystem: FileSystem,
    private val cores: WorkerCores,
    private val clock: () -> Double,
) {
    private var nextProbe = 0

    fun ping(request: EmulatorWorkerRequest.Ping): EmulatorWorkerResponse =
        EmulatorWorkerResponse.Pong(request.id, EmulatorWorkerProtocol.BUNDLE, EmulatorWorkerProtocol.VERSION)

    suspend fun loadCore(request: EmulatorWorkerRequest.LoadCore): EmulatorWorkerResponse {
        if (!cores.isKnown(request.core)) return unknownCore(request.id, EmulatorWorkerProtocol.LOAD_CORE, request.core)
        return cores.withCore(request.core) { loadCoreLocked(request) }
    }

    private suspend fun loadCoreLocked(request: EmulatorWorkerRequest.LoadCore): EmulatorWorkerResponse {
        val emulator = cores.emulator(request.core)
        val start = clock()
        return try {
            emulator.ensureNativeLibReady()
            EmulatorWorkerResponse.CoreLoaded(request.id, request.core, clock() - start)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            failure(request.id, EmulatorWorkerProtocol.LOAD_CORE, t)
        }
    }

    /**
     * Loads [EmulatorWorkerRequest.ListExtensions.core]'s module if needed and lists its
     * extensions, so the page can select an emulator without loading the module itself. Takes no
     * core lock: a module load is shared and idempotent, and the list does not touch the core's
     * track state, so the answer never waits behind a render on that core.
     */
    suspend fun listExtensions(request: EmulatorWorkerRequest.ListExtensions): EmulatorWorkerResponse {
        val type = EmulatorWorkerProtocol.LIST_EXTENSIONS
        if (!cores.isKnown(request.core)) return unknownCore(request.id, type, request.core)
        val emulator = cores.emulator(request.core)
        return try {
            emulator.ensureNativeLibReady()
            EmulatorWorkerResponse.Extensions(request.id, request.core, emulator.supportedFileExtensions)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            failure(request.id, type, t)
        }
    }

    suspend fun renderProbe(request: EmulatorWorkerRequest.RenderProbe): EmulatorWorkerResponse {
        if (!cores.isKnown(request.core)) {
            return unknownCore(request.id, EmulatorWorkerProtocol.RENDER_PROBE, request.core)
        }
        return cores.withCore(request.core) { renderProbeLocked(request) }
    }

    private suspend fun renderProbeLocked(request: EmulatorWorkerRequest.RenderProbe): EmulatorWorkerResponse {
        val type = EmulatorWorkerProtocol.RENDER_PROBE
        val emulator = cores.emulator(request.core)
        if (request.frames <= 0) {
            return EmulatorWorkerResponse.Failed(request.id, type, "frames must be positive, not ${request.frames}")
        }
        try {
            emulator.ensureNativeLibReady()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            return failure(request.id, type, t)
        }
        if (!emulator.nativeLibLoaded) {
            emulator.loadNativeLib()
            emulator.nativeLibLoaded = true
        }

        val directory = "$PROBE_ROOT/track-${nextProbe++}".toPath()
        val path = directory / "main.${request.extension}"
        return try {
            fileSystem.createDirectories(directory)
            fileSystem.write(path) { write(Int8Array(request.bytes).unsafeCast<ByteArray>()) }
            for (sibling in request.siblings) {
                require(sibling.name.isNotEmpty() && '/' !in sibling.name && sibling.name != path.name) {
                    "A sibling needs a plain file name other than the track's, not '${sibling.name}'"
                }
                fileSystem.write(directory / sibling.name) { write(Int8Array(sibling.bytes).unsafeCast<ByteArray>()) }
            }
            emulator.setTrackNumber(request.track)
            emulator.loadTrackInternal(path.toString())
            val loadError = emulator.getLastError()
            if (loadError != null) {
                EmulatorWorkerResponse.Failed(request.id, type, "The ${request.core} core rejected the track: $loadError")
            } else {
                try {
                    render(request, emulator)
                } finally {
                    emulator.teardown()
                }
            }
        } catch (t: Throwable) {
            failure(request.id, type, t)
        } finally {
            fileSystem.deleteRecursively(directory)
        }
    }

    private fun render(request: EmulatorWorkerRequest.RenderProbe, emulator: Emulator): EmulatorWorkerResponse {
        val pcm = ShortArray(request.frames * SHORTS_PER_FRAME)
        val chunk = ShortArray(CHUNK_FRAMES * SHORTS_PER_FRAME)
        var produced = 0
        while (produced < request.frames) {
            val wanted = minOf(CHUNK_FRAMES, request.frames - produced)
            val frames = emulator.generateBufferInternal(chunk, wanted)
            if (frames <= 0) break
            chunk.copyInto(pcm, produced * SHORTS_PER_FRAME, 0, frames * SHORTS_PER_FRAME)
            produced += frames
        }
        emulator.getLastError()?.let {
            return EmulatorWorkerResponse.Failed(request.id, EmulatorWorkerProtocol.RENDER_PROBE, it)
        }
        // A Kotlin/JS ShortArray is an Int16Array; a fresh one owns its whole buffer, so the buffer
        // is exactly the rendered PCM and can be transferred.
        val rendered = if (produced == request.frames) pcm else pcm.copyOf(produced * SHORTS_PER_FRAME)
        return EmulatorWorkerResponse.Rendered(
            id = request.id,
            core = request.core,
            sampleRate = emulator.getSampleRateInternal(),
            frames = produced,
            pcm = rendered.unsafeCast<Int16Array>().buffer,
        )
    }

    private fun unknownCore(id: Int, request: String, core: String) = EmulatorWorkerResponse.Failed(
        id = id,
        request = request,
        message = "Unknown core '$core'; known cores: ${WasmCores.names.joinToString()}",
    )

    private fun failure(id: Int, request: String, t: Throwable) = EmulatorWorkerResponse.Failed(
        id = id,
        request = request,
        message = t.message ?: t.toString(),
        failureKind = (t as? WasmModuleLoadError)?.failure?.kind?.name,
    )

    private companion object {
        const val PROBE_ROOT = "/probe"
        const val SHORTS_PER_FRAME = 2

        /** Frames per core call; the app's generator asks for buffers of this order. */
        const val CHUNK_FRAMES = 4096
    }
}
