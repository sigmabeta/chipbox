package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.persistence.SessionSnapshot
import net.sigmabeta.chipbox.player.persistence.fake.FakePlaybackSessionStore

/**
 * A session is restored to its place in the queue, also when the queue holds the track more than once.
 * Runs the real persister over the real director.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorRestorePlaceTest {

    @Test
    fun `a session paused on the second copy of a track is restored to it`() = runTest {
        val store = FakePlaybackSessionStore()
        val harness = DirectorHarness(this)
        val persister = harness.persister(store)
        harness.startPlaying(1L, 2L, 1L, position = 2)
        harness.request(SessionRequest.Pause)
        persister.release()
        harness.release()

        assertEquals(listOf(false, false, true), activeAfterRestoring(store))
    }

    @Test
    fun `a skip while paused from one copy of a track to the next is saved`() = runTest {
        val store = FakePlaybackSessionStore()
        val harness = DirectorHarness(this)
        val persister = harness.persister(store)
        harness.startPlaying(1L, 1L)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.SkipForward)
        persister.release()
        harness.release()

        assertEquals(listOf(false, true), activeAfterRestoring(store))
    }

    @Test
    fun `a saved place that holds another track gives way to the track`() = runTest {
        for (place in listOf(null, 0, 7)) {
            val store = FakePlaybackSessionStore(
                SessionSnapshot(
                    type = SessionType.GAME,
                    contentId = 7L,
                    currentTrackId = 2L,
                    resolvedSetlist = listOf(1L, 2L, 3L),
                    currentPosition = place,
                ),
            )
            assertEquals(listOf(false, true, false), activeAfterRestoring(store), "saved at $place")
        }
    }

    private suspend fun TestScope.activeAfterRestoring(store: FakePlaybackSessionStore): List<Boolean> {
        val harness = DirectorHarness(this)
        val persister = harness.persister(store)
        persister.restore()
        val active = harness.director.setlistState().first().map { it.active }
        persister.release()
        harness.release()
        return active
    }
}
