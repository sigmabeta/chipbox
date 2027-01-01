package net.sigmabeta.chipbox.uitest

import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import kotlin.test.Test

/**
 * The Home screen's larger now-playing card names its play/pause action for accessibility, matching
 * the mini-player and Now Playing transport, including while buffering (the spinner replaces the
 * icon but the tap still pauses).
 */
class HomeNowPlayingCardTest {

    @Test
    fun pausedCardPlayControlAnnouncesPlayAndClickAsksToPlay() = runChipboxUiTest {
        startHomeCard(PlayerState.PAUSED)

        waitForContentDescription(HOME_CARD_PLAY_PAUSE_TAG, PLAY_DESCRIPTION)
        assertContentDescription(HOME_CARD_PLAY_PAUSE_TAG, PLAY_DESCRIPTION)

        clickTag(HOME_CARD_PLAY_PAUSE_TAG)
        assertDirectorReceived(SessionRequest.Play)
    }

    @Test
    fun bufferingCardPlayControlStillAnnouncesPause() = runChipboxUiTest {
        startHomeCard(PlayerState.BUFFERING)

        waitForContentDescription(HOME_CARD_PLAY_PAUSE_TAG, PAUSE_DESCRIPTION)
        assertContentDescription(HOME_CARD_PLAY_PAUSE_TAG, PAUSE_DESCRIPTION)
    }

    private fun ChipboxUiTest.startHomeCard(playbackState: PlayerState) {
        val track = libraryTracks().first { it.title == TRACK_TITLE }
        startFromSession(
            session = Session(type = SessionType.ALL_TRACKS, contentId = 0L),
            track = track,
            playbackState = playbackState,
        )
    }

    private companion object {
        const val TRACK_TITLE = "Castle 36"

        // Kept in sync with NOW_PLAYING_HOME_CARD_PLAY_PAUSE_TAG in NowPlayingHomeCard.kt.
        const val HOME_CARD_PLAY_PAUSE_TAG = "NowPlayingHomeCardPlayPause"

        // The real play/pause descriptions (strings-accessibility.xml).
        const val PLAY_DESCRIPTION = "Play"
        const val PAUSE_DESCRIPTION = "Pause"
    }
}
