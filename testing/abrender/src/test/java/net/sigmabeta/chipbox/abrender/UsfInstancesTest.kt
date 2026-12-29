package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.twosf.TwosfEmulator
import net.sigmabeta.chipbox.player.emulators.usf.UsfEmulator
import org.junit.Assert.assertEquals
import org.junit.Test

/** Decoding is short, so it takes long renders and many rounds for two decoders to meet. */
class UsfInstancesTest :
    PsfFamilyInstancesTest(
        songs = mapOf(
            "dark.usf" to SyntheticPsfSongs.usf(step = 3),
            "bright.usf" to SyntheticPsfSongs.usf(step = 7),
        ),
        songRate = 31_985,
        check = InstanceCheck(seconds = 20, rounds = 8),
        create = { UsfEmulator() },
    ) {
    /** Read at run time, so the sum below isn't worked out by the compiler. */
    @Volatile
    private var tiny = 1e-10f

    @Test
    fun `a song that rounds up leaves the thread rounding to nearest`() {
        val emulator = loaded("dark.usf")
        assertEquals("after a load", 1f, 1f + tiny, 0f)
        emulator.play(FRAMES)
        assertEquals("after a render", 1f, 1f + tiny, 0f)
        emulator.teardownInternal()
    }

    @Test
    fun `a song of another core is independent of one that rounds up`() {
        val path = file("chip.2sf").apply { writeBytes(SyntheticPsfSongs.twosf(step = 3, sampled = false)) }.path
        val chip = InstanceSong(EmulatorFactory("2sf") { TwosfEmulator() }, path, trackNumber = 0, name = "chip.2sf")
        val check = InstanceCheck(seconds = 2, rounds = 2)
        assertEquals(emptyList<String>(), check.checkPair(chip, song("dark.usf")))
    }
}
