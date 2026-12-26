package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.BaseSpeaker
import net.sigmabeta.chipbox.player.speaker.SpeakerErrorCause
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.sage.logging.BluntHatchet

/** Play after the browser blocked audio goes on from where the track was, unlike after a failure. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorBlockedAudioTest {

    @Test
    fun `play after a paused track was blocked goes on from there`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Play)

        harness.block(HEARD_MS)
        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(HEARD_MS, harness.playback().position)
        harness.playAgain(1L)

        assertEquals(listOf(HEARD_MS), harness.generator.seekCalls)
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.assertOnTrack(1L)
        harness.release()
    }

    @Test
    fun `any other failure of the output starts the track over`() = runTest {
        val harness = playingAt(HEARD_MS)

        harness.speaker.currentPositionMsValue = 0L
        harness.emit(SpeakerEvent.Error("Audio output failed: it stopped playing"))
        harness.playAgain(1L)

        assertEquals(emptyList(), harness.generator.seekCalls)
        assertEquals(0L, harness.playback().position)
        harness.release()
    }

    @Test
    fun `a seek after any other failure starts nothing`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.emit(SpeakerEvent.Error("Audio output failed: it stopped playing"))

        harness.request(SessionRequest.Seek(50_000L))
        assertEquals(0, harness.speaker.seekCalls, "a speaker seek starts the consume loop")
        assertEquals(PlayerState.ERROR, harness.state())
        harness.playAgain(1L)

        assertEquals(emptyList(), harness.generator.seekCalls, "play starts the track over")
        harness.release()
    }

    @Test
    fun `a failure after a block that play got past starts the track over`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.block(HEARD_MS)
        harness.playAgain(1L)

        harness.emit(SpeakerEvent.Error("Audio output failed: it stopped playing"))
        harness.playAgain(1L)

        assertEquals(listOf(HEARD_MS), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `play that is blocked again keeps the position`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.block(HEARD_MS)

        repeat(2) {
            harness.request(SessionRequest.Play)
            harness.load(1L)
            // Nothing was heard since the output was torn down, so its clock is at 0.
            harness.block(0L)
            assertEquals(HEARD_MS, harness.playback().position)
        }
        harness.request(SessionRequest.Play)
        harness.block(0L)
        harness.playAgain(1L)

        assertEquals(listOf(HEARD_MS, HEARD_MS, HEARD_MS), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a seek that wasn't heard yet wins over what was`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Seek(50_000L))
        harness.request(SessionRequest.Play)

        harness.block(HEARD_MS)
        harness.playAgain(1L)

        assertEquals(listOf(50_000L, 50_000L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a seek after the block moves where play goes on`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.block(HEARD_MS)
        harness.request(SessionRequest.Seek(50_000L))
        assertEquals(50_000L, harness.playback().position)
        harness.playAgain(1L)

        assertEquals(listOf(50_000L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a restored track that is blocked keeps the saved offset`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L, 2L)), HEARD_MS))
        harness.load(1L)
        harness.request(SessionRequest.Play)
        harness.block(0L)
        harness.playAgain(1L)

        assertEquals(listOf(HEARD_MS, HEARD_MS), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `the track being heard goes on though the generator was past it`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.block(HEARD_MS)
        harness.playAgain(1L)

        assertEquals(listOf(HEARD_MS), harness.generator.seekCalls)
        harness.assertOnTrack(1L)
        harness.release()
    }

    @Test
    fun `the end of the last track goes on too`() = runTest {
        val harness = playingAt(HEARD_MS, 1L)
        harness.emit(GeneratorEvent.TrackChange)
        assertEquals(PlayerState.ENDING, harness.state())

        harness.block(HEARD_MS)
        harness.playAgain(1L)

        assertEquals(listOf(HEARD_MS), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a repeated track goes on in the round being heard`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.request(SessionRequest.SetRepeatMode(RepeatMode.ONE))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(1L)

        harness.block(HEARD_MS)
        harness.playAgain(1L)

        assertEquals(listOf(HEARD_MS), harness.generator.seekCalls)
        harness.assertOnTrack(1L)
        harness.release()
    }

    @Test
    fun `shuffling after the block keeps the track and the position`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.block(HEARD_MS)
        harness.request(SessionRequest.SetShuffled(true))
        harness.playAgain(1L)

        assertEquals(listOf(HEARD_MS), harness.generator.seekCalls)
        harness.assertOnTrack(1L)
        harness.release()
    }

    @Test
    fun `next after the block starts from the top`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.block(HEARD_MS)
        harness.request(SessionRequest.SkipForward)
        harness.load(2L)

        assertEquals(emptyList(), harness.generator.seekCalls)
        harness.assertOnTrack(2L)
        harness.release()
    }

    @Test
    fun `previous after the block starts from the top`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.block(HEARD_MS)
        harness.request(SessionRequest.SkipBack)
        assertEquals(0L, harness.playback().position)
        harness.playAgain(1L)

        assertEquals(listOf(0L), harness.generator.seekCalls)
        harness.assertOnTrack(1L)
        harness.release()
    }

    @Test
    fun `picking the track again after the block starts from the top`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.block(HEARD_MS)
        harness.request(SessionRequest.PlayPosition(0))
        harness.load(1L)

        assertEquals(emptyList(), harness.generator.seekCalls)
        harness.assertOnTrack(1L)
        harness.release()
    }

    @Test
    fun `picking the track after it was blocked twice starts from the top too`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.block(HEARD_MS)
        harness.request(SessionRequest.Play)
        // Before the track had loaded, so the offset was never sought to.
        harness.block(0L)
        harness.request(SessionRequest.PlayPosition(0))
        harness.load(1L)

        assertEquals(emptyList(), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `picking a track that failed to load keeps the seek made meanwhile`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Start(setlistSession(listOf(1L))))
        harness.emit(GeneratorEvent.Loading(1L))
        harness.request(SessionRequest.Seek(50_000L))
        harness.emit(GeneratorEvent.Error("drive is asleep"))
        assertEquals(PlayerState.ERROR, harness.state())

        harness.request(SessionRequest.PlayPosition(0))
        harness.load(1L)

        assertEquals(listOf(50_000L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `picking the track keeps a seek made after the block`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.block(HEARD_MS)
        harness.request(SessionRequest.Seek(50_000L))
        harness.request(SessionRequest.PlayPosition(0))
        harness.load(1L)

        assertEquals(listOf(50_000L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `picking a restored track that was blocked keeps the saved offset`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L, 2L)), HEARD_MS))
        harness.load(1L)
        harness.request(SessionRequest.Play)
        harness.block(0L)
        harness.request(SessionRequest.PlayPosition(0))
        harness.load(1L)

        assertEquals(listOf(HEARD_MS, HEARD_MS), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a new queue or a stop after the block starts from the top`() = runTest {
        val harness = playingAt(HEARD_MS)
        harness.block(HEARD_MS)
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 3L))))
        harness.load(1L)
        harness.emit(SpeakerEvent.Playing(HEARD_MS))
        harness.block(HEARD_MS)
        harness.request(SessionRequest.Stop)
        harness.playAgain(1L)

        assertEquals(emptyList(), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a block while a track plays out before another than was rendered is one error on that track`() = runTest {
        val speaker = BlockableSpeaker(this)
        val harness = DirectorHarness(this, wrapSpeaker = { speaker })
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L, 3L))))
        harness.load(1L)
        speaker.buffers.queue(trackId = 1L, frameIndex = 0L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)
        harness.request(SessionRequest.Reorder(fromIndex = 2, toIndex = 1))
        speaker.buffers.queue(trackId = 2L, frameIndex = 0L)
        harness.scheduler.advanceTimeBy(100L)
        assertEquals(PlayerState.ENDING, harness.state())

        speaker.isReady.value = false
        harness.scheduler.advanceTimeBy(60_000L)

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(1L), harness.errors.map { it.track?.id })
        assertEquals(HEARD_MS, harness.playback().position)
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        assertEquals(listOf(1L), speaker.played)

        speaker.isReady.value = true
        harness.request(SessionRequest.Play)
        harness.load(1L)
        speaker.buffers.queue(trackId = 1L, frameIndex = 44_100L * 30)
        assertEquals(listOf(HEARD_MS), harness.generator.seekCalls)
        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(listOf(1L, 1L), speaker.played)
        assertEquals(1, harness.errors.size)
        harness.assertOnTrack(1L)
        harness.release()
        speaker.release()
    }

    /** The real consume loop over an output that still holds audio when the browser blocks it. */
    private class BlockableSpeaker(
        scope: TestScope,
        val buffers: QueuedBuffers = QueuedBuffers(),
    ) : BaseSpeaker(
        buffers,
        BluntHatchet(),
        UnconfinedTestDispatcher(scope.testScheduler),
        scope.testScheduler.timeSource,
    ) {
        val isReady = MutableStateFlow(true)
        val played = mutableListOf<Long>()
        private var holdsAudio = false

        override fun isSinkReady(): Boolean = isReady.value

        override suspend fun awaitSinkReady(): Boolean {
            val ready = withTimeoutOrNull(3_000L) { isReady.first { it } } != null
            if (!ready) emitBlocked("Audio output stalled")
            return ready
        }

        override fun readSinkPositionMs(): Long = HEARD_MS

        override fun hasAudioToPlay(): Boolean = holdsAudio

        override fun onAudioReceived(audio: AudioBuffer) {
            played += audio.trackId
            holdsAudio = true
        }

        override fun teardown() {
            holdsAudio = false
        }
    }

    private suspend fun TestScope.playingAt(positionMs: Long, vararg ids: Long = longArrayOf(1L, 2L, 3L)) =
        DirectorHarness(this).also {
            it.startPlaying(*ids)
            it.speaker.currentPositionMsValue = positionMs
            it.emit(SpeakerEvent.Playing(positionMs))
        }

    /** The browser keeps the output suspended, with [positionMs] of the track heard. */
    private suspend fun DirectorHarness.block(positionMs: Long) {
        // The teardown that follows resets the speaker's clock.
        speaker.currentPositionMsValue = 0L
        emit(SpeakerEvent.Error("Audio output stalled", SpeakerErrorCause.Blocked(positionMs)))
    }

    /** Play, with the browser letting it: [trackId] is loaded and heard. */
    private suspend fun DirectorHarness.playAgain(trackId: Long) {
        request(SessionRequest.Play)
        load(trackId)
        emit(SpeakerEvent.Playing(speaker.currentPositionMsValue))
    }

    private companion object {
        const val HEARD_MS = 30_000L
    }
}
