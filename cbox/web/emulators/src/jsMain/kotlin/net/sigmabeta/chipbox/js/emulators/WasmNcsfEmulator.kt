package net.sigmabeta.chipbox.js.emulators

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import net.sigmabeta.chipbox.js.wasm.ChipboxNcsfModule
import net.sigmabeta.chipbox.js.wasm.loadChipboxNcsf
import net.sigmabeta.chipbox.js.wasm.NcsfWasmCore
import net.sigmabeta.chipbox.js.wasm.mirrorDirToMemfs
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * [Emulator] driving the NCSF (NDS Nitro Composer / SSEQ Player) emulator via the
 * Emscripten-built `chipbox_ncsf.wasm`. PSF-family lifecycle — mirror staging dir into MEMFS,
 * call C `loadFile(path)`, render via `play`.
 */
class WasmNcsfEmulator(
    private val fileSystem: FileSystem,
    loadDispatcher: CoroutineDispatcher,
) : Emulator() {
    // App-lifetime: the module load outlives any one playback session, so it is not tied to a
    // Director call. The graph passes `SageDispatchers.computation`.
    private val loadScope = CoroutineScope(SupervisorJob() + loadDispatcher)

    private var core: NcsfWasmCore? = null
    private var lastErrorMessage: String? = null

    /**
     * 2: each player has its own random numbers, so a sequence that uses them renders the same PCM
     * every time. Keep in step with `NcsfEmulator`, which runs the same `ncsf.cpp`.
     */
    override val renderVersion: Int = 2

    override val supportedFileExtensions: List<String> = listOf(
        "ncsf", // Nitro Composer Sound Format
        "minincsf", // NCSF that depends on a `_lib.ncsf` sibling
    )

    override suspend fun ensureNativeLibReady() {
        if (loadedModule != null) return
        val pending = loadInProgress ?: loadScope.async { loadChipboxNcsf() }.also { loadInProgress = it }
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
            "WasmNcsfEmulator.loadNativeLib() called before ensureNativeLibReady() — the " +
                "PcmTrackSource factory should have awaited it before reaching here."
        }
        core = NcsfWasmCore(module)
    }

    override fun loadTrackInternal(path: String) {
        val module = loadedModule
        val core = this.core
        if (module == null || core == null) {
            lastErrorMessage = "WasmNcsfEmulator not initialized — loadNativeLib first."
            return
        }
        teardownInternal()
        val mainPath = path.toPath()
        val stagingDir = mainPath.parent ?: run {
            lastErrorMessage = "Staged path has no parent dir: $path"
            return
        }
        try {
            mirrorDirToMemfs(fileSystem, stagingDir, module.FS)
        } catch (t: Throwable) {
            lastErrorMessage = "Failed to mirror staging dir to MEMFS: ${t.message}"
            return
        }
        try {
            core.loadTrack(path)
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
    }

    override fun getLastError(): String? = lastErrorMessage

    override fun getSampleRateInternal(): Int =
        core?.sampleRate() ?: NcsfWasmCore.DEFAULT_SAMPLE_RATE

    companion object {
        @Suppress("ObjectPropertyName")
        private var loadedModule: ChipboxNcsfModule? = null

        @Suppress("ObjectPropertyName")
        private var loadInProgress: Deferred<ChipboxNcsfModule>? = null
    }
}
