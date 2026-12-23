package net.sigmabeta.chipbox.uitest

import net.sigmabeta.chipbox.features.browsealltracks.BrowseAllTracks
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import kotlin.test.Test

/**
 * The mini-player rides over the shell's content as its bottom overlay. While it shows, the tab
 * navigation stays on screen and a list scrolled to its end stops above the bar rather than
 * leaving its last rows underneath it.
 */
class MiniPlayerOverlayTest {

    @Test
    fun listEndClearsTheMiniPlayer() = runChipboxUiTest {
        startAtScreen(BrowseAllTracks)
        val track = libraryTracks().first()
        startFromSession(
            session = Session(type = SessionType.ALL_TRACKS, contentId = 0L),
            track = track,
            playbackState = PlayerState.PLAYING,
        )
        waitForContent(track.title)
        waitForMiniPlayerShown()

        assertMiniPlayerAndTabsShown()

        scrollListToEnd()

        assertListEndsAboveMiniPlayer()
        assertMiniPlayerAndTabsShown()
    }
}
