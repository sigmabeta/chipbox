package net.sigmabeta.chipbox.abrender

import java.io.File
import java.nio.file.Files
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.vgm.VgmEmulator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Several VGM emulators at once, through the real host core. */
class VgmInstancesTest {
    private lateinit var workDir: File
    private val factory = EmulatorFactory("vgm") { VgmEmulator() }
    private val check = InstanceCheck(seconds = 2, rounds = 4)

    @Before
    fun setUp() {
        workDir = Files.createTempDirectory("vgm-instances-").toFile()
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `two YM3812 songs are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(opl2(1), opl2(7)))
    }

    @Test
    fun `two NES songs are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(nes(1), nes(7)))
    }

    @Test
    fun `two SCSP songs are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(scsp(1), scsp(7)))
    }

    @Test
    fun `two YM2610 songs are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(ym2610(1), ym2610(7)))
    }

    @Test
    fun `three emulators on three threads are independent`() {
        assertEquals(emptyList<String>(), check.checkTogether(listOf(opl2(1), nes(1), scsp(1))))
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
    fun `a rejected file keeps its error, and the emulator loads again`() {
        val garbage = file("garbage.vgm", ByteArray(1024) { it.toByte() })
        val emulator = newEmulator()

        emulator.loadTrackInternal(garbage.path)
        val error = emulator.getLastError()
        assertNotNull("a load error", error)
        assertEquals(DEFAULT_RATE, emulator.getSampleRateInternal())
        assertEquals(0, emulator.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals("rendering must not hide the load error", error, emulator.getLastError())

        emulator.loadTrackInternal(opl2(1).path)
        assertNull(emulator.getLastError())
        assertPlays(emulator)
        emulator.teardownInternal()
    }

    @Test
    fun `tearing one emulator down leaves the other playing`() {
        val first = newEmulator().apply { loadTrackInternal(opl2(1).path) }
        val second = newEmulator().apply { loadTrackInternal(nes(1).path) }
        assertPlays(first)
        assertPlays(second)

        first.teardownInternal()

        assertEquals(0, first.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals(DEFAULT_RATE, first.getSampleRateInternal())
        assertPlays(second)
        second.teardownInternal()
    }

    private fun assertPlays(emulator: Emulator) {
        val buffer = ShortArray(FRAMES * 2)
        assertEquals(FRAMES, emulator.generateBufferInternal(buffer, FRAMES))
        assertTrue("expected audio", buffer.any { it != 0.toShort() })
    }

    private fun newEmulator() = VgmEmulator().apply { loadNativeLib() }

    private fun opl2(step: Int) = song("opl2-$step.vgm", SyntheticVgmSongs.opl2(step))

    private fun nes(step: Int) = song("nes-$step.vgm", SyntheticVgmSongs.nes(step))

    private fun scsp(step: Int) = song("scsp-$step.vgm", SyntheticVgmSongs.scsp(step))

    private fun ym2610(step: Int) = song("ym2610-$step.vgm", SyntheticVgmSongs.ym2610(step))

    private fun song(name: String, bytes: ByteArray) =
        InstanceSong(factory, file(name, bytes).path, trackNumber = 0, name = name)

    private fun file(name: String, bytes: ByteArray) = File(workDir, name).apply { writeBytes(bytes) }

    private companion object {
        const val FRAMES = 4096
        const val DEFAULT_RATE = 44_100
    }
}
