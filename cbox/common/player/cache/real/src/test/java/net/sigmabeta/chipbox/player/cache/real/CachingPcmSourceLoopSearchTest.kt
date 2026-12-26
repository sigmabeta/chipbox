package net.sigmabeta.chipbox.player.cache.real

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.player.cache.PcmCacheFormat
import net.sigmabeta.chipbox.player.cache.fake.parityKey
import net.sigmabeta.chipbox.player.cache.fake.parityTrack
import net.sigmabeta.chipbox.player.common.LOOP_DETECTOR_VERSION
import net.sigmabeta.chipbox.player.common.LoopDetection
import net.sigmabeta.sage.logging.BluntHatchet
import okio.FileHandle
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a loop search's answer does to the cache file and to the play that is open. The render is a
 * script the test feeds step by step, and the writer runs unconfined, so each step has been handled
 * when [ScriptedRender.send] returns: the reader's position at the answer is exact.
 *
 * Every frame's samples hold the second it belongs to, and every chunk (one second) reports that
 * second as its loudness, so audio and loudness from the wrong place show.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CachingPcmSourceLoopSearchTest {

    private lateinit var workDir: File
    private lateinit var cacheDir: Path

    private val key = parityKey()
    private val render = ScriptedRender()
    private val saves = mutableListOf<Triple<Track, Int, Long?>>()
    private var completed = 0

    @BeforeTest
    fun setUp() {
        workDir = Files.createTempDirectory("caching-loop-search-").toFile()
        cacheDir = workDir.absolutePath.toPath()
    }

    @AfterTest
    fun tearDown() {
        workDir.deleteRecursively()
    }

    // ---- a loop found ----

    @Test
    fun `a loop found early ends a play that is well behind and seals the file there`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 60)
        source.readTo(10 * RATE)
        assertNull(source.playLengthMs)

        render.send(RenderStep.LoopSearched(LOOP_OF_46_S))

        assertEquals(46_000L, source.playLengthMs)
        assertEquals(listOf(Triple(track, LOOP_DETECTOR_VERSION, 46_000L as Long?)), saves)
        assertEquals(1, completed, "60 s are already written, so the render has to stop at once")
        assertEquals(52 * RATE, source.cachedFrames)
        assertFalse(source.isOver)
        assertEquals(52 * RATE, source.readToEnd(), "46 s and the 6 s fade")
        assertTrue(source.isOver)
        assertFalse(source.awaitingRender)
        assertEquals(51.0, source.loudnessLufs, "the dropped audio must not count")
        source.close()
        assertSealed(frames = 52 * RATE, lengthMs = 46_000L)
    }

    @Test
    fun `a new end that is not rendered yet is rendered on to, and no further`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 163)
        source.readTo(10 * RATE)

        render.send(RenderStep.LoopSearched(LOOP_OF_162_S))
        assertEquals(162_000L, source.playLengthMs)
        assertEquals(0, completed)

        render.audio(untilSecond = 167)
        assertEquals(0, completed)
        render.audio(untilSecond = 168)
        assertEquals(1, completed)
        assertEquals(168 * RATE, source.readToEnd(), "longer than the planned 2:36")
        source.close()
        assertSealed(frames = 168 * RATE, lengthMs = 162_000L)
    }

    @Test
    fun `a cursor exactly at the new length can still use it`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 60)
        source.readTo(46 * RATE)

        render.send(RenderStep.LoopSearched(LOOP_OF_46_S))

        assertEquals(46_000L, source.playLengthMs)
        assertEquals(52 * RATE, source.readToEnd())
        source.close()
    }

    @Test
    fun `a play already past the new length goes on as planned while the file ends at it`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 60)
        source.readTo(46 * RATE + 1)

        render.send(RenderStep.LoopSearched(LOOP_OF_46_S))

        assertNull(source.playLengthMs)
        assertEquals(46_000L, saves.single().third)
        assertEquals(0, completed, "this play still needs the rest")
        render.audio(untilSecond = 156)
        assertEquals(1, completed)
        assertEquals(156 * RATE, source.cachedFrames)
        assertEquals(156 * RATE, source.readToEnd())
        source.close()
        assertSealed(frames = 52 * RATE, lengthMs = 46_000L)
    }

    @Test
    fun `a play whose planned fade has begun ends as planned while the file is longer`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 163)
        source.readTo(150 * RATE)

        render.send(RenderStep.LoopSearched(LOOP_OF_162_S))

        assertNull(source.playLengthMs)
        assertEquals(156 * RATE, source.readToEnd())
        assertTrue(source.isOver)
        assertEquals(0, completed, "the file still needs the rest")
        render.audio(untilSecond = 168)
        assertEquals(1, completed)
        assertEquals(156 * RATE, source.cachedFrames)
        source.close()
        assertSealed(frames = 168 * RATE, lengthMs = 162_000L)
    }

    @Test
    fun `a seek ahead of the new length counts as past it`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 60)
        source.seek(100 * RATE)

        render.send(RenderStep.LoopSearched(LOOP_OF_46_S))

        assertNull(source.playLengthMs)
        assertTrue(source.awaitingRender)
        render.audio(untilSecond = 156)
        assertEquals(156 * RATE, source.readToEnd(from = 100 * RATE))
        source.close()
    }

    @Test
    fun `an answer that arrives while frames are being read counts them as read`() = runTest {
        // The read claims frames past the new length before the answer lands in the middle of it.
        val hooked = HookedFiles()
        val source = newSource(fileSystem = hooked)
        render.audio(untilSecond = 60)
        source.readTo(45 * RATE)
        hooked.beforeRead = { render.send(RenderStep.LoopSearched(LOOP_OF_46_S)) }

        assertEquals(4 * RATE.toInt(), source.readFrames(ShortArray(8 * RATE.toInt())))

        assertNull(hooked.beforeRead, "the answer must have arrived during the read")
        assertEquals(46_000L, saves.single().third)
        assertNull(source.playLengthMs, "49 s were handed out, so the play can't end at 46 s")
        render.audio(untilSecond = 156)
        assertEquals(156 * RATE, source.readToEnd(from = 49 * RATE))
        source.close()
    }

    // ---- no loop, and silence ----

    @Test
    fun `no loop seals the file at the default length however much was rendered`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 300)
        assertEquals(156 * RATE, source.cachedFrames)
        assertEquals(155.0, source.loudnessLufs)
        source.readTo(RATE)

        render.send(RenderStep.LoopSearched(LoopDetection.NoLoop))

        assertEquals(1, completed)
        assertEquals(DEFAULT_LENGTH_MS, source.playLengthMs)
        assertNull(saves.single().third)
        assertEquals(156 * RATE, source.readToEnd())
        source.close()
        assertSealed(frames = 156 * RATE, lengthMs = DEFAULT_LENGTH_MS)
    }

    @Test
    fun `a track that falls silent before the default length ends where its audio does`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 100)
        render.send(RenderStep.LoopSearched(LoopDetection.NoLoop))
        assertEquals(0, completed)
        render.send(finished(second = 99))

        assertEquals(1, completed)
        assertEquals(100 * RATE, source.readToEnd())
        assertTrue(source.isOver)
        assertNull(saves.single().third)
        source.close()
        assertSealed(frames = 100 * RATE, lengthMs = DEFAULT_LENGTH_MS)
    }

    @Test
    fun `a track that falls silent after the default length ends at the default`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 200)
        render.send(RenderStep.LoopSearched(LoopDetection.NoLoop))

        assertEquals(1, completed)
        assertEquals(156 * RATE, source.readToEnd())
        source.close()
        assertSealed(frames = 156 * RATE, lengthMs = DEFAULT_LENGTH_MS)
    }

    @Test
    fun `no loop by a newer detector gives a play its default length back`() = runTest {
        val source = newSource(track = track.copy(trackLengthMs = 97_000L, lengthSource = TrackLengthSource.DETECTED))
        assertEquals(97 * RATE, source.totalFrames)
        render.audio(untilSecond = 300)
        source.readTo(RATE)

        render.send(RenderStep.LoopSearched(LoopDetection.NoLoop))

        assertEquals(DEFAULT_LENGTH_MS, source.playLengthMs)
        assertEquals(156 * RATE, source.readToEnd())
        source.close()
        assertSealed(frames = 156 * RATE, lengthMs = DEFAULT_LENGTH_MS)
    }

    // ---- while the search runs ----

    @Test
    fun `a play that reaches its planned end is over while the search goes on`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 200)

        assertEquals(150 * RATE, source.totalFrames)
        assertEquals(156 * RATE, source.readToEnd())
        assertTrue(source.isOver)
        assertFalse(source.awaitingRender)
        assertEquals(156 * RATE, source.cachedFrames)
        assertNull(source.getLastError())
        assertEquals(0, completed)
        source.close()
    }

    @Test
    fun `closing before the answer saves nothing and leaves no file`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 200)

        source.close()

        assertEquals(emptyList(), saves)
        assertEquals(emptyList(), FileSystem.SYSTEM.list(cacheDir))
        assertTrue(render.closed)
    }

    // ---- failures ----

    @Test
    fun `a render that fails after the planned end counts as no loop`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 160)
        render.send(RenderStep.Failed("core exploded"))

        assertPlayedAsPlanned(source)
    }

    @Test
    fun `a render that throws after the planned end counts as no loop`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 160)
        render.crash("core exploded")

        assertPlayedAsPlanned(source)
    }

    private suspend fun assertPlayedAsPlanned(source: CachingPcmSource) {
        assertNull(source.getLastError())
        assertEquals(1, completed)
        assertNull(saves.single().third)
        assertEquals(156 * RATE, source.readToEnd())
        assertTrue(source.isOver)
        source.close()
        assertSealed(frames = 156 * RATE, lengthMs = DEFAULT_LENGTH_MS)
    }

    @Test
    fun `a failed search does not stretch a play whose planned audio is all there`() = runTest {
        val source = newSource(track = track.copy(trackLengthMs = 97_000L, lengthSource = TrackLengthSource.DETECTED))
        render.audio(untilSecond = 120)
        render.send(RenderStep.Failed("core exploded"))

        assertNull(source.playLengthMs)
        assertEquals(103 * RATE, source.readToEnd(), "97 s and its fade, not cut off at 120 s")
        source.close()
    }

    @Test
    fun `a render that fails before the planned end is an error as ever`() = runTest {
        val source = newSource()
        render.audio(untilSecond = 155)
        render.send(RenderStep.Failed("core exploded"))

        assertEquals("core exploded", source.getLastError())
        assertEquals(0, source.readFrames(ShortArray(8)))
        assertFalse(source.isOver)
        source.close()
        assertEquals(emptyList(), saves)
        assertEquals(emptyList(), FileSystem.SYSTEM.list(cacheDir))
    }

    @Test
    fun `a disk that fills up after the planned end loses only the search`() = runTest {
        val hooked = HookedFiles()
        val source = newSource(fileSystem = hooked)
        render.audio(untilSecond = 160)
        hooked.failWrites = true
        render.audio(untilSecond = 161)

        assertNull(source.getLastError())
        assertEquals(156 * RATE, source.readToEnd())
        assertTrue(source.isOver)
        source.close()
        assertEquals(emptyList(), saves, "nothing was learnt about the track")
        assertEquals(emptyList(), FileSystem.SYSTEM.list(cacheDir))
    }

    // ---- a file system that can't touch open files ----

    @Test
    fun `closing mid-search leaves no file on Windows`() = runTest {
        val windows = FakeFileSystem().apply { emulateWindows() }
        val source = newSource(fileSystem = windows)
        render.audio(untilSecond = 60)

        source.close()

        assertEquals(emptyList(), windows.list(cacheDir))
    }

    @Test
    fun `a file that can't replace one being played on Windows is dropped`() = runTest {
        val windows = FakeFileSystem().apply { emulateWindows() }
        PcmCacheFile.openForWrite(windows, cacheDir, key, RATE.toInt(), track.id, DEFAULT_LENGTH_MS).run {
            appendFrames(ShortArray(20), 10)
            complete(track.id, DEFAULT_LENGTH_MS, integratedLufs = -14.0, truePeakDbtp = -1.0)
            promote()
        }
        val playing = assertNotNull(PcmCacheFile.openForRead(windows, cacheDir, key))
        val source = newSource(fileSystem = windows)
        render.audio(untilSecond = 60)
        render.send(RenderStep.LoopSearched(LOOP_OF_46_S))

        source.close()

        assertEquals(listOf(cacheDir / key.filename()), windows.list(cacheDir))
        assertEquals(10, playing.readFrames(ShortArray(20), 0L))
        playing.close()
    }

    @Test
    fun `dropping a file twice leaves the next writer's file alone`() = runTest {
        fun open() = PcmCacheFile.openForWrite(FileSystem.SYSTEM, cacheDir, key, RATE.toInt(), track.id, 0L)
        val dropped = open()
        dropped.abort()
        val next = open()

        dropped.abort()

        assertTrue(FileSystem.SYSTEM.exists(next.tempPath))
        next.abort()
    }

    // ---- saving ----

    @Test
    fun `a save that is refused, throws or never returns does not touch playback`() = runTest {
        val stores = listOf(
            LoopSearchStore { _, _, _ -> false },
            LoopSearchStore { _, _, _ -> throw IOException("database is locked") },
            LoopSearchStore { _, _, _ -> CompletableDeferred<Boolean>().await() },
        )
        for (store in stores) {
            val render = ScriptedRender()
            val source = newSource(render = render, store = store)
            render.audio(untilSecond = 60)
            render.send(RenderStep.LoopSearched(LOOP_OF_46_S))

            assertEquals(46_000L, source.playLengthMs)
            assertEquals(52 * RATE, source.readToEnd())
            assertNull(source.getLastError())
            source.close()
            assertSealed(frames = 52 * RATE, lengthMs = 46_000L)
            FileSystem.SYSTEM.delete(cacheDir / key.filename())
        }
    }

    // ---- helpers ----

    private val track = parityTrack(DEFAULT_LENGTH_MS)
        .copy(fadeLengthMs = 6_000L, lengthSource = TrackLengthSource.DEFAULT, fileStamp = "10-20")

    private fun TestScope.newSource(
        render: CommittedRender = this@CachingPcmSourceLoopSearchTest.render,
        track: Track = this@CachingPcmSourceLoopSearchTest.track,
        fileSystem: FileSystem = FileSystem.SYSTEM,
        store: LoopSearchStore = LoopSearchStore { saved, version, ms -> saves.add(Triple(saved, version, ms)) },
    ) = CachingPcmSource(
        render = render,
        writer = PcmCacheFile.openForWrite(fileSystem, cacheDir, key, RATE.toInt(), track.id, track.trackLengthMs),
        fileSystem = fileSystem,
        track = track,
        key = key,
        hatchet = BluntHatchet(),
        onWriteComplete = { completed++ },
        dispatcher = UnconfinedTestDispatcher(testScheduler),
        loopSearchStore = store,
    )

    private var position = 0L

    /** Reads on until [frame], checking each frame's sample. */
    private suspend fun CachingPcmSource.readTo(frame: Long) {
        while (position < frame) {
            val read = readChecked(minOf(frame - position, READ_FRAMES))
            check(read > 0) { "nothing to read at $position" }
        }
    }

    /** Reads until nothing more comes and returns the position reached. */
    private suspend fun CachingPcmSource.readToEnd(from: Long = position): Long {
        position = from
        do {
            val read = readChecked(READ_FRAMES)
        } while (read > 0)
        return position.also { position = 0L }
    }

    private suspend fun CachingPcmSource.readChecked(frames: Long): Int {
        val buffer = ShortArray(frames.toInt() * 2)
        val read = readFrames(buffer)
        for (i in 0 until read) assertEquals(sampleAt(position + i), buffer[i * 2], "frame ${position + i}")
        position += read
        return read
    }

    private fun assertSealed(frames: Long, lengthMs: Long) {
        val path = cacheDir / key.filename()
        assertEquals(listOf(path), FileSystem.SYSTEM.list(cacheDir))
        assertEquals(
            PcmCacheFormat.HEADER_SIZE_BYTES + frames * PcmCacheFormat.BYTES_PER_FRAME,
            FileSystem.SYSTEM.metadata(path).size,
        )
        val header = assertNotNull(PcmCacheFile.readHeader(FileSystem.SYSTEM, path))
        assertEquals(frames, header.frameCount)
        assertEquals(lengthMs, header.trackLengthMs)
        assertEquals((frames / RATE - 1).toDouble(), header.integratedLufs)
        assertEquals((frames / RATE - 1).toDouble(), header.truePeakDbtp)
    }

    private fun finished(second: Int) = RenderStep.Finished(second.toDouble(), second.toDouble())

    /** A render that does what the test says, when it says so. */
    private class ScriptedRender : CommittedRender {
        private val steps = Channel<RenderStep>(Channel.UNLIMITED)
        private var second = 0
        var closed = false
            private set

        override val sampleRate = RATE.toInt()

        // The search's longer budget, which the play must not report as its own length.
        override val totalFrames = 305 * RATE

        /** Sends one-second chunks until [untilSecond] seconds are rendered. */
        fun audio(untilSecond: Int) {
            while (second < untilSecond) {
                val start = second * RATE
                val pcm = ShortArray(2 * RATE.toInt()) { sampleAt(start + it / 2) }
                send(RenderStep.Chunk(0L, pcm, RATE.toInt(), second.toDouble(), second.toDouble()))
                second++
            }
        }

        fun send(step: RenderStep) {
            check(steps.trySend(step).isSuccess)
        }

        fun crash(message: String) {
            val _ = steps.close(IllegalStateException(message))
        }

        override suspend fun next(): RenderStep = steps.receive()

        override fun getDiagnostics(): String? = null

        override suspend fun close() {
            closed = true
        }
    }

    /** The system's files, with a hook in the reader and a switch that fails the writer. */
    private class HookedFiles : ForwardingFileSystem(SYSTEM) {
        var beforeRead: (() -> Unit)? = null
        var failWrites = false

        override fun openReadOnly(file: Path): FileHandle = Hooked(super.openReadOnly(file), false)

        override fun openReadWrite(file: Path, mustCreate: Boolean, mustExist: Boolean): FileHandle =
            Hooked(super.openReadWrite(file, mustCreate, mustExist), true)

        private inner class Hooked(private val real: FileHandle, readWrite: Boolean) : FileHandle(readWrite) {
            override fun protectedRead(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int): Int {
                val hook = beforeRead
                beforeRead = null
                hook?.invoke()
                return real.read(fileOffset, array, arrayOffset, byteCount)
            }

            override fun protectedWrite(fileOffset: Long, array: ByteArray, arrayOffset: Int, byteCount: Int) {
                if (failWrites) throw IOException("No space left on device")
                real.write(fileOffset, array, arrayOffset, byteCount)
            }

            override fun protectedFlush() = real.flush()
            override fun protectedResize(size: Long) = real.resize(size)
            override fun protectedSize(): Long = real.size()
            override fun protectedClose() = real.close()
        }
    }

    private companion object {
        const val RATE = 1_000L
        const val READ_FRAMES = 700L

        /** 2 s of intro and a 4 s loop: 11 repeats reach 45 s. */
        val LOOP_OF_46_S = LoopDetection.Found(loopStartSec = 2.0, loopLengthSec = 4.0, confirmSec = 52.0)

        /** 2 s of intro and an 80 s loop, played twice. */
        val LOOP_OF_162_S = LoopDetection.Found(loopStartSec = 2.0, loopLengthSec = 80.0, confirmSec = 163.0)

        fun sampleAt(frame: Long): Short = (frame / RATE + 1).toShort()
    }
}
