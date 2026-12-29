package net.sigmabeta.chipbox.js.emulators

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import net.sigmabeta.chipbox.js.wasm.ChipboxVgmModule
import net.sigmabeta.chipbox.js.wasm.loadChipboxVgm
import net.sigmabeta.chipbox.js.wasm.VgmWasmCore
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * [Emulator] subclass that drives libvgm via the Emscripten-built `chipbox_vgm.wasm` module
 * (built by `:apps:js:buildVgmWasm`). The JS twin of `cbox/native/vgm/Vgm.cpp`'s JNI surface —
 * loads from a memory buffer, renders 16-bit stereo PCM at 44100 Hz.
 *
 * Same "read bytes back out of FakeFileSystem and push to WASM" pattern as [WasmGmeEmulator].
 * libvgm covers VGM + VGZ (the gzip-wrapped subset); the chipbox scanner emits both as
 * `Track.extension = "vgm" | "vgz"` so the registry matches either one here.
 */
class WasmVgmEmulator(
    private val fileSystem: FileSystem,
    loadDispatcher: CoroutineDispatcher,
) : Emulator() {
    // App-lifetime: the module load outlives any one playback session, so it is not tied to a
    // Director call. The graph passes `SageDispatchers.computation`.
    private val loadScope = CoroutineScope(SupervisorJob() + loadDispatcher)

    private var core: VgmWasmCore? = null
    private var lastErrorMessage: String? = null
    private var loadedSampleRate: Int = DEFAULT_SAMPLE_RATE

    /**
     * 2: each chip has its own random numbers, so a song that uses them (NES noise, OPL drums, SCSP
     * noise) renders the same PCM every time. Keep in step with `VgmEmulator`, which runs the same
     * `Vgm.cpp`.
     */
    override val renderVersion: Int = 2

    override val supportedFileExtensions: List<String> = listOf(
        "vgm", // Video Game Music — uncompressed
        "vgz", // Video Game Music — gzip-wrapped (libvgm's MemoryLoader handles decompression)
    )

    override suspend fun ensureNativeLibReady() {
        if (loadedModule != null) return
        val pending = loadInProgress ?: loadScope.async { loadChipboxVgm() }.also { loadInProgress = it }
        try {
            loadedModule = pending.await()
        } catch (t: Throwable) {
            // A failed module load must not stay cached in `loadInProgress`: the next play (after
            // the user fixes the bundle / reconnects) gets a fresh attempt without a page reload.
            loadInProgress = null
            throw t
        }
    }

    override fun loadNativeLib() {
        // A second core would orphan the first one's instance and staging buffer.
        if (core != null) return
        val module = checkNotNull(loadedModule) {
            "WasmVgmEmulator.loadNativeLib() called before ensureNativeLibReady() — the " +
                "PcmTrackSource factory should have awaited it before reaching here."
        }
        core = VgmWasmCore(module)
    }

    override fun loadTrackInternal(path: String) {
        val core = checkNotNull(core) { "WasmVgmEmulator not initialized — loadNativeLib first." }
        teardownInternal()
        val bytes = try {
            fileSystem.read(path.toPath()) { readByteArray() }
        } catch (t: Throwable) {
            lastErrorMessage = "Failed to read staged track from $path: ${t.message}"
            return
        }
        try {
            loadedSampleRate = core.loadTrack(bytes)
        } catch (t: Throwable) {
            lastErrorMessage = t.message ?: t::class.simpleName
        }
    }

    override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int {
        val core = core ?: return 0
        return try {
            // Renders straight into the caller's buffer (one WASM-heap copy); no temporary array.
            core.play(framesPerBuffer, buffer)
        } catch (t: Throwable) {
            lastErrorMessage = t.message ?: t::class.simpleName
            0
        }
    }

    override fun teardownInternal() {
        core?.teardown()
        lastErrorMessage = null
        loadedSampleRate = DEFAULT_SAMPLE_RATE
    }

    override fun getLastError(): String? = lastErrorMessage

    override fun getSampleRateInternal(): Int = loadedSampleRate

    companion object {
        private const val DEFAULT_SAMPLE_RATE = 44_100

        @Suppress("ObjectPropertyName")
        private var loadedModule: ChipboxVgmModule? = null

        @Suppress("ObjectPropertyName")
        private var loadInProgress: Deferred<ChipboxVgmModule>? = null
    }
}
