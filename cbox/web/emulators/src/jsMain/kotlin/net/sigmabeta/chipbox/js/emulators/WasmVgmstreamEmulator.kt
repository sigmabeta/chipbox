package net.sigmabeta.chipbox.js.emulators

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import net.sigmabeta.chipbox.js.wasm.ChipboxVgmstreamModule
import net.sigmabeta.chipbox.js.wasm.loadChipboxVgmstream
import net.sigmabeta.chipbox.js.wasm.VgmstreamWasmCore
import net.sigmabeta.chipbox.js.wasm.mirrorDirToMemfs
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem
import okio.Path.Companion.toPath

/**
 * [Emulator] driving vgmstream via the Emscripten-built `chipbox_vgmstream.wasm`. Decodes
 * streamed game audio (ADX, HCA, BRSTM, STRM, FSB, ...). Different category from the chiptune
 * synthesizers — same lifecycle though (mirror staging dir to MEMFS, path-based load), with one
 * twist: the track number is passed in as the subsong index (vgmstream containers like FSB pack
 * many streams per file).
 *
 * Like the JVM `VgmstreamEmulator`, [supportedFileExtensions] is sourced from the native library.
 * On web, though, that list is unreadable until the WASM module loads, so extension probing goes
 * through [supportsExtension], which awaits the module first. Registered last in the emulator list
 * so dedicated chiptune emulators win shared extensions without paying the module load.
 *
 * With an [extensionSource] the list comes from there instead and this instance never loads the
 * module just to answer: the page passes one that asks the emulator worker (which loads the
 * module off the main thread and lists the same native extensions), so selecting a vgmstream
 * track costs the page nothing but a message. The list is fetched once; a failed fetch is not
 * kept, so the next selection retries.
 */
class WasmVgmstreamEmulator(
    private val fileSystem: FileSystem,
    loadDispatcher: CoroutineDispatcher,
    private val extensionSource: (suspend () -> List<String>)? = null,
) : Emulator() {
    // App-lifetime: the module load outlives any one playback session, so it is not tied to a
    // Director call. The graph passes `SageDispatchers.computation`.
    private val loadScope = CoroutineScope(SupervisorJob() + loadDispatcher)

    private var core: VgmstreamWasmCore? = null
    private var lastErrorMessage: String? = null
    private var loadedSampleRate: Int = DEFAULT_SAMPLE_RATE
    private var trackNumber: Int = 0

    private var sourcedExtensions: List<String>? = null

    private val moduleExtensions: List<String> by lazy {
        val module = loadedModule
            ?: error("WasmVgmstreamEmulator.supportedFileExtensions read before module loaded.")
        VgmstreamWasmCore(module).supportedExtensions()
    }

    override val supportedFileExtensions: List<String> get() = sourcedExtensions ?: moduleExtensions

    /**
     * Loading the module is the only way to learn the extension list, so the lazy, ordered
     * selector reaches this only for a track no earlier emulator claimed. [ensureNativeLibReady]
     * dedupes the load, so repeated selections (and the factory's follow-up call) reuse it.
     */
    override suspend fun supportsExtension(extension: String): Boolean {
        val source = extensionSource
        if (source == null) {
            ensureNativeLibReady()
        } else if (sourcedExtensions == null) {
            sourcedExtensions = source()
        }
        return isFileExtensionSupported(extension)
    }

    override suspend fun ensureNativeLibReady() {
        if (loadedModule != null) return
        val pending = loadInProgress ?: loadScope.async { loadChipboxVgmstream() }.also { loadInProgress = it }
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
            "WasmVgmstreamEmulator.loadNativeLib() called before ensureNativeLibReady() — the " +
                "PcmTrackSource factory should have awaited it before reaching here."
        }
        core = VgmstreamWasmCore(module)
    }

    override fun setTrackNumber(number: Int) {
        trackNumber = number
    }

    override fun loadTrackInternal(path: String) {
        val module = loadedModule
        val core = this.core
        if (module == null || core == null) {
            lastErrorMessage = "WasmVgmstreamEmulator not initialized — loadNativeLib first."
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
            loadedSampleRate = core.loadTrack(path, trackNumber)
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
        private var loadedModule: ChipboxVgmstreamModule? = null

        @Suppress("ObjectPropertyName")
        private var loadInProgress: Deferred<ChipboxVgmstreamModule>? = null
    }
}
