package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/** An audio output that is slow to start holds up the generator, which isn't the track's fault. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorSlowOutputTest {

    // ---- the real consume loop ----

    @Test
    fun `a slow start plays the first track`() = runTest {
        val rig = Rig(this)
        rig.start()

        advanceTimeBy(11_900L)
        assertEquals(listOf(1L), rig.harness.generator.startTrackCalls)
        rig.speaker.finishStarting()
        runCurrent()

        assertEquals(1, rig.speaker.played)
        assertEquals(PlayerState.PLAYING, rig.harness.state())
        assertEquals(emptyList(), rig.harness.errors)
        rig.harness.assertOnTrack(1L)
        rig.release()
    }

    @Test
    fun `an output that fails to start is one error on the same track and play tries again`() = runTest {
        val rig = Rig(this)
        rig.start()

        advanceTimeBy(8_000L)
        rig.speaker.failToStart()
        advanceTimeBy(60_000L)

        rig.assertOneOutputError()
        rig.harness.request(SessionRequest.Play)
        rig.harness.load(1L)
        advanceTimeBy(8_000L)
        rig.speaker.finishStarting()
        runCurrent()
        assertEquals(PlayerState.PLAYING, rig.harness.state())
        rig.harness.assertOnTrack(1L)
        rig.release()
    }

    @Test
    fun `an output that says nothing more is one error on the same track too`() = runTest {
        val rig = Rig(this)
        rig.start()

        advanceTimeBy(16_900L)
        assertEquals(PlayerState.BUFFERING, rig.harness.state())
        advanceTimeBy(60_000L)

        rig.assertOneOutputError()
        rig.release()
    }

    @Test
    fun `the generator stalling once the output has started is a stall after 5 seconds`() = runTest {
        val rig = Rig(this)
        rig.start()
        advanceTimeBy(8_000L)
        rig.speaker.finishStarting()

        advanceTimeBy(4_999L)
        assertEquals(listOf(1L), rig.harness.generator.startTrackCalls)
        advanceTimeBy(2L)

        assertEquals(listOf(1L, 2L), rig.harness.generator.startTrackCalls)
        assertEquals(listOf(PlaybackErrorReason.STALLED), rig.harness.errors.map { it.error.reason })
        rig.release()
    }

    @Test
    fun `a pause and a play during the wait still wait`() = runTest {
        val rig = Rig(this)
        rig.start()
        advanceTimeBy(3_000L)
        rig.harness.request(SessionRequest.Pause)
        advanceTimeBy(60_000L)
        assertEquals(PlayerState.PAUSED, rig.harness.state())

        rig.harness.request(SessionRequest.Play)
        advanceTimeBy(11_900L)
        rig.speaker.finishStarting()
        runCurrent()

        assertEquals(1, rig.speaker.played)
        assertEquals(emptyList(), rig.harness.errors)
        rig.harness.assertOnTrack(1L)
        rig.release()
    }

    @Test
    fun `a seek during the wait still waits`() = runTest {
        val rig = Rig(this)
        rig.start()
        advanceTimeBy(3_000L)
        rig.harness.request(SessionRequest.Seek(30_000L))
        rig.harness.emit(GeneratorEvent.Emitting(producedMs = 30_100L, trackId = 1L))

        advanceTimeBy(11_900L)
        assertEquals(emptyList(), rig.harness.errors)
        rig.harness.assertOnTrack(1L)
        rig.release()
    }

    @Test
    fun `a skip or a new session during the wait still waits`() = runTest {
        val rig = Rig(this)
        rig.start()
        advanceTimeBy(3_000L)
        rig.harness.request(SessionRequest.SkipForward)
        rig.harness.load(2L)
        advanceTimeBy(11_900L)
        rig.harness.assertOnTrack(2L)

        rig.harness.request(SessionRequest.Start(setlistSession(listOf(4L, 5L))))
        rig.harness.load(4L)
        advanceTimeBy(11_900L)
        rig.harness.assertOnTrack(4L)
        assertEquals(emptyList(), rig.harness.errors)
        rig.release()
    }

    @Test
    fun `a stop during the wait is no error`() = runTest {
        val rig = Rig(this)
        rig.start()
        advanceTimeBy(3_000L)
        rig.harness.request(SessionRequest.Stop)
        advanceTimeBy(60_000L)

        assertEquals(PlayerState.STOPPED, rig.harness.state())
        assertEquals(emptyList(), rig.harness.errors)
        rig.release()
    }

    // ---- the order of events ----

    @Test
    fun `an unrelated re-arm during the wait doesn't bring back the short limit`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L))))
        harness.load(1L)
        harness.emit(SpeakerEvent.Starting)
        harness.emit(GeneratorEvent.Emitting(producedMs = 300L, trackId = 1L))
        harness.emit(GeneratorEvent.Rendering(cachedMs = 9_000L))

        advanceTimeBy(11_900L)
        assertEquals(listOf(1L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `a wait that a pause ended doesn't lengthen the limit after it`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.emit(SpeakerEvent.Starting)
        harness.request(SessionRequest.Pause)
        harness.emit(SpeakerEvent.Starting)
        harness.request(SessionRequest.Play)

        advanceTimeBy(5_001L)
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `an output that never starts for the last of the queue isn't taken as played out`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Start(setlistSession(listOf(1L))))
        harness.load(1L)
        harness.emit(SpeakerEvent.Starting)
        harness.emit(GeneratorEvent.TrackChange)
        assertEquals(PlayerState.ENDING, harness.state())

        advanceTimeBy(60_000L)

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(PlaybackErrorReason.AUDIO_OUTPUT_FAILED), harness.errors.map { it.error.reason })
        harness.release()
    }

    private class Rig(scope: TestScope) {
        val speaker = SlowSpeaker(QueuedBuffers(), UnconfinedTestDispatcher(scope.testScheduler))
        val harness = DirectorHarness(scope, wrapSpeaker = { speaker })

        /** Start tracks 1 and 2, with a buffer of the first waiting for the output. */
        suspend fun start() {
            harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L))))
            harness.load(1L)
            speaker.buffers.queue(trackId = 1L, frameIndex = 0L)
        }

        suspend fun assertOneOutputError() {
            assertEquals(PlayerState.ERROR, harness.state())
            assertEquals(listOf(1L), harness.errors.map { it.track?.id })
            assertEquals(listOf(PlaybackErrorReason.AUDIO_OUTPUT_FAILED), harness.errors.map { it.error.reason })
            harness.assertOnTrack(1L)
        }

        fun release() {
            harness.release()
            speaker.release()
        }
    }
}
