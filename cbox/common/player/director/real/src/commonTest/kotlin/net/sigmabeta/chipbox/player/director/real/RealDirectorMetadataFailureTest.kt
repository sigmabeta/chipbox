package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/**
 * The web repository throws from `getTrack` on a network error. That must fail the one track, not
 * end the director's event collector and leave every later track silent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorMetadataFailureTest {

    @Test
    fun `a metadata read that throws fails that track and the next one clicked plays`() = runTest {
        val harness = DirectorHarness(this)
        harness.failNextGetTrack()

        harness.request(SessionRequest.Start(setlistSession(listOf(1L))))
        harness.emit(GeneratorEvent.Loading(1L))

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(PlaybackErrorReason.METADATA_UNAVAILABLE, harness.playback().error?.reason)
        assertEquals(1, harness.errors.size, "the failure is reported once")
        assertTrue(harness.generator.stopCalls >= 1, "a render left running would hold up the next track")

        harness.startPlaying(2L)

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(2L, harness.metadataTrackId())
        harness.release()
    }

    @Test
    fun `the track whose metadata failed plays when it is tried again`() = runTest {
        val harness = DirectorHarness(this)
        harness.failNextGetTrack()
        harness.request(SessionRequest.Start(setlistSession(listOf(1L))))
        harness.emit(GeneratorEvent.Loading(1L))

        harness.request(SessionRequest.Play)
        // Equal to the last event the director saw, but a new load all the same.
        harness.emit(GeneratorEvent.Loading(1L))
        harness.emit(GeneratorEvent.Emitting(producedMs = 100L, trackId = 1L))
        harness.emit(SpeakerEvent.Playing(0L))

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(null, harness.playback().error)
        harness.release()
    }

    @Test
    fun `a metadata read that throws on a track change stops playback with an error`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(2L))
        harness.failNextGetTrack()

        harness.emit(SpeakerEvent.TrackChange(2L))

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(1, harness.speaker.stopCalls, "no audio plays on behind the error")

        harness.startPlaying(3L)
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    private fun DirectorHarness.failNextGetTrack() {
        val working = library.onGetTrack
        library.onGetTrack = {
            library.onGetTrack = working
            throw IllegalStateException("Failed to fetch")
        }
    }
}
