package net.sigmabeta.chipbox.js.emulators

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import net.sigmabeta.chipbox.js.wasm.ChipboxUsfModule
import net.sigmabeta.chipbox.js.wasm.loadChipboxUsf
import net.sigmabeta.chipbox.js.wasm.UsfWasmCore
import net.sigmabeta.chipbox.js.wasm.mirrorDirToMemfs
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * [Emulator] subclass that drives the lazyusf2 N64 emulator via the Emscripten-built
 * `chipbox_usf.wasm` module. See [WasmSsfEmulator] for the shared PSF-family lifecycle —
 * MEMFS mirror → C-side `loadFile(path)` → render → teardown.
 *
 * Note: the cached interpreter is ~5-10x slower than the native x86_64 dynarec path on JVM
 * but still well under realtime for the USF library. If a track underruns, look here first.
 */
class WasmUsfEmulator(
    private val fileSystem: FileSystem,
    loadDispatcher: CoroutineDispatcher,
) : Emulator() {
    // App-lifetime: the module load outlives any one playback session, so it is not tied to a
    // Director call. The graph passes `SageDispatchers.computation`.
    private val loadScope = CoroutineScope(SupervisorJob() + loadDispatcher)

    private var core: UsfWasmCore? = null
    private var lastErrorMessage: String? = null

    /**
     * Only to stay in step with `UsfEmulator`: WASM always rounds to nearest, so version 2 changed
     * nothing here.
     */
    override val renderVersion: Int = 2

    override val supportedFileExtensions: List<String> = listOf(
        "usf", // Ultra Sound Format (Nintendo 64)
        "miniusf", // USF that depends on a `_lib.usf` sibling
    )

    override suspend fun ensureNativeLibReady() {
        if (loadedModule != null) return
        val pending = loadInProgress ?: loadScope.async { loadChipboxUsf() }.also { loadInProgress = it }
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
            "WasmUsfEmulator.loadNativeLib() called before ensureNativeLibReady() — the " +
                "PcmTrackSource factory should have awaited it before reaching here."
        }
        core = UsfWasmCore(module)
    }

    override fun loadTrackInternal(path: String) {
        val module = loadedModule
        val core = this.core
        if (module == null || core == null) {
            lastErrorMessage = "WasmUsfEmulator not initialized — loadNativeLib first."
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
        core?.sampleRate() ?: UsfWasmCore.DEFAULT_SAMPLE_RATE

    companion object {
        @Suppress("ObjectPropertyName")
        private var loadedModule: ChipboxUsfModule? = null

        @Suppress("ObjectPropertyName")
        private var loadInProgress: Deferred<ChipboxUsfModule>? = null
    }
}
