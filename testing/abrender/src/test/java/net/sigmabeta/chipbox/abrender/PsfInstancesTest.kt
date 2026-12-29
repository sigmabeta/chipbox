package net.sigmabeta.chipbox.abrender

import java.io.File
import java.nio.file.Files
import net.sigmabeta.chipbox.abrender.SyntheticPsfSongs.Tick
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.psf.PsfEmulator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Several PSF emulators at once, through the real host core. */
class PsfInstancesTest {
    private lateinit var workDir: File
    private val factory = EmulatorFactory("psf") { PsfEmulator() }
    private val check = InstanceCheck(seconds = 2, rounds = 4)

    @Before
    fun setUp() {
        workDir = Files.createTempDirectory("psf-instances-").toFile()
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `two PSF1s are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(timerPsf1(), vblankPsf1()))
    }

    @Test
    fun `two PSF2s are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(slowPsf2(), fastPsf2()))
    }

    @Test
    fun `a PSF1 and a PSF2 are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(timerPsf1(), slowPsf2()))
    }

    @Test
    fun `four emulators on four threads are independent`() {
        val songs = listOf(timerPsf1(), vblankPsf1(), slowPsf2(), fastPsf2())

        assertEquals(emptyList<String>(), check.checkTogether(songs))
    }

    @Test
    fun `an emulator without a track answers safely`() {
        val emulator = newEmulator()

        assertEquals(PSF1_RATE, emulator.getSampleRateInternal())
        assertNull(emulator.getLastError())
        assertNull(emulator.getDiagnostics())
        assertEquals(0, emulator.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        emulator.teardownInternal()
    }

    @Test
    fun `a rejected file keeps its error and the default rate, and the emulator loads again`() {
        val garbage = file("garbage.psf2", ByteArray(1024) { it.toByte() })
        val emulator = newEmulator()

        emulator.loadTrackInternal(garbage.path)
        val error = emulator.getLastError()
        assertNotNull("a load error", error)
        assertEquals(PSF1_RATE, emulator.getSampleRateInternal())
        assertEquals(0, emulator.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals("rendering must not hide the load error", error, emulator.getLastError())

        emulator.loadTrackInternal(slowPsf2().path)
        assertNull(emulator.getLastError())
        assertEquals(PSF2_RATE, emulator.getSampleRateInternal())
        assertPlays(emulator)
        emulator.teardownInternal()
    }

    @Test
    fun `tearing one emulator down leaves the other playing`() {
        val first = newEmulator().apply { loadTrackInternal(timerPsf1().path) }
        val second = newEmulator().apply { loadTrackInternal(slowPsf2().path) }
        assertPlays(first)
        assertPlays(second)

        first.teardownInternal()

        assertEquals(0, first.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals(PSF1_RATE, first.getSampleRateInternal())
        assertEquals(PSF2_RATE, second.getSampleRateInternal())
        assertPlays(second)
        second.teardownInternal()
    }

    private fun assertPlays(emulator: Emulator) {
        val buffer = ShortArray(FRAMES * 2)
        assertEquals(FRAMES, emulator.generateBufferInternal(buffer, FRAMES))
        assertTrue("expected audio", buffer.any { it != 0.toShort() })
    }

    private fun newEmulator() = PsfEmulator().apply { loadNativeLib() }

    private fun timerPsf1() = song("timer.psf", SyntheticPsfSongs.psf1(Tick.TIMER, step = 0x35))

    private fun vblankPsf1() = song("vblank.psf", SyntheticPsfSongs.psf1(Tick.VBLANK, step = 0x71))

    private fun slowPsf2() = song("slow.psf2", SyntheticPsfSongs.psf2(delayMicros = 9000, step = 0x2B))

    private fun fastPsf2() = song("fast.psf2", SyntheticPsfSongs.psf2(delayMicros = 2500, step = 0x67))

    private fun song(name: String, bytes: ByteArray) =
        InstanceSong(factory, file(name, bytes).path, trackNumber = 0, name = name)

    private fun file(name: String, bytes: ByteArray) = File(workDir, name).apply { writeBytes(bytes) }

    private companion object {
        const val FRAMES = 4096
        const val PSF1_RATE = 44_100
        const val PSF2_RATE = 48_000
    }
}
