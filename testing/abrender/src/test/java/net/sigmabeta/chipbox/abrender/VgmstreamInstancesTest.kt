package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.vgmstream.VgmstreamEmulator
import org.junit.Assert.assertEquals
import org.junit.Test

/** Several vgmstream emulators at once, through the real host core. */
class VgmstreamInstancesTest :
    EmulatorInstancesTest(
        ended = SyntheticSong("1.adx", SyntheticStreams.ADX_RATE, SyntheticStreams.adx(1)),
        playing = SyntheticSong("1.lwav", SyntheticStreams.IMA_RATE, SyntheticStreams.ima(1)),
        garbageName = "garbage.adx",
        create = { VgmstreamEmulator() },
    ) {
    private val check = InstanceCheck(seconds = 2, rounds = 4)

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

    private fun adx(seed: Int) = song("$seed.adx", SyntheticStreams.adx(seed))

    private fun ima(seed: Int) = song("$seed.lwav", SyntheticStreams.ima(seed))
}
