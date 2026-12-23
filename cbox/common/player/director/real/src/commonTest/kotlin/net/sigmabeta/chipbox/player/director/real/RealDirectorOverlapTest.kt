package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.generator.fake.FakeGenerator
import net.sigmabeta.chipbox.player.speaker.Speaker
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.chipbox.player.speaker.fake.FakeSpeaker

/**
 * Requests and events that arrive while the director is still busy with an earlier one: requests take
 * effect whole and in order, and an event from playback the user has left is not applied to what
 * replaced it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorOverlapTest {

    // ---- skip-forward availability ----

    @Test
    fun `skip-forward follows the current track to the end of an unshuffled list`() = runTest {
        val harness = DirectorHarness(this)
        val shuffled = listSession(SessionType.GAME, shuffled = true).copy(startingPosition = null, startingTrackId = 5L)
        harness.request(SessionRequest.Start(shuffled))
        harness.emit(GeneratorEvent.Loading(5L))

        harness.request(SessionRequest.SetShuffled(false))

        assertFalse(harness.playback().skipForwardAllowed, "track 5 is now the last")
        harness.release()
    }

    @Test
    fun `skip-forward follows the current track when it is moved to the end`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        assertTrue(harness.playback().skipForwardAllowed)

        harness.request(SessionRequest.Reorder(fromIndex = 0, toIndex = 2))

        assertFalse(harness.playback().skipForwardAllowed)
        harness.release()
    }

    /** The generator, the queue position and the highlighted slot all name [trackId]. */
    private suspend fun DirectorHarness.assertOnTrack(trackId: Long) {
        assertEquals(trackId, generator.startTrackCalls.last(), "the track the generator was given")
        assertEquals(trackId, setlist()[currentPosition()!!], "the queue position")
        assertEquals(listOf(trackId), activeTrackIds(), "the highlighted slot")
    }

    private fun TestScope.slowGenerator(): Pair<DirectorHarness, CompletableDeferred<Unit>> {
        val stopping = CompletableDeferred<Unit>()
        return DirectorHarness(this, wrapGenerator = { SlowStopGenerator(it, stopping) }) to stopping
    }

    private fun TestScope.slowSpeaker(): Pair<DirectorHarness, LoopSpeaker> {
        lateinit var loop: LoopSpeaker
        val harness = DirectorHarness(this, wrapSpeaker = { fake -> LoopSpeaker(fake).also { loop = it } })
        return harness to loop
    }

    private class SlowStopGenerator(
        private val fake: FakeGenerator,
        private val stopping: CompletableDeferred<Unit>,
    ) : Generator by fake {
        override suspend fun stop() {
            fake.stop()
            stopping.await()
        }
    }

    private class LoggingGenerator(
        private val fake: FakeGenerator,
        private val calls: MutableList<String>,
    ) : Generator by fake {
        override suspend fun startTrack(trackId: Long) {
            calls += "start $trackId"
            fake.startTrack(trackId)
        }

        override suspend fun stop() {
            calls += "stop"
            fake.stop()
        }
    }

    /** A speaker with the real one's consume loop: play does nothing while the loop is still there,
     *  and stopping the loop takes until [finishStopping]. */
    private class LoopSpeaker(private val fake: FakeSpeaker) : Speaker by fake {
        private val stopping = CompletableDeferred<Unit>()
        var isRunning = false
            private set

        fun finishStopping() = stopping.complete(Unit)

        override fun play() {
            fake.play()
            isRunning = true
        }

        override suspend fun pause() {
            fake.pause()
            endLoop()
        }

        override suspend fun stop() {
            fake.stop()
            endLoop()
        }

        private suspend fun endLoop() {
            if (isRunning) stopping.await()
            isRunning = false
        }
    }
}
