package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.abrender.SyntheticPlayStationSongs.Tick
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.psf.PsfEmulator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** Several PSF emulators at once, through the real host core. */
class PsfInstancesTest :
    EmulatorInstancesTest(
        ended = SyntheticSong("ended.psf", rate = 44_100, SyntheticPlayStationSongs.psf1(Tick.TIMER, step = 0x35)),
        playing = SyntheticSong(
            "playing.psf2",
            rate = 48_000,
            SyntheticPlayStationSongs.psf2(delayMicros = 9000, step = 0x2B),
        ),
        garbageName = "garbage.psf2",
        create = { PsfEmulator() },
    ) {
    private val check = InstanceCheck(seconds = 2, rounds = 4)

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
    fun `a PSF2 whose own archive is broken fails beside a playing one and can load again`() {
        val library = slowPsf2()
        val broken = listOf(ByteArray(0), SyntheticPlayStationSongs.corruptArchive()).mapIndexed { i, archive ->
            song("broken$i.minipsf2", SyntheticPlayStationSongs.miniPsf2(library.name, archive))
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
            assertRendersNothing(failing)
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
        loadTrackInternal(song("random.psf", bytes).path)
        assertNull(getLastError())
        render(2 * PSF1_RATE).also { teardownInternal() }
    }

    private fun Emulator.render(frames: Int = FRAMES): ShortArray {
        val buffer = ShortArray(frames * 2)
        assertEquals(frames, generateBufferInternal(buffer, frames))
        return buffer
    }

    private fun timerPsf1() = song("timer.psf", SyntheticPlayStationSongs.psf1(Tick.TIMER, step = 0x35))

    private fun vblankPsf1() = song("vblank.psf", SyntheticPlayStationSongs.psf1(Tick.VBLANK, step = 0x71))

    private fun slowPsf2() = song("slow.psf2", SyntheticPlayStationSongs.psf2(delayMicros = 9000, step = 0x2B))

    private fun fastPsf2() = song("fast.psf2", SyntheticPlayStationSongs.psf2(delayMicros = 2500, step = 0x67))

    private fun slowTimerPsf2() =
        song("slow-timer.psf2", SyntheticPlayStationSongs.psf2Timer(timerCycles = 400_000, step = 0x2B))

    private fun fastTimerPsf2() =
        song("fast-timer.psf2", SyntheticPlayStationSongs.psf2Timer(timerCycles = 150_000, step = 0x67))

    private companion object {
        const val LOAD_ATTEMPTS = 20
        const val PSF1_RATE = 44_100
    }
}
