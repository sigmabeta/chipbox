package net.sigmabeta.chipbox.player.cache.real

import kotlinx.coroutines.CoroutineDispatcher
import net.sigmabeta.chipbox.contentsource.ContentSource
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.ChainFile
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.PcmCacheKey
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.EmulatorSelector
import net.sigmabeta.sage.logging.Hatchet
import okio.FileSystem
import okio.Path

/**
 * Production [PcmTrackSource.Factory]. Decides per-track whether to serve from a complete
 * cached file or to start a render-ahead session backed by a live emulator.
 *
 * Selects the emulator by file extension (matching what `RealGenerator` used to do).
 * Constructs the [PcmCacheKey] from a hash of the source bytes plus chain files; this hash is
 * deliberately the only place where cache identity is decided, so changes to chain-file
 * resolution stay in lockstep with cache invalidation.
 *
 * Stages input via [stageTrack] (shared with [UncachedPcmTrackSourceFactory]): native emulators
 * expect a real filesystem path, so source bytes plus any chain files are written into a
 * per-track directory under [stagingDir] before the emulator is constructed. The directory is
 * cleaned up when the source closes.
 *
 * The key needs only the source hash, the track number and the backend's
 * [Emulator.renderVersion]; the output rate is read back from the cache file's header. So the
 * complete-cache check runs before staging or constructing anything, for every backend: a warm
 * hit performs no native track load, emulator reset or teardown.
 *
 * A miss's live render comes from [renderLauncher]. The default, [InProcessRenderLauncher], runs
 * the emulator in this process on [emulatorDispatcher] (Android and desktop), the one thread the
 * process-wide emulator cores are confined to; the web app supplies one that renders in its
 * emulator worker. The launcher readies the backend before staging and owns the staging directory
 * once the track is staged. A launcher that [LiveRenderLauncher.takesTrackInMemory] (the web
 * worker's) gets the staged files as bytes instead, and nothing is written to [stagingDir].
 *
 * [loopSearchStore] turns loop searching on; null, the default, leaves everything as described above.
 * With one, a track that [needsLoopSearch] always misses: its render runs on for up to the detector's
 * 5 minutes, and [CachingPcmSource] seals the file at the length found. Every other track hits only an
 * entry rendered for its own length. It needs a [renderLauncher] that
 * [LiveRenderLauncher.searchesForLoops] and is ignored otherwise.
 *
 * [diskDispatcher] runs the render-ahead writer that fills the cache file (the graph passes
 * `SageDispatchers.disk`).
 */
