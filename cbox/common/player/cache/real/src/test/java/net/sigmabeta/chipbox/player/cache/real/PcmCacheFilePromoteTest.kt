package net.sigmabeta.chipbox.player.cache.real

import java.io.File
import java.nio.file.Files
import net.sigmabeta.chipbox.player.cache.PcmCacheFormat
import net.sigmabeta.chipbox.player.cache.fake.parityKey
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** [PcmCacheFile.Writer.promote] on every file system the cache runs on. */
internal class PcmCacheFilePromoteTest {

    private lateinit var workDir: File
    private lateinit var caches: List<Pair<FileSystem, Path>>
    private val key = parityKey()

    @BeforeTest
    fun setUp() {
        workDir = Files.createTempDirectory("pcm-promote-").toFile()
        val cache = "/cache".toPath()
        caches = listOf(
            FileSystem.SYSTEM to workDir.toOkioPath(),
            MemoryFileSystem { 0L } to cache,
            FakeFileSystem() to cache,
            PathRoutingFileSystem(cache, inside = MemoryFileSystem { 0L }, outside = FakeFileSystem()) to cache,
        )
    }

    @AfterTest
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `frames past the sealed end are cut off`() = onEachCache { fileSystem, cacheDir ->
        write(fileSystem, cacheDir, frames = 100_000, sealedFrames = 60_001, lengthMs = 1_000L)

        assertEquals(bytes(60_001), fileSystem.metadata(cacheDir / key.filename()).size)
        val reader = assertNotNull(PcmCacheFile.openForRead(fileSystem, cacheDir, key))
        assertEquals(60_001L, reader.totalFrames)
        val last = ShortArray(4)
        assertEquals(1, reader.readFrames(last, atFramePosition = 60_000L))
        assertEquals(7.toShort(), last[0])
        reader.close()
    }

    @Test
    fun `a finished file of another length is replaced and one of the same length is kept`() =
        onEachCache { fileSystem, cacheDir ->
            write(fileSystem, cacheDir, frames = 10, lengthMs = 1_000L)

            write(fileSystem, cacheDir, frames = 20, lengthMs = 1_000L)
            assertEquals(bytes(10), fileSystem.metadata(cacheDir / key.filename()).size)
            assertEquals(1, fileSystem.list(cacheDir).size)

            write(fileSystem, cacheDir, frames = 30, lengthMs = 2_000L)
            assertEquals(bytes(30), fileSystem.metadata(cacheDir / key.filename()).size)
            assertEquals(1, fileSystem.list(cacheDir).size)
        }

    @Test
    fun `an entry of another length is a miss only when a length is asked for`() = onEachCache { fileSystem, cacheDir ->
        write(fileSystem, cacheDir, frames = 10, lengthMs = 1_000L)

        assertNull(PcmCacheFile.openForRead(fileSystem, cacheDir, key, trackLengthMs = 2_000L))
        assertNotNull(PcmCacheFile.openForRead(fileSystem, cacheDir, key, trackLengthMs = 1_000L)).close()
        assertNotNull(PcmCacheFile.openForRead(fileSystem, cacheDir, key)).close()
    }

    private fun onEachCache(test: (FileSystem, Path) -> Unit) =
        caches.forEach { (fileSystem, dir) -> test(fileSystem, dir) }

    private fun write(fileSystem: FileSystem, dir: Path, frames: Int, lengthMs: Long, sealedFrames: Int = frames) {
        val writer = PcmCacheFile.openForWrite(fileSystem, dir, key, 1_000, trackId = 1L, trackLengthMs = 0L)
        writer.appendFrames(ShortArray(frames * 2) { 7 }, frames)
        writer.complete(1L, lengthMs, integratedLufs = -14.0, truePeakDbtp = -1.0, frameCount = sealedFrames.toLong())
        writer.promote()
    }

    private fun bytes(frames: Int): Long =
        PcmCacheFormat.HEADER_SIZE_BYTES + frames.toLong() * PcmCacheFormat.BYTES_PER_FRAME
}
