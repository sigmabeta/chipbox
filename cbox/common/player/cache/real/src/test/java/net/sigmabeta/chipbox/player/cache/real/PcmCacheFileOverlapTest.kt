package net.sigmabeta.chipbox.player.cache.real

import java.io.File
import java.nio.file.Files
import net.sigmabeta.chipbox.player.cache.PcmCacheKey
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** Two writers rendering one cache key at once must not share or damage each other's temp file. */
internal class PcmCacheFileOverlapTest {

    private val fileSystem = FileSystem.SYSTEM
    private lateinit var workDir: File
    private lateinit var cacheDir: Path

    private val key = PcmCacheKey(sourceHash = "abc123def4567890", trackNumber = 3, renderVersion = 1)

    // The short writer seals 4 of the 12 frames it wrote; the long writer seals all 8.
    private val shortFrames = ShortArray(12 * 2) { (it + 1).toShort() }
    private val longFrames = ShortArray(8 * 2) { 7.toShort() }

    @BeforeTest
    fun setUp() {
        workDir = Files.createTempDirectory("pcm-overlap-").toFile()
        cacheDir = workDir.absolutePath.toPath()
    }

    @AfterTest
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `overlapping writers closed in either order leave one complete file and no temp`() {
        val orders = listOf(
            "short then long" to listOf(true, false),
            "long then short" to listOf(false, true),
        )
        for ((name, order) in orders) {
            val dir = cacheDir / name.replace(' ', '_')
            val short = open(dir, lengthMs = 1_000L)
            val long = open(dir, lengthMs = 2_000L)
            short.apply {
                appendFrames(shortFrames, framesToWrite = 12)
                complete(1L, 1_000L, integratedLufs = -14.0, truePeakDbtp = -1.0, frameCount = 4L)
            }
            long.apply {
                appendFrames(longFrames, framesToWrite = 8)
                complete(1L, 2_000L, integratedLufs = -14.0, truePeakDbtp = -1.0, frameCount = 8L)
            }

            val writers = if (order[0]) listOf(short, long) else listOf(long, short)
            writers.forEach { it.promote() }

            val files = fileSystem.list(dir)
            assertEquals(1, files.size, "$name: no temp file may be left, got $files")
            assertEquals(key.filename(), files.single().name, name)

            val reader = assertNotNull(PcmCacheFile.openForRead(fileSystem, dir, key), name)
            try {
                val totalFrames = reader.totalFrames
                val expected = when (totalFrames) {
                    4L -> shortFrames.copyOf(4 * 2)
                    8L -> longFrames
                    else -> error("$name: unexpected frame count $totalFrames")
                }
                val out = ShortArray((totalFrames * 2).toInt())
                val read = reader.readFrames(out, atFramePosition = 0L)
                assertEquals(totalFrames.toInt(), read, "$name: the whole sealed body must be readable")
                assertContentEquals(expected, out, name)
            } finally {
                reader.close()
            }
        }
    }

    private fun open(dir: Path, lengthMs: Long): PcmCacheFile.Writer {
        fileSystem.createDirectories(dir)
        return PcmCacheFile.openForWrite(
            fileSystem,
            dir,
            key,
            sampleRate = 44_100,
            trackId = 1L,
            trackLengthMs = lengthMs,
        )
    }
}
