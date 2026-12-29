package net.sigmabeta.chipbox.abrender

import java.io.File
import java.nio.file.Files
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.vgmstream.VgmstreamEmulator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Several vgmstream emulators at once, through the real host core. */
class VgmstreamInstancesTest {
    private lateinit var workDir: File
    private val factory = EmulatorFactory("vgmstream") { VgmstreamEmulator() }
    private val check = InstanceCheck(seconds = 2, rounds = 4)

    @Before
    fun setUp() {
        workDir = Files.createTempDirectory("vgmstream-instances-").toFile()
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `two ADX streams are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(adx(1), adx(2)))
    }

    @Test
    fun `two IMA streams are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(ima(1), ima(2)))
    }

    @Test
    fun `an ADX and an IMA stream are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(adx(1), ima(1)))
    }

    @Test
    fun `three emulators on three threads are independent`() {
        assertEquals(emptyList<String>(), check.checkTogether(listOf(adx(1), ima(1), ima(2))))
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
        val garbage = file("garbage.adx", ByteArray(1024) { it.toByte() })
        val emulator = newEmulator()

        emulator.loadTrackInternal(garbage.path)
        val error = emulator.getLastError()
        assertNotNull("a load error", error)
        assertEquals(DEFAULT_RATE, emulator.getSampleRateInternal())
        assertEquals(0, emulator.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals("rendering must not hide the load error", error, emulator.getLastError())

        emulator.loadTrackInternal(adx(1).path)
        assertNull(emulator.getLastError())
        assertPlays(emulator)
        emulator.teardownInternal()
    }

    @Test
    fun `tearing one emulator down leaves the other playing`() {
        val first = newEmulator().apply { loadTrackInternal(adx(1).path) }
        val second = newEmulator().apply { loadTrackInternal(ima(1).path) }
        assertEquals(SyntheticStreams.ADX_RATE, first.getSampleRateInternal())
        assertPlays(first)
        assertPlays(second)

        first.teardownInternal()

        assertEquals(0, first.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals(DEFAULT_RATE, first.getSampleRateInternal())
        assertEquals(SyntheticStreams.IMA_RATE, second.getSampleRateInternal())
        assertPlays(second)
        second.teardownInternal()
    }

    private fun assertPlays(emulator: Emulator) {
        val buffer = ShortArray(FRAMES * 2)
        assertEquals(FRAMES, emulator.generateBufferInternal(buffer, FRAMES))
        assertTrue("expected audio", buffer.any { it != 0.toShort() })
    }

    private fun newEmulator() = VgmstreamEmulator().apply { loadNativeLib() }

    private fun adx(seed: Int) = song("$seed.adx", SyntheticStreams.adx(seed))

    private fun ima(seed: Int) = song("$seed.lwav", SyntheticStreams.ima(seed))

    private fun song(name: String, bytes: ByteArray) =
        InstanceSong(factory, file(name, bytes).path, trackNumber = 0, name = name)

    private fun file(name: String, bytes: ByteArray) = File(workDir, name).apply { writeBytes(bytes) }

    private companion object {
        const val FRAMES = 4096
        const val DEFAULT_RATE = 44_100
    }
}
