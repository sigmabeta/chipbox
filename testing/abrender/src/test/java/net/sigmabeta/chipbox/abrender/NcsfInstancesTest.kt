package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.ncsf.NcsfEmulator

/** The songs bend their notes at random, so emulators that share random numbers fail. */
class NcsfInstancesTest :
    PsfFamilyInstancesTest(
        songs = mapOf(
            "sampled.ncsf" to SyntheticPsfSongs.ncsf(sampled = true, noteLength = 6),
            "chip.ncsf" to SyntheticPsfSongs.ncsf(sampled = false, noteLength = 5),
        ),
        create = { NcsfEmulator() },
    )
