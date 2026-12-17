package net.sigmabeta.chipbox.player.cache.real

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.contentsource.ContentSource
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.ChainFile
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.sage.logging.BasicHatchet
import okio.Path
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A launcher that [LiveRenderLauncher.takesTrackInMemory] (the web app's worker launcher) gets a
 * cache miss's files as bytes: the same names and bytes [stageTrack] would write, with nothing
 * written to the factory's file system, and the same error when a chain file cannot be read.
 */
class InMemoryStagingTest {

    private val main = byteArrayOf(1, 2, 3)
    private val libA = ByteArray(LIB_SIZE) { it.toByte() }
    private val libB = byteArrayOf(9, 8, 7)
    private val source = CountingSource(mapOf("uri-a" to libA, "uri-b" to libB))
    private val fileSystem = MemoryFileSystem { 0L }

    @Test
    fun aMissHandsTheLauncherTheMainAndChainFilesWithoutStagingThem() = runTest {
        val launcher = RecordingLauncher()
        val track = track(listOf(ChainFile("b.lib", "uri-b"), ChainFile("a.lib", "uri-a")))

        assertFailsWith<Handed> { factory(launcher).open(track, main) }

        val staged = launcher.staged!!
        assertEquals("main.$EXTENSION", staged.mainFile)
        assertEquals(listOf("main.$EXTENSION", "b.lib", "a.lib"), staged.files.map { it.name })
        val byName = staged.files.associateBy { it.name }
        assertSame(main, byName.getValue("main.$EXTENSION").bytes, "the main bytes are handed over as they are")
        assertFalse(byName.getValue("main.$EXTENSION").exclusive, "the caller's bytes are never the launcher's to take")
        assertContentEquals(libA, byName.getValue("a.lib").bytes)
        assertContentEquals(libB, byName.getValue("b.lib").bytes)
        assertTrue(byName.getValue("a.lib").exclusive && byName.getValue("b.lib").exclusive)
        assertFalse(fileSystem.exists(STAGING_DIR / "track-1"), "nothing is staged on the page's file system")
    }

    @Test
    fun eachChainFileIsFetchedOnceForTheKeyAndTheRender() = runTest {
        val launcher = RecordingLauncher()
        val track = track(listOf(ChainFile("b.lib", "uri-b"), ChainFile("a.lib", "uri-a")))

        assertFailsWith<Handed> { factory(launcher).open(track, main) }

        assertEquals(mapOf("uri-a" to 1, "uri-b" to 1), source.reads)
    }

    @Test
    fun aChainFileTheKeyCouldNotReadIsFetchedAgainForTheRender() = runTest {
        val flaky = FlakySource(libA)
        val launcher = RecordingLauncher()
        val factory = RealPcmTrackSourceFactory(
            emulators = listOf(FixedEmulator()),
            stagingDir = STAGING_DIR,
            pcmCacheDir = "/cache".toPath(),
            fileSystem = fileSystem,
            contentSourceRegistry = ContentSourceRegistry(setOf(flaky)),
            hatchet = BasicHatchet(),
            diskDispatcher = Dispatchers.Default,
            renderLauncher = launcher,
        )

        assertFailsWith<Handed> { factory.open(track(listOf(ChainFile("a.lib", "uri-a"))), main) }

        assertEquals(2, flaky.reads, "a failed read is not remembered")
        assertContentEquals(libA, launcher.staged!!.files.single { it.name == "a.lib" }.bytes)
    }

    @Test
    fun anUnreadableChainFileFailsAsStagingDoes() = runTest {
        val launcher = RecordingLauncher()
        val track = track(listOf(ChainFile("gone.lib", "uri-gone")))

        val error = assertFailsWith<IllegalStateException> { factory(launcher).open(track, main) }

        assertEquals("Failed to read chain file 'gone.lib' for track 1.", error.message)
        assertEquals(null, launcher.staged, "the launcher never starts")
    }

    @Test
    fun aMissingContentSourceFailsAsStagingDoes() = runTest {
        val launcher = RecordingLauncher()
        val track = track(listOf(ChainFile("a.lib", "uri-a"))).copy(source = "elsewhere")

        val error = assertFailsWith<IllegalStateException> { factory(launcher).open(track, main) }

        assertEquals("No content source 'elsewhere' — cannot stage 1 chain file(s) for track 1.", error.message)
    }

    private fun factory(launcher: LiveRenderLauncher) = RealPcmTrackSourceFactory(
        emulators = listOf(FixedEmulator()),
        stagingDir = STAGING_DIR,
        pcmCacheDir = "/cache".toPath(),
        fileSystem = fileSystem,
        contentSourceRegistry = ContentSourceRegistry(setOf(source)),
        hatchet = BasicHatchet(),
        diskDispatcher = Dispatchers.Default,
        renderLauncher = launcher,
    )

    private fun track(chainFiles: List<ChainFile>) = Track(
        id = 1L,
        path = "/library/track.$EXTENSION",
        source = "test",
        title = "Track",
        trackLengthMs = 0L,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        chainFiles = chainFiles,
        extension = EXTENSION,
        platform = Platform.OTHER,
    )

    /** Ends the open once the launcher has what the factory handed it. */
    private class Handed : RuntimeException("handed over")

    private class RecordingLauncher : LiveRenderLauncher {
        var staged: StagedTrack? = null

        override val takesTrackInMemory: Boolean get() = true

        override suspend fun prepare(emulator: Emulator) = Unit

        override suspend fun start(
            emulator: Emulator,
            track: Track,
            stagedFile: Path,
            stagingTrackDir: Path,
        ): CommittedRender = error("an in-memory launcher is never handed a staged directory")

        override suspend fun startInMemory(emulator: Emulator, track: Track, staged: StagedTrack): CommittedRender {
            this.staged = staged
            throw Handed()
        }
    }

    class CountingSource(private val bytesByUri: Map<String, ByteArray>) : ContentSource {
        override val sourceId: String = "test"
        val reads = mutableMapOf<String, Int>()

        override suspend fun openBytes(identifier: String): ByteArray? {
            reads[identifier] = (reads[identifier] ?: 0) + 1
            return bytesByUri[identifier]
        }
    }

    /** Fails its first read, then succeeds. */
    private class FlakySource(private val bytes: ByteArray) : ContentSource {
        override val sourceId: String = "test"
        var reads = 0

        override suspend fun openBytes(identifier: String): ByteArray? = if (reads++ == 0) null else bytes
    }

    private class FixedEmulator : Emulator() {
        override val supportedFileExtensions = listOf(EXTENSION)
        override fun loadNativeLib() = Unit
        override fun loadTrackInternal(path: String) = Unit
        override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int = 0
        override fun teardownInternal() = Unit
        override fun getLastError(): String? = null
        override fun getSampleRateInternal(): Int = 44_100
    }

    private companion object {
        const val EXTENSION = "minipsf"
        const val LIB_SIZE = 4_096
        val STAGING_DIR = "/staging".toPath()
    }
}
