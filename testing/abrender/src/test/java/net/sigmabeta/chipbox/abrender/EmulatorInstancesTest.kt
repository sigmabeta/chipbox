package net.sigmabeta.chipbox.abrender

import java.io.File
import java.nio.file.Files
import net.sigmabeta.chipbox.player.emulators.Emulator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A song built in memory, the name of its file and the rate it plays at. */
class SyntheticSong(val name: String, val rate: Int, val bytes: ByteArray)

/**
 * What the emulators of every core must do, through the real host core: answer without a track, survive
 * a file they reject, and leave each other alone when one is torn down.
 *
 * [ended] and [playing] are two different songs. A file named [garbageName] with no song in it must be
 * rejected.
 */
abstract class EmulatorInstancesTest(
    private val ended: SyntheticSong,
    private val playing: SyntheticSong,
    private val garbageName: String,
    private val defaultRate: Int = DEFAULT_RATE,
    private val create: () -> Emulator,
) {
    private lateinit var workDir: File
    private val factory = EmulatorFactory("core", create)

    @Before
    fun createWorkDir() {
        workDir = Files.createTempDirectory("instances-").toFile()
    }

    @After
    fun deleteWorkDir() {
        workDir.deleteRecursively()
    }

    @Test
    fun `an emulator without a track answers safely`() {
        val emulator = newEmulator()

        assertEquals(defaultRate, emulator.getSampleRateInternal())
        assertNull(emulator.getLastError())
        assertNull(emulator.getDiagnostics())
        assertRendersNothing(emulator)
        emulator.teardownInternal()
    }

    @Test
    fun `a rejected file keeps its error and the default rate, and the emulator loads again`() {
        val garbage = file(garbageName).apply { writeBytes(ByteArray(1024) { it.toByte() }) }
        val emulator = newEmulator()

        for (next in listOf(ended, playing)) {
            emulator.loadTrackInternal(garbage.path)
            val error = emulator.getLastError()
            assertNotNull("a load error", error)
            assertEquals(defaultRate, emulator.getSampleRateInternal())
            assertRendersNothing(emulator)
            assertEquals("rendering must not hide the load error", error, emulator.getLastError())

            emulator.loadTrackInternal(song(next).path)
            assertNull(emulator.getLastError())
            assertEquals(next.rate, emulator.getSampleRateInternal())
            assertPlays(emulator)
        }
        emulator.teardownInternal()
    }

    @Test
    fun `tearing one emulator down leaves the other playing`() {
        val first = newEmulator().apply { loadTrackInternal(song(ended).path) }
        val second = newEmulator().apply { loadTrackInternal(song(playing).path) }
        assertEquals(ended.rate, first.getSampleRateInternal())
        assertPlays(first)
        assertPlays(second)

        first.teardownInternal()

        assertRendersNothing(first)
        assertEquals(defaultRate, first.getSampleRateInternal())
        assertEquals(playing.rate, second.getSampleRateInternal())
        assertPlays(second)
        second.teardownInternal()
    }

    protected fun assertPlays(emulator: Emulator) {
        val buffer = ShortArray(FRAMES * 2)
        assertEquals(FRAMES, emulator.generateBufferInternal(buffer, FRAMES))
        assertTrue("expected audio", buffer.any { it != 0.toShort() })
    }

    protected fun assertRendersNothing(emulator: Emulator) =
        assertEquals(0, emulator.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))

    protected fun newEmulator() = create().apply { loadNativeLib() }

    protected fun song(song: SyntheticSong) = song(song.name, song.bytes)

    protected fun song(name: String, bytes: ByteArray): InstanceSong {
        val path = file(name).apply { writeBytes(bytes) }.path
        return InstanceSong(factory, path, trackNumber = 0, name = name)
    }

    protected fun file(name: String) = File(workDir, name)

    protected companion object {
        const val DEFAULT_RATE = 44_100
        const val FRAMES = 4096
    }
}
