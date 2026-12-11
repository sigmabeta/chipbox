package net.sigmabeta.chipbox.uitest

import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Dragging a row in the Now Playing setlist (the wide layout's pinned panel). A non-All-Tracks
 * session with a queue shows the "add to playlist" header above the rows, so the list's item
 * indices are one ahead of the setlist's — the reorder must still use setlist indices.
 */
class NowPlayingSetlistReorderTest {

    @Test
    fun draggingFirstRowToLastRowWithAddToPlaylistHeaderReordersOnce() = runChipboxUiTest {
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
        // Pinned already on a wide screen; on a phone it opens from the transport's setlist toggle.
        showSetlist()
        waitForSetlistRows(QUEUE_SIZE)

        dragSetlistRow(fromRow = 0, rows = QUEUE_SIZE - 1)

        // One reorder, in setlist indices (header excluded): first row to the last.
        assertEquals(listOf(0 to QUEUE_SIZE - 1), directorReorders())
    }

    private fun nowPlayingTrack(source: Track): Track = source.copy(
        game = Game(id = source.gameId, title = "Queue", photoUrl = null, artists = null, tracks = null),
        platform = Platform.OTHER,
    )

    private companion object {
        const val QUEUE_SIZE = 4
    }
}
