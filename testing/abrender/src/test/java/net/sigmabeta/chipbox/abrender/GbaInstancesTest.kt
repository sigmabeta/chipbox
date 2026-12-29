package net.sigmabeta.chipbox.abrender

import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.gba.GbaEmulator
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Several GBA emulators at once, through the real host core. */
class GbaInstancesTest {
    private lateinit var workDir: File
    private val factory = EmulatorFactory("gba") { GbaEmulator() }
    private val check = InstanceCheck(seconds = 2, rounds = 4)

    @Before
    fun setUp() {
        workDir = Files.createTempDirectory("gba-instances-").toFile()
    }

    @After
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `two GSFs are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(square(1), square(7)))
    }

    @Test
    fun `three emulators on three threads are independent`() {
        assertEquals(emptyList<String>(), check.checkTogether(listOf(square(1), square(3), square(7))))
    }

    /**
     * The derailed GSF is loaded again and again until the silent one has rendered whole buffers during
     * a single load, so the two are sure to have run at once.
     */
    @Test
    fun `a derailed GSF fails alone`() {
        val silent = newEmulator().apply { loadTrackInternal(silent().path) }
        assertNull(silent.getLastError())
        val derailed = newEmulator()
        val path = derailed().path
        val rendered = AtomicInteger()
        val errors = mutableListOf<String?>()
        var renderedInOneLoad = 0
        val derailing = thread {
            while (renderedInOneLoad < OVERLAP_BUFFERS && errors.size < MAX_DERAILED_LOADS) {
                val before = rendered.get()
                derailed.loadTrackInternal(path)
                renderedInOneLoad = rendered.get() - before
                errors += derailed.getLastError()
            }
            derailed.teardownInternal()
        }

        val buffer = ShortArray(FRAMES * 2)
        while (derailing.isAlive) {
            assertEquals(FRAMES, silent.generateBufferInternal(buffer, FRAMES))
            assertNull(silent.getLastError())
            rendered.incrementAndGet()
        }
        derailing.join()
        silent.teardownInternal()

        assertTrue("$renderedInOneLoad buffers during a load", renderedInOneLoad >= OVERLAP_BUFFERS)
        assertTrue("$errors", errors.all { it.orEmpty().contains("illegal opcode") })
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
        val garbage = file("garbage.gsf", ByteArray(1024) { it.toByte() })
        val emulator = newEmulator()

        emulator.loadTrackInternal(garbage.path)
        val error = emulator.getLastError()
        assertNotNull("a load error", error)
        assertEquals(DEFAULT_RATE, emulator.getSampleRateInternal())
        assertEquals(0, emulator.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
        assertEquals("rendering must not hide the load error", error, emulator.getLastError())

        emulator.loadTrackInternal(square(1).path)
        assertNull(emulator.getLastError())
        assertPlays(emulator)
        emulator.teardownInternal()
    }

    @Test
    fun `tearing one emulator down leaves the other playing`() {
        val first = newEmulator().apply { loadTrackInternal(square(1).path) }
        val second = newEmulator().apply { loadTrackInternal(square(7).path) }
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

    private fun newEmulator() = GbaEmulator().apply { loadNativeLib() }

    private fun square(step: Int) = song("square-$step.gsf", SyntheticGsfs.square(step))

    private fun silent() = song("silent.gsf", SyntheticGsfs.silent())

    private fun derailed() = song("derailed.gsf", SyntheticGsfs.derailed())

    private fun song(name: String, bytes: ByteArray) =
        InstanceSong(factory, file(name, bytes).path, trackNumber = 0, name = name)

    private fun file(name: String, bytes: ByteArray) = File(workDir, name).apply { writeBytes(bytes) }

    private companion object {
        const val FRAMES = 4096
        const val DEFAULT_RATE = 32_768

        /** One of these may have begun before the load did; the others lie wholly within it. */
        const val OVERLAP_BUFFERS = 3
        const val MAX_DERAILED_LOADS = 500
    }
}
