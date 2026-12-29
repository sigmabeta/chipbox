package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.gme.GmeEmulator
import org.junit.Assert.assertEquals
import org.junit.Test

/** Several GME emulators at once, through the real host core. */
class GmeInstancesTest :
    EmulatorInstancesTest(
        ended = SyntheticSong("slow.nsf", rate = 44_100, SyntheticGmeSongs.nsf(step = 1)),
        playing = SyntheticSong("square.spc", rate = 32_000, SyntheticGmeSongs.spc()),
        garbageName = "garbage.spc",
        create = { GmeEmulator() },
    ) {
    private val check = InstanceCheck(seconds = 2, rounds = 4)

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

    private fun slowNsf() = song("slow.nsf", SyntheticGmeSongs.nsf(step = 1))

    private fun fastNsf() = song("fast.nsf", SyntheticGmeSongs.nsf(step = 7))

    private fun spc() = song("square.spc", SyntheticGmeSongs.spc())
}
