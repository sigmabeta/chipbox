package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.twosf.TwosfEmulator

/** The songs are ADPCM, so they read the decoding tables that every emulator shares. */
class TwosfInstancesTest :
    PsfFamilyInstancesTest(
        songs = mapOf(
            "slow.2sf" to SyntheticPsfSongs.twosf(step = 3),
            "fast.2sf" to SyntheticPsfSongs.twosf(step = 11),
        ),
        create = { TwosfEmulator() },
    )
