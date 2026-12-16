package net.sigmabeta.chipbox.player.cache.real

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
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
 * [diskDispatcher] runs the render-ahead writer that fills the cache file (the graph passes
 * `SageDispatchers.disk`). Native emulator calls stay on [emulatorDispatcher], the one thread the
 * process-wide emulator cores are confined to.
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
    private val emulatorDispatcher: CoroutineDispatcher =
        net.sigmabeta.chipbox.utils.emulatorDispatcher,
) : PcmTrackSource.Factory {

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

        val sourceHash = hasher.hash(track, bytes)

        fileSystem.createDirectories(pcmCacheDir)

        val key = PcmCacheKey(
            sourceHash = sourceHash,
            trackNumber = track.trackNumber,
            renderVersion = emulator.renderVersion,
        )
        PcmCacheFile.openForRead(fileSystem, pcmCacheDir, key)?.let { reader ->
            hatchet.i("Cache hit for ${track.title} (${key.filename()}); using CachedFilePcmSource.")
            return CachedFilePcmSource(reader, track.title, hatchet)
        }

        // JS emulators fetch + instantiate their WASM module here on first use; deferring lets
        // the page load skip ~4 MB of upfront WASM transfer. No-op on JVM/Android. Selection may
        // already have done this for a backend whose extension list needs the module
        // (vgmstream); the call is idempotent. A warm hit above never needs the module.
        emulator.ensureNativeLibReady()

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

        // Construct on the emulator thread: the constructor calls into the native core
        // (loadTrack), which must not run concurrently with another track's generate/teardown of
        // the shared singleton.
        val emulatorSource = withContext(emulatorDispatcher) {
            EmulatorPcmSource(
                emulator = emulator,
                track = track.asStagedPlaybackTrack(),
                stagedFile = stagedFile,
                stagingTrackDir = stagingTrackDir,
                fileSystem = fileSystem,
                hatchet = hatchet,
                emulatorDispatcher = emulatorDispatcher,
                // The cache writer measures every committed buffer (after trailing-silence
                // trimming) and stores/reports that figure; measuring the same frames again inside
                // the emulator source would be a second full BS.1770 pass for an unused value.
                measureLoudness = false,
            )
        }
        // Re-check: a concurrent writer may have sealed the entry while we were staging.
        val reader = PcmCacheFile.openForRead(fileSystem, pcmCacheDir, key)
        if (reader != null) {
            hatchet.i("Cache hit for ${track.title} (${key.filename()}); using CachedFilePcmSource.")
            try {
                emulatorSource.close()
            } catch (t: Throwable) {
                hatchet.w("Error tearing down unused emulator source: ${t.message}")
            }
            return CachedFilePcmSource(reader, track.title, hatchet)
        }

        hatchet.i("Cache miss for ${track.title}; starting render-ahead.")
        val writer = PcmCacheFile.openForWrite(
            fileSystem = fileSystem,
            cacheDir = pcmCacheDir,
            key = key,
            sampleRate = emulatorSource.sampleRate,
            trackId = track.id,
            trackLengthMs = track.trackLengthMs,
        )
        janitor.markInUse(writer.finalPath)
        return CachingPcmSource(
            emulatorSource = emulatorSource,
            writer = writer,
            fileSystem = fileSystem,
            track = track,
            key = key,
            hatchet = hatchet,
            dispatcher = diskDispatcher,
            onWriteComplete = {
                janitor.markIdle(writer.finalPath)
                janitor.enforceCap()
            },
            onWriteAbort = {
                janitor.markIdle(writer.finalPath)
            },
        )
    }
}
