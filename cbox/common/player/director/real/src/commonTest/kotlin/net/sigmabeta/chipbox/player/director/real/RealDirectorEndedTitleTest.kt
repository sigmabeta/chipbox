package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/** A session that ends shows the title of the track it ended on, also when that was never heard. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorEndedTitleTest {

    @Test
    fun `a stop before the track skipped to is heard shows its title`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        harness.load(2L)

        harness.request(SessionRequest.Stop)

        harness.assertShows(2L, PlayerState.STOPPED)
        harness.release()
    }

    @Test
    fun `a stop while the title is being read shows it`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        harness.load(2L)
        val read = harness.library.onGetTrack
        harness.library.onGetTrack = { awaitCancellation() }
        harness.emit(SpeakerEvent.TrackChange(2L))
        harness.library.onGetTrack = read

        harness.request(SessionRequest.Stop)

        harness.assertShows(2L, PlayerState.STOPPED)
        harness.release()
    }

    @Test
    fun `a session that can't be started leaves the title of the track skipped to`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        harness.load(2L)
        harness.library.onGetTracks = { emptyList() }

        harness.request(SessionRequest.Start(listSession(SessionType.GAME)))

        harness.assertShows(2L, PlayerState.ERROR)
        harness.release()
    }

    @Test
    fun `an output that fails before the track skipped to is heard shows its title`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        harness.load(2L)

        harness.emit(SpeakerEvent.Error("the output stalled"))

        harness.assertShows(2L, PlayerState.ERROR)
        harness.release()
    }

    @Test
    fun `a last track that fails before it is heard shows its title`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        harness.emit(GeneratorEvent.Loading(2L))

        harness.emit(GeneratorEvent.Error("emulator crashed"))

        harness.assertShows(2L, PlayerState.ERROR)
        harness.release()
    }

    @Test
    fun `a track that could never be opened shows its title`() = runTest {
        val harness = DirectorHarness(
            scope = this,
            wrapGenerator = { fake ->
                object : Generator by fake {
                    override suspend fun stop() = awaitCancellation()
                }
            },
        )
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)

        harness.scheduler.advanceTimeBy(15_100L)

        harness.assertShows(2L, PlayerState.ERROR)
        harness.release()
    }

    @Test
    fun `a title that can't be read after a stop isn't an error`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        val reading = CompletableDeferred<Unit>()
        harness.library.onGetTrack = {
            reading.await()
            throw IllegalStateException("Failed to fetch")
        }

        harness.request(SessionRequest.Stop)
        reading.complete(Unit)

        assertEquals(PlayerState.STOPPED, harness.state())
        assertTrue(harness.errors.isEmpty())
        harness.release()
    }

    private suspend fun DirectorHarness.assertShows(trackId: Long, state: PlayerState) {
        assertEquals(state, state())
        assertEquals(listOf(trackId), activeTrackIds())
        assertEquals(trackId, metadataTrackId())
    }
}
