package net.sigmabeta.chipbox.uitest

import net.sigmabeta.chipbox.features.nowplaying.NowPlaying
import net.sigmabeta.chipbox.features.nowplaying.real.NOW_PLAYING_FAVORITES_BUTTON_TAG
import net.sigmabeta.chipbox.features.nowplaying.real.NOW_PLAYING_MENU_BUTTON_TAG
import net.sigmabeta.chipbox.features.nowplaying.real.NOW_PLAYING_PLAY_PAUSE_BUTTON_TAG
import net.sigmabeta.chipbox.features.nowplaying.real.NOW_PLAYING_SETLIST_BUTTON_TAG
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import kotlin.test.Test

/**
 * The Now Playing screen's play/pause transport: addressable by test tag, announced as the action
 * it performs (pause while playing), and wired to the director.
 */
class NowPlayingTransportTest {

    @Test
    fun pauseControlWhilePlayingAnnouncesPauseAndRequestsIt() = runChipboxUiTest {
        val track = libraryTracks().first { it.title == TRACK_TITLE }
        startFromSession(
            session = Session(type = SessionType.ALL_TRACKS, contentId = 0L),
            track = track,
            playbackState = PlayerState.PLAYING,
        )
        startAtScreen(NowPlaying)
        waitForContentDescription(NOW_PLAYING_PLAY_PAUSE_BUTTON_TAG, PAUSE_DESCRIPTION)

        assertContentDescription(NOW_PLAYING_PLAY_PAUSE_BUTTON_TAG, PAUSE_DESCRIPTION)

        clickTag(NOW_PLAYING_PLAY_PAUSE_BUTTON_TAG)

        assertDirectorReceived(SessionRequest.Pause)
    }

    @Test
    fun transportNamesItsIconControls() = runChipboxUiTest {
        startNowPlaying(PlayerState.PLAYING)

        assertContentDescriptionShown(BACK_DESCRIPTION)
        assertContentDescriptionShown(PREVIOUS_TRACK_DESCRIPTION)
        assertContentDescriptionShown(NEXT_TRACK_DESCRIPTION)
        assertContentDescription(NOW_PLAYING_MENU_BUTTON_TAG, MORE_OPTIONS_DESCRIPTION)
    }

    @Test
    fun wideLayoutFavoritesButtonNamesItsActionAndUpdatesWithState() = runChipboxUiTest {
        assumeWideNowPlayingLayout()
        startNowPlaying(PlayerState.PLAYING)

        waitForContentDescription(NOW_PLAYING_FAVORITES_BUTTON_TAG, ADD_TO_FAVORITES_DESCRIPTION)
        assertContentDescription(NOW_PLAYING_FAVORITES_BUTTON_TAG, ADD_TO_FAVORITES_DESCRIPTION)

        clickTag(NOW_PLAYING_FAVORITES_BUTTON_TAG)

        waitForContentDescription(NOW_PLAYING_FAVORITES_BUTTON_TAG, REMOVE_FROM_FAVORITES_DESCRIPTION)
        assertContentDescription(NOW_PLAYING_FAVORITES_BUTTON_TAG, REMOVE_FROM_FAVORITES_DESCRIPTION)
    }

    @Test
    fun phoneLayoutSetlistButtonNamesWhatItDoes() = runChipboxUiTest {
        assumePhoneNowPlayingLayout()
        startNowPlaying(PlayerState.PLAYING)

        waitForContentDescription(NOW_PLAYING_SETLIST_BUTTON_TAG, SHOW_SETLIST_DESCRIPTION)
        assertContentDescription(NOW_PLAYING_SETLIST_BUTTON_TAG, SHOW_SETLIST_DESCRIPTION)

        clickTag(NOW_PLAYING_SETLIST_BUTTON_TAG)

        waitForContentDescription(NOW_PLAYING_SETLIST_BUTTON_TAG, HIDE_SETLIST_DESCRIPTION)
        assertContentDescription(NOW_PLAYING_SETLIST_BUTTON_TAG, HIDE_SETLIST_DESCRIPTION)
    }

    @Test
    fun errorDismissButtonIsNamedAndDismissesTheError() = runChipboxUiTest {
        startNowPlaying(PlayerState.PLAYING)

        emitPlaybackError(PlaybackErrorReason.NO_TRACK_TO_PLAY)
        waitForContent(NO_TRACK_ERROR_MESSAGE)

        assertContentDescriptionShown(DISMISS_ERROR_DESCRIPTION)
        clickContentDescription(DISMISS_ERROR_DESCRIPTION)
        waitForContentGone(NO_TRACK_ERROR_MESSAGE)
    }

    private fun ChipboxUiTest.startNowPlaying(playbackState: PlayerState) {
        val track = libraryTracks().first { it.title == TRACK_TITLE }
        startFromSession(
            session = Session(type = SessionType.ALL_TRACKS, contentId = 0L),
            track = track,
            playbackState = playbackState,
        )
        startAtScreen(NowPlaying)
        waitForContentDescription(
            NOW_PLAYING_PLAY_PAUSE_BUTTON_TAG,
            if (playbackState == PlayerState.PLAYING) PAUSE_DESCRIPTION else PLAY_DESCRIPTION,
        )
    }

    private companion object {
        const val TRACK_TITLE = "Castle 36"

        // The real transport descriptions (strings-accessibility.xml and strings-now-playing.xml).
        const val BACK_DESCRIPTION = "Back"
        const val PLAY_DESCRIPTION = "Play"
        const val PAUSE_DESCRIPTION = "Pause"
        const val PREVIOUS_TRACK_DESCRIPTION = "Previous track"
        const val NEXT_TRACK_DESCRIPTION = "Next track"
        const val SHOW_SETLIST_DESCRIPTION = "Show setlist"
        const val HIDE_SETLIST_DESCRIPTION = "Hide setlist"
        const val MORE_OPTIONS_DESCRIPTION = "More options"
        const val DISMISS_ERROR_DESCRIPTION = "Dismiss error"
        const val ADD_TO_FAVORITES_DESCRIPTION = "Add to Favorites"
        const val REMOVE_FROM_FAVORITES_DESCRIPTION = "Remove from Favorites"
        const val NO_TRACK_ERROR_MESSAGE = "Couldn't find a track to play."
    }
}
