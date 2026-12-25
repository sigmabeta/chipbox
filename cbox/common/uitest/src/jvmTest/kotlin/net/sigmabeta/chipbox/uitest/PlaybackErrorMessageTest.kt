package net.sigmabeta.chipbox.uitest

import kotlin.test.Test
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason

/**
 * A playback error is shown by the shell itself, whatever screen is open: when the very first session
 * fails there is no mini-player or Now Playing to show it in.
 */
class PlaybackErrorMessageTest {

    @Test
    fun aSessionThatCannotStartSaysSoOnHome() = runChipboxUiTest {
        emitPlaybackError(PlaybackErrorReason.NO_TRACK_TO_PLAY)

        waitForContent("Couldn't find a track to play.")
    }

    @Test
    fun aFailedTrackIsNamed() = runChipboxUiTest {
        val track = libraryTracks().first()

        emitPlaybackError(PlaybackErrorReason.TRACK_FAILED, track)

        waitForContent("${track.title}: Couldn't play this track.")
    }
}
