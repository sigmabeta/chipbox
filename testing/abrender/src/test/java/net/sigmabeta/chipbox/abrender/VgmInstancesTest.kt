package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.vgm.VgmEmulator
import org.junit.Assert.assertEquals
import org.junit.Test

/** Several VGM emulators at once, through the real host core. */
class VgmInstancesTest :
    EmulatorInstancesTest(
        ended = SyntheticSong("opl2.vgm", rate = 44_100, SyntheticVgmSongs.opl2(1)),
        playing = SyntheticSong("nes.vgm", rate = 44_100, SyntheticVgmSongs.nes(1)),
        garbageName = "garbage.vgm",
        create = { VgmEmulator() },
    ) {
    private val check = InstanceCheck(seconds = 2, rounds = 4)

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

    private fun opl2(step: Int) = song("opl2-$step.vgm", SyntheticVgmSongs.opl2(step))

    private fun nes(step: Int) = song("nes-$step.vgm", SyntheticVgmSongs.nes(step))

    private fun scsp(step: Int) = song("scsp-$step.vgm", SyntheticVgmSongs.scsp(step))

    private fun ym2610(step: Int) = song("ym2610-$step.vgm", SyntheticVgmSongs.ym2610(step))
}
