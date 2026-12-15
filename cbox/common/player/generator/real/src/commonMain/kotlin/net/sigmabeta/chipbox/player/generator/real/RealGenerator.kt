package net.sigmabeta.chipbox.player.generator.real

import kotlinx.coroutines.CoroutineDispatcher
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.player.buffer.ProducerBufferManager
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.cache.real.LiveRenderLauncher
import net.sigmabeta.chipbox.player.cache.real.RealPcmTrackSourceFactory
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.generator.BaseGenerator
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.utils.ioDispatcher
import net.sigmabeta.sage.logging.Hatchet
import okio.FileSystem
import okio.Path

/**
 * Production [Generator] for both targets. Wires a [RealPcmTrackSourceFactory] over the
 * supplied native emulators (selected per-track by file extension); the factory owns input
 * staging and the render-ahead PCM cache (the real work lives in the pure-JVM
 * `:cbox:common:player:cache:real`).
 *
 * Takes the staging / PCM-cache directories as okio [Path]s plus the [FileSystem] to use. The
 * Android DI module derives the dirs from `Context.cacheDir` and supplies `FileSystem.SYSTEM`;
 * the JVM app passes a work dir and the same system filesystem. The old Android-only twin's
 * `Context` parameter was never a platform seam — just these two dirs — so one `sage.kmp`
 * module serves both variants.
 *
 * [renderLauncher] decides where a cache miss's emulator runs; null keeps the factory's default
 * (in process, on the emulator thread), which is what Android and desktop use. The web app passes
 * its emulator-worker launcher.
 */
class RealGenerator(
    repository: Repository,
    contentSourceRegistry: ContentSourceRegistry,
    bufferManager: ProducerBufferManager,
    emulators: List<Emulator>,
    stagingDir: Path,
    pcmCacheDir: Path,
    fileSystem: FileSystem,
    hatchet: Hatchet,
    dispatcher: CoroutineDispatcher = ioDispatcher,
    renderLauncher: LiveRenderLauncher? = null,
) : BaseGenerator(repository, contentSourceRegistry, bufferManager, hatchet, dispatcher) {

    override val pcmSourceFactory: PcmTrackSource.Factory = if (renderLauncher == null) {
        RealPcmTrackSourceFactory(
            emulators = emulators,
            stagingDir = stagingDir,
            pcmCacheDir = pcmCacheDir,
            fileSystem = fileSystem,
            contentSourceRegistry = contentSourceRegistry,
            hatchet = hatchet,
        )
    } else {
        RealPcmTrackSourceFactory(
            emulators = emulators,
            stagingDir = stagingDir,
            pcmCacheDir = pcmCacheDir,
            fileSystem = fileSystem,
            contentSourceRegistry = contentSourceRegistry,
            hatchet = hatchet,
            renderLauncher = renderLauncher,
        )
    }
}
