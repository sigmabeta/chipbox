package net.sigmabeta.chipbox.abrender

import net.sigmabeta.chipbox.player.emulators.usf.UsfEmulator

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
    )
