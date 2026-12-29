package net.sigmabeta.chipbox.js.emulators

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import net.sigmabeta.chipbox.js.wasm.ChipboxPsfModule
import net.sigmabeta.chipbox.js.wasm.loadChipboxPsf
import net.sigmabeta.chipbox.js.wasm.PsfWasmCore
import net.sigmabeta.chipbox.js.wasm.mirrorDirToMemfs
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * [Emulator] subclass driving slopsf (PSF1/PSF2 HLE) via the Emscripten-built
 * `chipbox_psf.wasm` module. PSX and PS2 both route here — slopsf sniffs the version internally.
 *
 * Lifecycle matches [WasmSsfEmulator] / [WasmUsfEmulator] — mirror the staged track dir into
 * the WASM module's MEMFS, then call the path-based C `loadFile`. PSF2's directory-structured
 * wave-bank refs work because `mirrorDirToMemfs` walks the staging dir as `TrackStager` lays
 * it out (main file + flat `_lib*` siblings).
 */
class WasmPsfEmulator(
    private val fileSystem: FileSystem,
    loadDispatcher: CoroutineDispatcher,
) : Emulator() {
    // App-lifetime: the module load outlives any one playback session, so it is not tied to a
    // Director call. The graph passes `SageDispatchers.computation`.
    private val loadScope = CoroutineScope(SupervisorJob() + loadDispatcher)

    private var core: PsfWasmCore? = null
    private var lastErrorMessage: String? = null

    /**
     * 3: the emulated BIOS has its own random numbers, so a song that uses them renders the same PCM
     * every time. 2: a halted core reports zero frames on every later read instead of claiming a full
     * buffer of its stale contents. Keep in step with `PsfEmulator`, which runs the same `Psf.cpp`.
     */
    override val renderVersion: Int = RENDER_VERSION

    override val supportedFileExtensions: List<String> = listOf(
        "psf", // PlayStation Sound Format (PSX)
        "minipsf", // PSF that depends on a `_lib.psf` sibling
        "psf2", // PlayStation 2 Sound Format
        "minipsf2", // PSF2 that depends on a `_lib.psf2` sibling
    )

    override suspend fun ensureNativeLibReady() {
        if (loadedModule != null) return
        val pending = loadInProgress ?: loadScope.async { loadChipboxPsf() }.also { loadInProgress = it }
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
            "WasmPsfEmulator.loadNativeLib() called before ensureNativeLibReady() — the " +
                "PcmTrackSource factory should have awaited it before reaching here."
        }
        core = PsfWasmCore(module)
    }

    override fun loadTrackInternal(path: String) {
        val module = loadedModule
        val core = this.core
        if (module == null || core == null) {
            lastErrorMessage = "WasmPsfEmulator not initialized — loadNativeLib first."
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
        core?.sampleRate() ?: PsfWasmCore.DEFAULT_SAMPLE_RATE

    companion object {
        private const val RENDER_VERSION = 3

        // Every WasmPsfEmulator shares the one WASM module; each has its own emulator inside it.
        @Suppress("ObjectPropertyName")
        private var loadedModule: ChipboxPsfModule? = null

        @Suppress("ObjectPropertyName")
        private var loadInProgress: Deferred<ChipboxPsfModule>? = null
    }
}
