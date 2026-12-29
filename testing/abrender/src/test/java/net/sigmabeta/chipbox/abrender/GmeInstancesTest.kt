package net.sigmabeta.chipbox.abrender

import java.io.File
import java.nio.file.Files
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.gme.GmeEmulator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Several GME emulators at once, through the real host core. */
class GmeInstancesTest {
    private lateinit var workDir: File
    private val factory = EmulatorFactory("gme") { GmeEmulator() }
    private val check = InstanceCheck(seconds = 2, rounds = 4)

    @Before
    fun setUp() {
        workDir = Files.createTempDirectory("gme-instances-").toFile()
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `two NSFs are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(slowNsf(), fastNsf()))
    }

    @Test
    fun `an NSF and an SPC are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(slowNsf(), spc()))
    }

    @Test
    fun `three emulators on three threads are independent`() {
        assertEquals(emptyList<String>(), check.checkTogether(listOf(slowNsf(), fastNsf(), spc())))
    }

    @Test
    fun `an emulator without a track answers safely`() {
        val emulator = newEmulator()

        assertEquals(DEFAULT_RATE, emulator.getSampleRateInternal())
        assertNull(emulator.getLastError())
        assertEquals(0, emulator.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        emulator.teardownInternal()
    }

    @Test
    fun `a rejected file keeps its error and the default rate, and the emulator loads again`() {
        val garbage = file("garbage.spc", ByteArray(1024) { it.toByte() })
        val emulator = newEmulator()

        emulator.loadTrackInternal(garbage.path)
        val error = emulator.getLastError()
        assertNotNull("a load error", error)
        assertEquals(DEFAULT_RATE, emulator.getSampleRateInternal())
        assertEquals(0, emulator.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals("rendering must not hide the load error", error, emulator.getLastError())

        emulator.loadTrackInternal(spc().path)
        assertNull(emulator.getLastError())
        assertEquals(SPC_RATE, emulator.getSampleRateInternal())
        assertPlays(emulator)
        emulator.teardownInternal()
    }

    @Test
    fun `tearing one emulator down leaves the other playing`() {
        val first = newEmulator().apply { loadTrackInternal(slowNsf().path) }
        val second = newEmulator().apply { loadTrackInternal(spc().path) }
        assertPlays(first)
        assertPlays(second)

        first.teardownInternal()

        assertEquals(0, first.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals(DEFAULT_RATE, first.getSampleRateInternal())
        assertEquals(SPC_RATE, second.getSampleRateInternal())
        assertPlays(second)
        second.teardownInternal()
    }

    private fun assertPlays(emulator: Emulator) {
        val buffer = ShortArray(FRAMES * 2)
        assertEquals(FRAMES, emulator.generateBufferInternal(buffer, FRAMES))
        assertTrue("expected audio", buffer.any { it != 0.toShort() })
    }

    private fun newEmulator() = GmeEmulator().apply { loadNativeLib() }

    private fun slowNsf() = song("slow.nsf", SyntheticGmeSongs.nsf(step = 1))

    private fun fastNsf() = song("fast.nsf", SyntheticGmeSongs.nsf(step = 7))

    private fun spc() = song("square.spc", SyntheticGmeSongs.spc())

    private fun song(name: String, bytes: ByteArray) =
        InstanceSong(factory, file(name, bytes).path, trackNumber = 0, name = name)

    private fun file(name: String, bytes: ByteArray) = File(workDir, name).apply { writeBytes(bytes) }

    private companion object {
        const val FRAMES = 4096
        const val DEFAULT_RATE = 44_100
        const val SPC_RATE = 32_000
    }
}
