package net.sigmabeta.chipbox.js.emulators

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import net.sigmabeta.chipbox.js.wasm.ChipboxGmeModule
import net.sigmabeta.chipbox.js.wasm.GmeWasmCore
import net.sigmabeta.chipbox.js.wasm.loadChipboxGme
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * [Emulator] subclass that drives libgme via the Emscripten-built `chipbox_gme.wasm` module
 * (built by `:apps:js:buildGmeWasm`). The JS twin of
 * `cbox/common/player/emulators/gme/real/src/main/java/.../GmeEmulator.kt`.
 *
 * The chipbox Emulator contract is path-based: `loadTrackInternal(path: String)` hands the
 * native side a filesystem path it can `fopen`. There's no real filesystem in the browser, but
 * the chipbox pipeline already routes through `okio.FileSystem` (we wire `FakeFileSystem` in
 * `WebModules`) — and the input staging in `RealPcmTrackSourceFactory` writes the source bytes
 * to that filesystem before handing the path here. We just read them back out via the same
 * okio instance and push them into the WASM heap via [GmeWasmCore.loadTrack].
 *
 * The trip through okio is a wasted copy on the order of one chiptune file (KB to a few MB),
 * which is a fine cost to pay for reusing the entire RealGenerator + RealPcmTrackSourceFactory
 * + BaseGenerator chain unchanged.
 *
 * #### Native-lib lifecycle
 * The WASM module load is async (script tag + `chipboxGme()` promise) but [Emulator.loadNativeLib]
 * is a synchronous hook. [ensureNativeLibReady] (suspending) drives the load lazily on first
 * use — the factory calls it before constructing the source. Subsequent track loads short-circuit
 * once [loadedModule] is set. Concurrent first-uses dedupe via [loadInProgress] so we don't fire
 * the script-tag fetch twice.
 */
class WasmGmeEmulator(
    private val fileSystem: FileSystem,
    loadDispatcher: CoroutineDispatcher,
) : Emulator() {
    // App-lifetime: the module load outlives any one playback session, so it is not tied to a
    // Director call. The graph passes `SageDispatchers.computation`.
    private val loadScope = CoroutineScope(SupervisorJob() + loadDispatcher)

    private var core: GmeWasmCore? = null

    private var trackNumber: Int = 0
    private var lastErrorMessage: String? = null
    private var loadedSampleRate: Int = DEFAULT_SAMPLE_RATE

    override val supportedFileExtensions: List<String> = listOf(
        "gbs", // Game Boy Sound System
        "nsf", // NES Sound Format
        "nsfe", // NES Sound Format Extended
        "spc", // Super NES SPC700
    )

    override suspend fun ensureNativeLibReady() {
        if (loadedModule != null) return
        val pending = loadInProgress ?: loadScope.async { loadChipboxGme() }.also { loadInProgress = it }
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
            "WasmGmeEmulator.loadNativeLib() called before ensureNativeLibReady() — the " +
                "PcmTrackSource factory should have awaited it before reaching here."
        }
        core = GmeWasmCore(module)
    }

    override fun setTrackNumber(number: Int) {
        trackNumber = number
    }

    override fun loadTrackInternal(path: String) {
        val core = checkNotNull(core) { "WasmGmeEmulator not initialized — loadNativeLib first." }
        teardownInternal()
        val bytes = try {
            fileSystem.read(path.toPath()) { readByteArray() }
        } catch (t: Throwable) {
            lastErrorMessage = "Failed to read staged track from $path: ${t.message}"
            return
        }
        try {
            loadedSampleRate = core.loadTrack(bytes, trackNumber)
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

        // Cached module reference, populated by the first successful `loadChipboxGme()`. Held
        // statically so every WasmGmeEmulator shares the one WASM module; each has its own emulator
        // inside it.
        @Suppress("ObjectPropertyName")
        private var loadedModule: ChipboxGmeModule? = null

        // Single-flight deferred for concurrent first-uses (e.g. user queues two GME tracks
        // back-to-back). Kotlin/JS is single-threaded, so a simple check-and-assign is safe.
        @Suppress("ObjectPropertyName")
        private var loadInProgress: Deferred<ChipboxGmeModule>? = null
    }
}
