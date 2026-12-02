package net.sigmabeta.chipbox.uitest

import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import kotlin.test.Test
import kotlin.test.assertEquals

/** Swiping a row of the Now Playing setlist left removes it — except the playing row. */
class NowPlayingSetlistSwipeTest {

    @Test
    fun swipingANonPlayingRowRemovesItOnce() = runChipboxUiTest {
        seedQueue()

        swipeSetlistRowLeft(row = 2)

        // Every removal request names the swiped row's queue position, and no other row's. (The fake
        // director keeps the row after a removal, so SAGE's swipe box may repeat the request; the
        // real director drops the row, which ends it — hence distinct.)
        assertEquals(listOf(2), directorRemovals().distinct())
    }

    @Test
    fun swipingThePlayingRowDoesNotRemoveIt() = runChipboxUiTest {
        seedQueue()

        swipeSetlistRowLeft(row = 0)

        assertEquals(emptyList(), directorRemovals())
        // The playing row is still on screen: it didn't slide away.
        assertSetlistRowDisplayed(row = 0)
    }

    private fun ChipboxUiTest.seedQueue() {
        val queue = libraryTracks().take(QUEUE_SIZE)
        startFromSession(
            session = Session(
                type = SessionType.GAME,
                contentId = queue.first().gameId,
                repeatMode = RepeatMode.OFF,
                shuffled = false,
            ),
            track = nowPlayingTrack(queue.first()),
        )
        startAtScreen(net.sigmabeta.chipbox.features.nowplaying.NowPlaying)
        emitSetlist(queue.map { it.id }, activeIndex = 0)
        showSetlist()
        waitForSetlistRows(QUEUE_SIZE)
    }

    private fun nowPlayingTrack(source: Track): Track = source.copy(
        game = Game(id = source.gameId, title = "Queue", photoUrl = null, artists = null, tracks = null),
        platform = Platform.OTHER,
    )

    private companion object {
        const val QUEUE_SIZE = 4
    }
}
