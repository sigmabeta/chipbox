package net.sigmabeta.chipbox.player.cache.real

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.contentsource.ContentSource
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.player.cache.PcmCacheFormat
import net.sigmabeta.chipbox.player.cache.PcmCacheKey
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.cache.fake.SyntheticMusic
import net.sigmabeta.chipbox.player.cache.fake.parityTrack
import net.sigmabeta.chipbox.player.common.LOOP_DETECTOR_VERSION
import net.sigmabeta.chipbox.player.common.RenderCommitGate
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.RENDER_BUFFER_FRAMES
import net.sigmabeta.sage.logging.BluntHatchet
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Loop searching through the real factory, launcher and detector, over synthetic audio: which tracks
 * are searched, which cache entries each may play from, and what a search leaves on disk.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class RealPcmTrackSourceFactoryLoopSearchTest {

    private val fileSystem = FileSystem.SYSTEM
    private lateinit var workDir: File
    private lateinit var cacheDir: Path

    private val saves = mutableListOf<Triple<Track, Int, Long?>>()
    private val store = LoopSearchStore { track, version, lengthMs -> saves.add(Triple(track, version, lengthMs)) }
    private val registry = ContentSourceRegistry(setOf(NoContent))

    @BeforeTest
    fun setUp() {
        workDir = Files.createTempDirectory("factory-loop-search-").toFile()
        cacheDir = File(workDir, "pcm").toOkioPath()
    }

    @AfterTest
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `a found loop is played, saved and cached, and the next play doesn't search`() = runTest {
        val core = SyntheticCore(loopSeconds = 4)
        val factory = factory(core, store)

        val first = factory.open(track, BYTES)
        assertIs<CachingPcmSource>(first)
        val lengthMs = assertNotNull(first.playLengthMs)
        assertEquals(14_000.0, lengthMs.toDouble(), 100.0, "2 s of intro and three loops")
        val frames = (lengthMs + track.fadeLengthMs) * RATE / 1_000
        assertEquals(frames, first.drain())
        first.close()
        assertEquals(listOf(Triple(track, LOOP_DETECTOR_VERSION, lengthMs as Long?)), saves)
        assertEquals(frames, header().frameCount)
        assertEquals(lengthMs, header().trackLengthMs)
        assertEquals(1, core.loads)

        val second = factory.open(track.searched(lengthMs), BYTES)
        assertIs<CachedFilePcmSource>(second)
        assertEquals(frames, second.drain())
        second.close()
        assertEquals(1, core.loads)
        assertEquals(1, saves.size)
    }

    @Test
    fun `the stored loudness is that of the audio kept`() = runTest {
        // Without a fade the file ends seconds before the search does, and the audio after it is louder.
        val core = SyntheticCore(loopSeconds = 4, louderFromSecond = 47)
        val source = factory(core, store).open(track.copy(fadeLengthMs = 0L), BYTES)
        source.close()

        val header = header()
        val gate = RenderCommitGate(RATE)
        val pcm = ShortArray(RENDER_BUFFER_FRAMES * 2)
        val reader = assertNotNull(PcmCacheFile.openForRead(fileSystem, cacheDir, key()))
        for (buffer in 0 until header.frameCount / RENDER_BUFFER_FRAMES) {
            assertEquals(RENDER_BUFFER_FRAMES, reader.readFrames(pcm, buffer * RENDER_BUFFER_FRAMES))
            gate.onBuffer(pcm, RENDER_BUFFER_FRAMES)
        }
        reader.close()
        assertEquals(gate.loudnessLufs, header.integratedLufs)
        assertEquals(gate.truePeakDbtp, header.truePeakDbtp)
        assertTrue(core.frames > header.frameCount + 2 * RATE, "the render must have gone on past the end")
    }

    @Test
    fun `no loop in 5 minutes leaves the default length, and the next play doesn't search`() = runTest {
        val core = SyntheticCore(loopSeconds = null)
        val factory = factory(core, store)

        val source = factory.open(track, BYTES)
        assertEquals(DEFAULT_LENGTH_MS, source.playLengthMs)
        assertEquals(156L * RATE, source.drain())
        source.close()

        assertNull(saves.single().third)
        assertEquals(300.0, core.frames.toDouble() / RATE, 1.0)
        assertEquals(156L * RATE, header().frameCount)
        assertEquals(DEFAULT_LENGTH_MS, header().trackLengthMs)
        val searched = track.copy(loopDetectorVersion = LOOP_DETECTOR_VERSION)
        assertIs<CachedFilePcmSource>(factory.open(searched, BYTES)).close()
    }

    @Test
    fun `trailing silence beats a loop that was not confirmed yet`() = runTest {
        val source = factory(SyntheticCore(loopSeconds = 4, silentFromSecond = 40), store).open(track, BYTES)

        val endFrame = source.drain()
        assertEquals(40.0 * RATE, endFrame.toDouble(), 2.0, "not the end of the buffer the music ended in")
        source.close()
        assertEquals(40_000L, saves.single().third)
        assertEquals(40_000L, header().trackLengthMs)
        assertEquals(endFrame, header().frameCount)
    }

    @Test
    fun `a song that ends after repeating itself keeps its end, and the next play doesn't search`() = runTest {
        for (endsHeld in listOf(false, true)) {
            fileSystem.deleteRecursively(cacheDir, mustExist = false)
            saves.clear()
            val core = SyntheticCore(loopSeconds = 4, silentFromSecond = 194, silence = if (endsHeld) 125 else 0)
            val factory = factory(core, store)

            val first = factory.open(track, BYTES)
            val lengthMs = assertNotNull(first.playLengthMs)
            assertEquals(194_000.0, lengthMs.toDouble(), 1.0)
            val frames = first.drain()
            first.close()
            assertEquals(lengthMs, saves.single().third)
            assertEquals(lengthMs, header().trackLengthMs)
            assertEquals(frames, header().frameCount, "no fade after it")
            assertEquals(194.0 * RATE, frames.toDouble(), 2.0)
            assertTrue(core.frames <= 200L * RATE, "the render must stop with the song")

            val second = factory.open(track.searched(lengthMs), BYTES)
            assertIs<CachedFilePcmSource>(second)
            assertEquals(frames, second.drain())
            second.close()
            assertEquals(1, core.loads)
        }
    }

    @Test
    fun `an unsearched track misses the entry rendered at the default length and replaces it`() = runTest {
        for (source in listOf(TrackLengthSource.DEFAULT, TrackLengthSource.UNKNOWN)) {
            saves.clear()
            seed(DEFAULT_LENGTH_MS)
            val unsearched = track.copy(lengthSource = source)

            val opened = factory(SyntheticCore(loopSeconds = 4), store).open(unsearched, BYTES)
            assertIs<CachingPcmSource>(opened)
            opened.close()

            assertEquals(unsearched, saves.single().first)
            assertEquals(saves.single().third, header().trackLengthMs)
            assertNotEquals(DEFAULT_LENGTH_MS, header().trackLengthMs)
        }
    }

    @Test
    fun `an unsearched track plays its old entry while searching is off`() = runTest {
        seed(DEFAULT_LENGTH_MS)
        val core = SyntheticCore(loopSeconds = 4)

        assertIs<CachedFilePcmSource>(factory(core, store = null).open(track, BYTES)).close()
        assertEquals(0, core.loads)
    }

    @Test
    fun `a length that may be real is never searched`() = runTest {
        val real = listOf(
            track.copy(lengthSource = TrackLengthSource.FILE),
            track.copy(lengthSource = TrackLengthSource.FILE, trackLengthMs = 60_000L),
            track.copy(lengthSource = TrackLengthSource.UNKNOWN, trackLengthMs = 60_000L),
        )
        for (candidate in real) {
            fileSystem.deleteRecursively(cacheDir, mustExist = false)
            val core = SyntheticCore(loopSeconds = 4)
            val factory = factory(core, store)

            val rendered = factory.open(candidate, BYTES)
            assertIs<CachingPcmSource>(rendered)
            assertNull(rendered.playLengthMs)
            rendered.close()
            assertEquals(candidate.trackLengthMs, header().trackLengthMs)
            val plannedFrames = (candidate.trackLengthMs + candidate.fadeLengthMs) * RATE / 1_000
            assertEquals(plannedFrames.toDouble(), core.frames.toDouble(), 2.0 * RENDER_BUFFER_FRAMES)

            assertIs<CachedFilePcmSource>(factory.open(candidate, BYTES)).close()
            assertEquals(1, core.loads)
        }
        assertEquals(emptyList(), saves)
    }

    @Test
    fun `two copies of a song with different lengths don't play each other's entry`() = runTest {
        val core = SyntheticCore(loopSeconds = 4)
        val factory = factory(core, store)
        val tagged = track.copy(id = 2L, lengthSource = TrackLengthSource.FILE, trackLengthMs = 60_000L)
        val detected = track.searched(46_000L)

        for ((loads, copy) in listOf(tagged, detected, tagged).withIndex()) {
            val source = factory.open(copy, BYTES)
            assertIs<CachingPcmSource>(source)
            source.close()
            assertEquals(copy.trackLengthMs, header().trackLengthMs)
            assertEquals(loads + 1, core.loads)
            assertIs<CachedFilePcmSource>(factory.open(copy, BYTES)).close()
        }
        // As today with searching off: whichever was rendered last serves both.
        assertIs<CachedFilePcmSource>(factory(core, store = null).open(detected, BYTES)).close()
        assertEquals(emptyList(), saves)
    }

    @Test
    fun `a launcher that can't search leaves searching off`() = runTest {
        seed(DEFAULT_LENGTH_MS)
        val inProcess = InProcessRenderLauncher(fileSystem, BluntHatchet(), Dispatchers.Unconfined)
        val launcher = object : LiveRenderLauncher by inProcess {
            override val searchesForLoops = false
        }

        val factory = factory(SyntheticCore(loopSeconds = 4), store, launcher)
        assertIs<CachedFilePcmSource>(factory.open(track, BYTES)).close()
    }

    // ---- helpers ----

    private val track = parityTrack(DEFAULT_LENGTH_MS, extension = "bin")
        .copy(fadeLengthMs = 6_000L, lengthSource = TrackLengthSource.DEFAULT, fileStamp = "10-20")

    private fun Track.searched(lengthMs: Long) = copy(
        trackLengthMs = lengthMs,
        lengthSource = TrackLengthSource.DETECTED,
        loopDetectorVersion = LOOP_DETECTOR_VERSION,
    )

    private fun TestScope.factory(
        core: Emulator,
        store: LoopSearchStore?,
        launcher: LiveRenderLauncher = InProcessRenderLauncher(fileSystem, BluntHatchet(), Dispatchers.Unconfined),
    ) = RealPcmTrackSourceFactory(
        emulators = listOf(core),
        stagingDir = File(workDir, "staging").toOkioPath(),
        pcmCacheDir = cacheDir,
        fileSystem = fileSystem,
        contentSourceRegistry = registry,
        hatchet = BluntHatchet(),
        // The writer runs inside open(), so the answer is known when it returns.
        diskDispatcher = UnconfinedTestDispatcher(testScheduler),
        renderLauncher = launcher,
        loopSearchStore = store,
    )

    private suspend fun key() =
        PcmCacheKey(PcmCacheHasher(registry).hash(track, BYTES), track.trackNumber, renderVersion = 1)

    private suspend fun header() =
        assertNotNull(PcmCacheFile.readHeader(fileSystem, cacheDir / key().filename()))

    private suspend fun seed(lengthMs: Long) {
        fileSystem.deleteRecursively(cacheDir, mustExist = false)
        val writer = PcmCacheFile.openForWrite(fileSystem, cacheDir, key(), RATE, track.id, lengthMs)
        writer.appendFrames(shortArrayOf(1, 1), 1)
        writer.complete(track.id, lengthMs, integratedLufs = -14.0, truePeakDbtp = -1.0)
        writer.promote()
        assertEquals(PcmCacheFormat.HEADER_SIZE_BYTES + 4L, fileSystem.metadata(writer.finalPath).size)
    }

    private suspend fun PcmTrackSource.drain(): Long {
        val buffer = ShortArray(RENDER_BUFFER_FRAMES * 2)
        var total = 0L
        while (!isOver) {
            val read = readFrames(buffer)
            check(read > 0) { "nothing to read at $total: ${getLastError()}" }
            total += read
        }
        return total
    }

    private object NoContent : ContentSource {
        override val sourceId = "test"
        override suspend fun openBytes(identifier: String): ByteArray? = null
    }

    /** Plays [SyntheticMusic] until it is stopped. */
    private class SyntheticCore(
        loopSeconds: Int?,
        private val louderFromSecond: Int = Int.MAX_VALUE,
        private val silentFromSecond: Int = Int.MAX_VALUE,
        private val silence: Short = 0,
    ) : Emulator() {
        private val music = SyntheticMusic(RATE, loopSeconds)
        var loads = 0
            private set
        var frames = 0L
            private set

        override val supportedFileExtensions = listOf("bin")
        override fun loadNativeLib() = Unit
        override fun loadTrackInternal(path: String) {
            loads++
            frames = 0L
        }
        override fun teardownInternal() = Unit
        override fun getLastError(): String? = null
        override fun getSampleRateInternal() = RATE

        override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int {
            for (i in 0 until framesPerBuffer) {
                val sample = sampleAt(frames++)
                buffer[i * 2] = sample
                buffer[i * 2 + 1] = sample
            }
            return framesPerBuffer
        }

        private fun sampleAt(frame: Long): Short {
            val second = frame / RATE
            return when {
                second >= silentFromSecond -> silence
                second >= louderFromSecond -> music.sampleAt(frame, gain = 1.3)
                else -> music.sampleAt(frame)
            }
        }
    }

    private companion object {
        const val RATE = 8_000
        val BYTES = "synthetic".toByteArray()
    }
}