class RealPcmTrackSourceFactory(
    private val emulators: List<Emulator>,
    private val stagingDir: Path,
    private val pcmCacheDir: Path,
    private val fileSystem: FileSystem,
    private val contentSourceRegistry: ContentSourceRegistry,
    private val hatchet: Hatchet,
    private val diskDispatcher: CoroutineDispatcher,
    cacheCapBytes: Long = PcmCacheJanitor.DEFAULT_CAP_BYTES,
    emulatorDispatcher: CoroutineDispatcher =
        net.sigmabeta.chipbox.utils.emulatorDispatcher,
    private val renderLauncher: LiveRenderLauncher =
        InProcessRenderLauncher(fileSystem, hatchet, emulatorDispatcher),
    loopSearchStore: LoopSearchStore? = null,
) : PcmTrackSource.Factory {

    private val loopSearchStore = loopSearchStore?.takeIf { renderLauncher.searchesForLoops }

    private val hasher = PcmCacheHasher(contentSourceRegistry)

    private val janitor = PcmCacheJanitor(fileSystem, pcmCacheDir, cacheCapBytes, hatchet)

    init {
        janitor.runStartupCleanup()
    }

    override suspend fun open(track: Track, bytes: ByteArray): PcmTrackSource {
        val ext = track.extension
        // RSN archives are unpacked to an SPC during staging, so they play through the SPC emulator.
        val emuExt = playbackExtension(ext)
        val emulator = EmulatorSelector.select(emulators, emuExt)
            ?: throw IllegalArgumentException("No emulator found for extension '$emuExt'.")

        // In memory (the web app), each chain file is a network fetch: fetch it once for both the
        // key and the render, and let the bytes go when this open returns. On a file system both
        // read it, as they always have, so no chain file is held across the cache check.
        val chainFiles = if (renderLauncher.takesTrackInMemory) ChainFileMemo() else null
        val sourceHash = if (chainFiles == null) {
            hasher.hash(track, bytes)
        } else {
            hasher.hash(track, bytes, chainFiles::fetch)
        }

        fileSystem.createDirectories(pcmCacheDir)

        val key = PcmCacheKey(
            sourceHash = sourceHash,
            trackNumber = track.trackNumber,
            renderVersion = emulator.renderVersion,
        )
        val searchForLoop = loopSearchStore != null && track.needsLoopSearch
        openCached(key, track, searchForLoop)?.let { reader ->
            hatchet.i("Cache hit for ${track.title} (${key.filename()}); using CachedFilePcmSource.")
            return CachedFilePcmSource(reader, track.title, hatchet)
        }

        // Readies the backend before staging: the browser fetches and instantiates a WASM module
        // here on first use (in process, or in its emulator worker), so the page load skips ~4 MB
        // of upfront WASM transfer. A warm hit above never needs it.
        renderLauncher.prepare(emulator)

        val stagedTrack = track.asStagedPlaybackTrack().let { if (searchForLoop) it.withLoopSearchBudget() else it }
        val render = if (renderLauncher.takesTrackInMemory) {
            // The web app's worker stages its own copy: writing the track to the page's file
            // system only to read it back would cost the main thread a copy each way.
            val staged = stageTrackInMemory(
                track = track,
                ext = ext,
                mainBytes = bytes,
                contentSourceRegistry = contentSourceRegistry,
                hatchet = hatchet,
                fetchChain = checkNotNull(chainFiles)::fetch,
            )
            renderLauncher.startInMemory(emulator, stagedTrack, staged, searchForLoop)
        } else {
            val stagingTrackDir = stagingDir / "track-${track.id}"
            val stagedFile = stageTrack(
                track = track,
                ext = ext,
                mainBytes = bytes,
                stagingTrackDir = stagingTrackDir,
                fileSystem = fileSystem,
                contentSourceRegistry = contentSourceRegistry,
                hatchet = hatchet,
            )

            renderLauncher.start(
                emulator = emulator,
                track = stagedTrack,
                stagedFile = stagedFile,
                stagingTrackDir = stagingTrackDir,
                searchForLoop = searchForLoop,
            )
        }
        // Re-check: a concurrent writer may have sealed the entry while we were staging.
        val reader = closingOnFailure(render) { openCached(key, track, searchForLoop) }
        if (reader != null) {
            hatchet.i("Cache hit for ${track.title} (${key.filename()}); using CachedFilePcmSource.")
            try {
                render.close()
            } catch (t: Throwable) {
                hatchet.w("Error tearing down unused emulator source: ${t.message}")
            }
            return CachedFilePcmSource(reader, track.title, hatchet)
        }

        hatchet.i("Cache miss for ${track.title}; starting render-ahead.")
        val writer = closingOnFailure(render) {
            PcmCacheFile.openForWrite(
                fileSystem = fileSystem,
                cacheDir = pcmCacheDir,
                key = key,
                sampleRate = render.sampleRate,
                trackId = track.id,
                trackLengthMs = track.trackLengthMs,
            )
        }
        janitor.markInUse(writer.finalPath)
        return closingOnFailure(render) {
            try {
                CachingPcmSource(
                    render = render,
                    writer = writer,
                    fileSystem = fileSystem,
                    track = track,
                    key = key,
                    hatchet = hatchet,
                    dispatcher = diskDispatcher,
                    loopSearchStore = loopSearchStore.takeIf { searchForLoop },
                    onWriteComplete = {
                        janitor.markIdle(writer.finalPath)
                        janitor.enforceCap()
                    },
                    onWriteAbort = {
                        janitor.markIdle(writer.finalPath)
                    },
                )
            } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
                // It opens the file for reading. Without a source nothing else gives up the temp file.
                writer.abort()
                janitor.markIdle(writer.finalPath)
                throw t
            }
        }
    }

    /** The entry [track] may play from, or null: any complete one unless loop searching is on. */
    private fun openCached(key: PcmCacheKey, track: Track, searchForLoop: Boolean): PcmCacheFile.Reader? = when {
        loopSearchStore == null -> PcmCacheFile.openForRead(fileSystem, pcmCacheDir, key)
        searchForLoop -> null
        else -> PcmCacheFile.openForRead(fileSystem, pcmCacheDir, key, track.trackLengthMs)
    }

    /**
     * The chain files one open has fetched, by content source and URI. A read that returned
     * nothing is not remembered, so staging tries it again as it would have.
     */
    private class ChainFileMemo {
        private val fetched = HashMap<Pair<String, String>, ByteArray>()

        suspend fun fetch(source: ContentSource, chain: ChainFile): ByteArray? {
            val key = source.sourceId to chain.uri
            return fetched[key] ?: source.openBytes(chain.uri)?.also { fetched[key] = it }
        }
    }

    /**
     * Runs [block]; if it throws, closes [render] first. Until a source owns the render nothing
     * else would close it, and a leaked worker render would hold its core.
     */
    private suspend inline fun <T> closingOnFailure(render: CommittedRender, block: () -> T): T = try {
        block()
    } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
        render.close()
        throw t
    }
}
