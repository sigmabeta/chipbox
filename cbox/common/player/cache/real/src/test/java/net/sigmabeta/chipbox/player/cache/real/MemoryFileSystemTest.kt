package net.sigmabeta.chipbox.player.cache.real

import net.sigmabeta.chipbox.player.cache.PcmCacheKey
import okio.FileNotFoundException
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import okio.buffer
import okio.fakefilesystem.FakeFileSystem
import okio.use
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [MemoryFileSystem] holds the web app's PCM cache, behind [PathRoutingFileSystem]. These pin the
 * file semantics the cache relies on (reads while writing, moving and deleting open files, sparse
 * writes, shrinking) and that a cache file written through it is byte-for-byte the file
 * `FakeFileSystem`, which held the cache before, produces.
 */
class MemoryFileSystemTest {

    private var now = 1_000L
    private val fileSystem = MemoryFileSystem { now }
    private val dir = "/cache".toPath()

    private fun bytes(count: Int, seed: Int = 1): ByteArray = Random(seed).nextBytes(count)

    private fun FileSystem.readAll(path: okio.Path): ByteArray = read(path) { readByteArray() }

    @Test
    fun `appends across block boundaries read back exactly`() {
        fileSystem.createDirectories(dir)
        val file = dir / "a.bin"
        val expected = okio.Buffer()
        fileSystem.openReadWrite(file).use { handle ->
            var offset = 0L
            // Odd sizes so writes straddle the 64 KiB block edges.
            for ((i, size) in listOf(1, 65_535, 2, 70_000, 131_072, 3).withIndex()) {
                val chunk = bytes(size, seed = i)
                handle.write(offset, chunk, 0, size)
                expected.write(chunk)
                offset += size
            }
        }
        assertContentEquals(expected.readByteArray(), fileSystem.readAll(file))
        assertEquals(266_613L, fileSystem.metadataOrNull(file)?.size)
    }

    @Test
    fun `a reader sees what a writer appends while both are open`() {
        fileSystem.createDirectories(dir)
        val file = dir / "a.bin"
        val writer = fileSystem.openReadWrite(file)
        val reader = fileSystem.openReadOnly(file)
        val first = bytes(100_000)
        writer.write(0, first, 0, first.size)
        val read = ByteArray(100_000)
        assertEquals(100_000, reader.read(0, read, 0, read.size))
        assertContentEquals(first, read)
        // Past the end: -1, as on a disk.
        assertEquals(-1, reader.read(100_000, read, 0, 10))
        writer.close()
        reader.close()
    }

    @Test
    fun `a write past the end leaves zeros in the gap, also after a shrink`() {
        fileSystem.createDirectories(dir)
        val file = dir / "a.bin"
        fileSystem.openReadWrite(file).use { handle ->
            handle.write(0, ByteArray(70_000) { 7 }, 0, 70_000)
            handle.resize(10)
            handle.write(80_000, byteArrayOf(1), 0, 1)
        }
        val all = fileSystem.readAll(file)
        assertEquals(80_001, all.size)
        assertTrue(all.copyOfRange(0, 10).all { it == 7.toByte() })
        assertTrue(all.copyOfRange(10, 80_000).all { it == 0.toByte() })
        assertEquals(1.toByte(), all[80_000])
    }

    @Test
    fun `moving and deleting an open file keeps its handle working`() {
        fileSystem.createDirectories(dir)
        val tmp = dir / "a.pcm.tmp"
        val final = dir / "a.pcm"
        val handle = fileSystem.openReadWrite(tmp)
        handle.write(0, byteArrayOf(1, 2, 3), 0, 3)
        fileSystem.atomicMove(tmp, final)
        assertNull(fileSystem.metadataOrNull(tmp))
        handle.write(3, byteArrayOf(4), 0, 1)
        assertContentEquals(byteArrayOf(1, 2, 3, 4), fileSystem.readAll(final))
        fileSystem.delete(final)
        val read = ByteArray(4)
        assertEquals(4, handle.read(0, read, 0, 4))
        handle.close()
        assertFalse(fileSystem.exists(final))
    }

    @Test
    fun `atomicMove replaces an existing file`() {
        fileSystem.createDirectories(dir)
        fileSystem.write(dir / "old") { writeUtf8("old") }
        fileSystem.write(dir / "new") { writeUtf8("new") }
        fileSystem.atomicMove(dir / "new", dir / "old")
        assertEquals("new", fileSystem.read(dir / "old") { readUtf8() })
        assertEquals(listOf(dir / "old"), fileSystem.list(dir))
    }

