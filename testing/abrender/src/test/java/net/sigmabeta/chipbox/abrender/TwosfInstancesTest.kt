package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.twosf.TwosfEmulator
import org.junit.Assert.assertTrue
import org.junit.Test

/** The songs read all the tables that every emulator shares: the ADPCM ones and the resampler's. */
class TwosfInstancesTest :
    PsfFamilyInstancesTest(
        songs = mapOf(
            "slow.2sf" to SyntheticPsfSongs.twosf(step = 3),
            "fast.2sf" to SyntheticPsfSongs.twosf(step = 11),
        ),
        create = { TwosfEmulator() },
    ) {
    /** Without the resampler's tables the wave is a constant. */
    @Test
    fun `the sound chip's square wave swings both ways`() {
        file("chip.2sf").writeBytes(SyntheticPsfSongs.twosf(step = 3, sampled = false))
        val emulator = loaded("chip.2sf")
        val pcm = emulator.play(FRAMES)
        emulator.teardownInternal()

        assertTrue("from ${pcm.min()} to ${pcm.max()}", pcm.min() < -QUIET && pcm.max() > QUIET)
    }

    private companion object {
        const val QUIET = 1000
    }
}
