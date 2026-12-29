package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.ssf.SsfEmulator

/** Two Saturn songs (68000 and SCSP) and two Dreamcast ones (ARM7 and AICA). */
class SsfInstancesTest :
    PsfFamilyInstancesTest(
        songs = mapOf(
            "slow.ssf" to SyntheticPsfSongs.ssf(step = 3),
            "fast.ssf" to SyntheticPsfSongs.ssf(step = 11),
            "slow.dsf" to SyntheticPsfSongs.dsf(step = 3),
            "fast.dsf" to SyntheticPsfSongs.dsf(step = 11),
        ),
        create = { SsfEmulator() },
    )