    @Test
    fun `directories list, refuse a non-empty delete and delete recursively`() {
        fileSystem.createDirectories(dir / "sub")
        fileSystem.write(dir / "b") { writeUtf8("b") }
        fileSystem.write(dir / "sub" / "c") { writeUtf8("c") }
        assertEquals(listOf(dir / "b", dir / "sub"), fileSystem.list(dir))
        assertFailsWith<IOException> { fileSystem.delete(dir) }
        fileSystem.deleteRecursively(dir)
        assertNull(fileSystem.metadataOrNull(dir))
        assertNull(fileSystem.listOrNull(dir))
    }

    @Test
    fun `missing parents and missing files fail like a disk`() {
        assertFailsWith<FileNotFoundException> { fileSystem.openReadWrite("/nope/a".toPath()) }
        assertFailsWith<FileNotFoundException> { fileSystem.openReadOnly("/a".toPath()) }
        assertFailsWith<FileNotFoundException> { fileSystem.delete("/a".toPath(), mustExist = true) }
        fileSystem.delete("/a".toPath(), mustExist = false)
        fileSystem.write("/a".toPath()) { writeUtf8("x") }
        assertFailsWith<IOException> { fileSystem.openReadWrite("/a".toPath(), mustCreate = true) }
    }

    @Test
    fun `sink truncates, appendingSink appends`() {
        fileSystem.write("/a".toPath()) { writeUtf8("hello world") }
        fileSystem.write("/a".toPath()) { writeUtf8("hi") }
        assertEquals("hi", fileSystem.read("/a".toPath()) { readUtf8() })
        fileSystem.appendingSink("/a".toPath()).buffer().use { it.writeUtf8("!") }
        assertEquals("hi!", fileSystem.read("/a".toPath()) { readUtf8() })
    }

    @Test
    fun `writes update the modification time`() {
        fileSystem.createDirectories(dir)
        val file = dir / "a"
        fileSystem.openReadWrite(file).use { handle ->
            now = 2_000L
            handle.write(0, byteArrayOf(1), 0, 1)
        }
        val metadata = assertNotNull(fileSystem.metadataOrNull(file))
        assertEquals(1_000L, metadata.createdAtMillis)
        assertEquals(2_000L, metadata.lastModifiedAtMillis)
    }

    @Test
    fun `a cache file written through the router matches one written to FakeFileSystem`() {
        val fake = FakeFileSystem().apply {
            allowReadsWhileWriting = true
            allowMovingOpenFiles = true
            allowDeletingOpenFiles = true
        }
        val routed = PathRoutingFileSystem(
            "/chipbox/pcm-cache".toPath(),
            inside = fileSystem,
            outside = FakeFileSystem(),
        )
        val cacheDir = "/chipbox/pcm-cache".toPath()
        val key = PcmCacheKey(sourceHash = "0123456789abcdef", trackNumber = 2, renderVersion = 1)
        val written = listOf(fake, routed).map { target ->
            val writer = PcmCacheFile.openForWrite(
                target,
                cacheDir,
                key,
                sampleRate = 44_100,
                trackId = 9L,
                trackLengthMs = 0L,
            )
            val random = Random(42)
            repeat(40) { i ->
                val frames = 1 + random.nextInt(20_000)
                val pcm = ShortArray(frames * 2) { (random.nextInt() + i).toShort() }
                writer.appendFrames(pcm, frames)
            }
            writer.complete(trackId = 9L, trackLengthMs = 1_000L, integratedLufs = -14.5, truePeakDbtp = -1.25)
            writer.promote()
            assertNotNull(PcmCacheFile.openForRead(target, cacheDir, key)).close()
            target.readAll(cacheDir / key.filename())
        }
        assertContentEquals(written[0], written[1])
        // The cache's file went to the memory file system, not the router's other side.
        assertTrue(fileSystem.exists(cacheDir / key.filename()))
    }

    @Test
    fun `the router keeps everything outside its root where it was`() {
        val outside = FakeFileSystem()
        val routed = PathRoutingFileSystem("/chipbox/pcm-cache".toPath(), inside = fileSystem, outside = outside)
        routed.createDirectories("/chipbox/staging".toPath())
        routed.write("/chipbox/staging/a".toPath()) { writeUtf8("staged") }
        routed.write("/chipbox/pcm-cache/b".toPath()) { writeUtf8("cached") }
        assertEquals("staged", outside.read("/chipbox/staging/a".toPath()) { readUtf8() })
        assertFalse(outside.exists("/chipbox/pcm-cache/b".toPath()))
        assertEquals("cached", fileSystem.read("/chipbox/pcm-cache/b".toPath()) { readUtf8() })
        assertEquals(
            listOf("/chipbox/pcm-cache".toPath(), "/chipbox/staging".toPath()),
            routed.list("/chipbox".toPath()),
        )
        assertFailsWith<IOException> {
            routed.atomicMove("/chipbox/staging/a".toPath(), "/chipbox/pcm-cache/a".toPath())
        }
    }
}
