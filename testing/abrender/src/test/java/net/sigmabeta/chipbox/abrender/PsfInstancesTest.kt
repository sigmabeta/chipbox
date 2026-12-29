package net.sigmabeta.chipbox.abrender

import java.io.File
import java.nio.file.Files
import net.sigmabeta.chipbox.abrender.SyntheticPlayStationSongs.Tick
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.psf.PsfEmulator
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
    fun `two PSF2s with timer interrupts are independent`() {
        assertEquals(emptyList<String>(), check.checkPair(slowTimerPsf2(), fastTimerPsf2()))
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

    @Test
    fun `a PSF2 whose own archive is broken fails beside a playing one and can load again`() {
        val library = slowPsf2()
        val broken = listOf(ByteArray(0), SyntheticPlayStationSongs.corruptArchive()).mapIndexed { i, archive ->
            file("broken$i.minipsf2", SyntheticPlayStationSongs.miniPsf2(File(library.path).name, archive))
        }
        val attempts = List(LOAD_ATTEMPTS) { broken[it % broken.size].path }
        val expected = newEmulator().run {
            loadTrackInternal(fastPsf2().path)
            attempts.map { render() }.also { teardownInternal() }
        }
        val playing = newEmulator().apply { loadTrackInternal(fastPsf2().path) }
        val failing = newEmulator()

        attempts.forEachIndexed { i, path ->
            failing.loadTrackInternal(path)
            assertEquals("Invalid PSF2 file", failing.getLastError())
            assertEquals(0, failing.generateBufferInternal(ShortArray(FRAMES * 2), FRAMES))
            assertArrayEquals("the playing song after failure $i", expected[i], playing.render())
        }

        failing.loadTrackInternal(library.path)
        assertNull(failing.getLastError())
        assertPlays(failing)
        failing.teardownInternal()
        playing.teardownInternal()
    }

    /**
     * The values are the documented BIOS generator's, worked out from its formula and not taken from
     * the core: x = x * 0x41C64E6D + 0x3039, returning (x >> 16) & 0x7FFF (psx-spx, "BIOS Misc
     * Functions"). It is the C standard's example generator, whose published sequence for seed 1 also
     * starts 16838, 5758, 10113.
     *
     * The first three come from the seed the machine starts with. No document gives that seed: 0 is an
     * assumption.
     */
    @Test
    fun `the BIOS random numbers are the documented ones`() {
        val documented = listOf(0, 21468, 9988) + listOf(16838, 5758, 10113)
        val random = renderPsf1(SyntheticPlayStationSongs.psf1Random())

        assertArrayEquals(renderPsf1(SyntheticPlayStationSongs.psf1Random(documented)), random)
        documented.indices.forEach { i ->
            val oneOff = documented.mapIndexed { j, value -> if (i == j) value + 1 else value }
            val song = SyntheticPlayStationSongs.psf1Random(oneOff)
            assertFalse("number $i must be audible", random.contentEquals(renderPsf1(song)))
        }
    }

    private fun renderPsf1(bytes: ByteArray): ShortArray = newEmulator().run {
        loadTrackInternal(file("random.psf", bytes).path)
        assertNull(getLastError())
        render(2 * PSF1_RATE).also { teardownInternal() }
    }

    private fun Emulator.render(frames: Int = FRAMES): ShortArray {
        val buffer = ShortArray(frames * 2)
        assertEquals(frames, generateBufferInternal(buffer, frames))
        return buffer
    }

    private fun assertPlays(emulator: Emulator) {
        assertTrue("expected audio", emulator.render().any { it != 0.toShort() })
    }

    private fun newEmulator() = PsfEmulator().apply { loadNativeLib() }

    private fun timerPsf1() = song("timer.psf", SyntheticPlayStationSongs.psf1(Tick.TIMER, step = 0x35))

    private fun vblankPsf1() = song("vblank.psf", SyntheticPlayStationSongs.psf1(Tick.VBLANK, step = 0x71))

    private fun slowPsf2() = song("slow.psf2", SyntheticPlayStationSongs.psf2(delayMicros = 9000, step = 0x2B))

    private fun fastPsf2() = song("fast.psf2", SyntheticPlayStationSongs.psf2(delayMicros = 2500, step = 0x67))

    private fun slowTimerPsf2() =
        song("slow-timer.psf2", SyntheticPlayStationSongs.psf2Timer(timerCycles = 400_000, step = 0x2B))

    private fun fastTimerPsf2() =
        song("fast-timer.psf2", SyntheticPlayStationSongs.psf2Timer(timerCycles = 150_000, step = 0x67))

    private fun song(name: String, bytes: ByteArray) =
        InstanceSong(factory, file(name, bytes).path, trackNumber = 0, name = name)

    private fun file(name: String, bytes: ByteArray) = File(workDir, name).apply { writeBytes(bytes) }

    private companion object {
        const val FRAMES = 4096
        const val LOAD_ATTEMPTS = 20
        const val PSF1_RATE = 44_100
        const val PSF2_RATE = 48_000
    }
}
