package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.generator.fake.FakeGenerator
import net.sigmabeta.chipbox.player.speaker.Speaker
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.chipbox.player.speaker.fake.FakeSpeaker

/**
 * Leaving a track: closing its source can take seconds (a sleeping network drive, a busy worker), and
 * what the old render and the old output still report must not be taken for the new track's.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorHandOverTest {

    // ---- while the old source closes ----

    @Test
    fun `a pause while the old source closes shows and silences at once and holds`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)

        harness.request(SessionRequest.Pause)

        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(1, harness.speaker.pauseCalls)
        assertEquals(listOf(1L), harness.generator.startTrackCalls, "the old source is still open")

        closing.complete(Unit)
        harness.load(2L)
        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `a stop while the old source closes shows and silences at once and holds`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)

        harness.request(SessionRequest.Stop)

        assertEquals(PlayerState.STOPPED, harness.state())
        assertEquals(1, harness.speaker.stopCalls)

        closing.complete(Unit)
        assertEquals(PlayerState.STOPPED, harness.state())
        assertEquals(listOf(1L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `a pause while a new session waits for the old source shows at once and holds`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L)
        harness.request(SessionRequest.Start(setlistSession(listOf(5L))))

        harness.request(SessionRequest.Pause)
        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(1, harness.speaker.pauseCalls)

        closing.complete(Unit)
        harness.load(5L)
        assertEquals(PlayerState.PAUSED, harness.state())
        assertEquals(5L, harness.metadataTrackId())
        harness.release()
    }

    @Test
    fun `a stop is not held up by its own source closing`() = runTest {
        val (harness, _) = slowGenerator()
        harness.startPlaying(1L)

        harness.request(SessionRequest.Stop)

        assertEquals(PlayerState.STOPPED, harness.state())
        harness.release()
    }

    @Test
    fun `two skips while the old source closes load only the last track`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L, 2L, 3L)

        harness.request(SessionRequest.SkipForward)
        harness.request(SessionRequest.SkipForward)
        closing.complete(Unit)

        assertEquals(listOf(1L, 3L), harness.generator.startTrackCalls)
        assertEquals(2, harness.currentPosition())
        harness.release()
    }

    @Test
    fun `a restore after a stop waits for the old source to close`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L)
        harness.request(SessionRequest.Stop)

        harness.request(SessionRequest.Restore(setlistSession(listOf(2L)), positionMs = 30_000L))
        assertEquals(listOf(1L), harness.generator.startTrackCalls)

        closing.complete(Unit)
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `play while the old source closes does not start a second loop`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)

        harness.request(SessionRequest.Play)

        assertEquals(0, harness.generator.playCalls, "starting the track starts the loop")
        closing.complete(Unit)
        harness.load(2L)
        harness.emit(SpeakerEvent.Playing(0L))
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `a source that takes long to close is not the next track's stall`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L, 2L, 3L)
        harness.request(SessionRequest.SkipForward)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Play)

        harness.scheduler.advanceTimeBy(10_000L)
        closing.complete(Unit)

        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        assertTrue(harness.errors.isEmpty())
        harness.release()
    }

    // ---- a source that never closes ----

    @Test
    fun `a source that never closes is a playback error and nothing is opened before it closes`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        harness.scheduler.advanceTimeBy(14_900L)
        assertTrue(harness.errors.isEmpty(), "a slow drive is still given time")

        harness.scheduler.advanceTimeBy(200L)
        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(PlaybackErrorReason.STALLED, harness.playback().error?.reason)
        assertEquals(listOf(null), harness.errors.map { it.track?.id }, "track 2 was never tried")
        assertEquals(1, harness.speaker.stopCalls)

        closing.complete(Unit)
        assertEquals(listOf(1L), harness.generator.startTrackCalls, "the user hasn't asked for it again")
        harness.request(SessionRequest.Play)
        harness.load(2L)
        harness.emit(SpeakerEvent.Playing(0L))
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `a file that hangs is one error and only about its own track`() = runTest {
        val (harness, _) = slowGenerator()
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(2L))

        // The generator is stuck opening track 2, so it can't be stopped either.
        harness.scheduler.advanceTimeBy(40_000L)

        assertEquals(listOf(2L), harness.errors.map { it.track?.id })
        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `a file that hangs after the user moved on from a failure is reported`() = runTest {
        var hangs = false
        val harness = DirectorHarness(
            scope = this,
            wrapGenerator = { fake ->
                object : Generator by fake {
                    override suspend fun stop() = if (hangs) awaitCancellation() else fake.stop()
                }
            },
        )
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.Error("bad file"))
        assertEquals(listOf(1L), harness.errors.map { it.track?.id })
        harness.emit(GeneratorEvent.Loading(2L))

        hangs = true
        harness.request(SessionRequest.SkipForward)
        harness.scheduler.advanceTimeBy(20_000L)

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(1L, null), harness.errors.map { it.track?.id })
        harness.release()
    }

    @Test
    fun `play while the source still doesn't close waits for it again`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        harness.scheduler.advanceTimeBy(15_100L)

        harness.request(SessionRequest.Play)
        assertEquals(null, harness.playback().error)
        harness.scheduler.advanceTimeBy(15_100L)
        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(2, harness.errors.size)
        assertEquals(listOf(1L), harness.generator.startTrackCalls)

        harness.request(SessionRequest.Play)
        closing.complete(Unit)
        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        harness.release()
    }

    @Test
    fun `a stop while the source doesn't close stays a stop`() = runTest {
        val (harness, _) = slowGenerator()
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)
        harness.request(SessionRequest.Stop)

        harness.scheduler.advanceTimeBy(20_000L)

        assertEquals(PlayerState.STOPPED, harness.state())
        assertTrue(harness.errors.isEmpty())
        harness.release()
    }

    @Test
    fun `a skip just as the wait for a source runs out gets its own full wait`() = runTest {
        val closing = CompletableDeferred<Unit>()
        val harness = queueingHarness { SlowStopGenerator(it, closing) }
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L, 3L))))
        runCurrent()
        harness.request(SessionRequest.SkipForward)
        runCurrent()

        harness.scheduler.advanceTimeBy(15_000L)
        harness.request(SessionRequest.SkipForward)
        runCurrent()
        val errorsAtTheLimit = harness.errors.size
        harness.scheduler.advanceTimeBy(10_000L)
        assertEquals(errorsAtTheLimit, harness.errors.size, "the later skip has 5 seconds left")
        closing.complete(Unit)
        runCurrent()

        assertEquals(listOf(1L, 3L), harness.generator.startTrackCalls)
        assertEquals(2, harness.currentPosition())
        harness.release()
    }

    @Test
    fun `a source that never closes after its track ended isn't the next track's failure`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        // The generator reports the next track as loading only once it has closed this one.
        harness.emit(GeneratorEvent.TrackChange)
        harness.scheduler.advanceTimeBy(14_900L)
        assertTrue(harness.errors.isEmpty(), "a slow drive is still given time")

        harness.scheduler.advanceTimeBy(200L)

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(PlaybackErrorReason.STALLED), harness.errors.map { it.error.reason })
        assertEquals(listOf(null), harness.errors.map { it.track?.id }, "track 2 was never tried")
        assertEquals(1, harness.generator.stopCalls, "play has to wait for the source")
        harness.request(SessionRequest.Play)
        harness.assertOnTrack(2L)
        harness.release()
    }

    // ---- a track that loads before the speaker is cut over ----

    @Test
    fun `a skip plays a track that loads at once from its first buffer`() = runTest {
        assertEquals(listOf(2L to 0L, 2L to 2_048L), playedAfterSkip(1L, 2L))
    }

    @Test
    fun `a skip to another copy of the track plays none of the old one`() = runTest {
        assertEquals(listOf(1L to 0L, 1L to 2_048L), playedAfterSkip(1L, 1L))
    }

    /** What is played after a skip in [ids], when the next track loads while the speaker is still writing
     *  a buffer of the first and has another one queued. */
    private suspend fun TestScope.playedAfterSkip(vararg ids: Long): List<Pair<Long, Long>> {
        val buffers = QueuedBuffers()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val speaker = PlayingSpeaker(buffers, dispatcher, positionMs = 0L)
        val harness = queueingHarness(wrapSpeaker = { speaker }) { fake ->
            object : Generator by fake {
                override suspend fun startTrack(trackId: Long) {
                    fake.startTrack(trackId)
                    buffers.queue(trackId, frameIndex = 0L)
                    buffers.queue(trackId, frameIndex = 2_048L)
                }
            }
        }
        harness.request(SessionRequest.Start(setlistSession(ids.toList())))
        runCurrent()
        harness.load(ids.first())
        runCurrent()
        val writing = CompletableDeferred<Unit>()
        buffers.writing = writing
        buffers.queue(ids.first(), frameIndex = 4_096L)
        buffers.queue(ids.first(), frameIndex = 6_144L)
        runCurrent()
        speaker.played.clear()

        harness.request(SessionRequest.SkipForward)
        runCurrent()
        writing.complete(Unit)
        runCurrent()

        harness.release()
        speaker.release()
        return speaker.played
    }

    // ---- what the old render still reports, on a dispatcher that queues as the real one does ----

    @Test
    fun `an error the old render reports as it is stopped does not skip the new track`() = runTest {
        val harness = queueingHarness { LastWordsGenerator(it, GeneratorEvent.Error("the old track failed")) }
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L, 3L))))
        runCurrent()

        harness.request(SessionRequest.SkipForward)
        runCurrent()

        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        assertEquals(1, harness.currentPosition())
        assertTrue(harness.errors.isEmpty())
        harness.release()
    }

    @Test
    fun `a buffer the old render reports as it is stopped does not count as the new one's`() = runTest {
        val lastWords = GeneratorEvent.Emitting(producedMs = 50_000L, trackId = 1L)
        val harness = queueingHarness { LastWordsGenerator(it, lastWords) }
        harness.request(SessionRequest.Start(setlistSession(listOf(1L))))
        runCurrent()

        // The same track again, so the track id alone can't tell the two renders apart.
        harness.request(SessionRequest.Start(setlistSession(listOf(1L))))
        runCurrent()

        assertEquals(0L, harness.playback().generatorProducedMs)
        harness.release()
    }

    @Test
    fun `one failure reported twice is one error and one skip`() = runTest {
        val harness = queueingHarness { it }
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L, 3L))))
        runCurrent()

        harness.emit(GeneratorEvent.Error("emulator crashed"))
        harness.emit(GeneratorEvent.Error("emulator crashed"))
        runCurrent()

        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        assertEquals(listOf(1L), harness.errors.map { it.track?.id })
        harness.release()
    }

    @Test
    fun `after an error skip the position is the new track's while the old one is still heard`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L, 2L)
        harness.speaker.currentPositionMsValue = 45_000L
        harness.emit(SpeakerEvent.Playing(45_000L))

        harness.emit(GeneratorEvent.Error("emulator crashed"))
        harness.emit(SpeakerEvent.Playing(45_000L))
        assertEquals(0L, harness.playback().position)

        closing.complete(Unit)
        harness.load(2L)
        assertEquals(0L, harness.playback().position)
        harness.release()
    }

    @Test
    fun `the track after a cold start's failure is on screen though it is paused and sought first`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L))))
        harness.emit(GeneratorEvent.Loading(1L))
        harness.emit(GeneratorEvent.Error("emulator crashed"))
        harness.load(2L)

        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Seek(30_000L))
        harness.request(SessionRequest.Play)
        harness.emit(SpeakerEvent.Playing(30_000L))

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(2L, harness.metadataTrackId())
        harness.release()
    }

    // ---- what the old output still reports ----

    @Test
    fun `the old output failing does not end the track being skipped to`() = runTest {
        val (harness, closing) = slowGenerator()
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)

        harness.emit(SpeakerEvent.Error("the output stalled"))
        closing.complete(Unit)
        harness.load(2L)
        harness.emit(SpeakerEvent.TrackChange(2L))
        harness.emit(SpeakerEvent.Playing(0L))

        assertEquals(PlayerState.PLAYING, harness.state())
        assertEquals(2L, harness.metadataTrackId())
        assertTrue(harness.errors.isEmpty())
        assertEquals(1, harness.speaker.stopCalls, "the failed output is closed, so the next one is fresh")
        assertEquals(listOf(2L), harness.speaker.switchToCalls)
        harness.release()
    }

    @Test
    fun `the old output failing as the speaker leaves it does not end the new track either`() = runTest {
        val harness = queueingHarness(wrapSpeaker = { LastWordsSpeaker(it) }) { it }
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L))))
        runCurrent()
        harness.emit(GeneratorEvent.Loading(1L))
        runCurrent()

        harness.request(SessionRequest.SkipForward)
        runCurrent()

        assertTrue(harness.errors.isEmpty())
        assertEquals(1, harness.speaker.stopCalls)
        assertEquals(listOf(2L, 2L), harness.speaker.switchToCalls, "the track is cut over to the reset output")
        harness.release()
    }

    @Test
    fun `the new output failing still ends the session`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L)
        harness.request(SessionRequest.SkipForward)

        harness.emit(SpeakerEvent.Error("the output stalled"))

        assertEquals(PlayerState.ERROR, harness.state())
        assertEquals(listOf(PlaybackErrorReason.AUDIO_OUTPUT_FAILED), harness.errors.map { it.error.reason })
        harness.release()
    }

    private fun TestScope.slowGenerator(): Pair<DirectorHarness, CompletableDeferred<Unit>> {
        val closing = CompletableDeferred<Unit>()
        return DirectorHarness(this, wrapGenerator = { SlowStopGenerator(it, closing) }) to closing
    }

    private fun TestScope.queueingHarness(
        wrapSpeaker: (FakeSpeaker) -> Speaker = { it },
        wrapGenerator: (FakeGenerator) -> Generator,
    ): DirectorHarness {
        val harness = DirectorHarness(
            scope = this,
            queueingDispatcher = StandardTestDispatcher(testScheduler),
            wrapGenerator = wrapGenerator,
            wrapSpeaker = wrapSpeaker,
        )
        runCurrent()
        return harness
    }

    private class SlowStopGenerator(
        private val fake: FakeGenerator,
        private val closing: CompletableDeferred<Unit>,
    ) : Generator by fake {
        override suspend fun stop() {
            fake.stop()
            closing.await()
        }
    }

    /** Reports [event] just before its loop ends, too late for the director to see it before stop returns. */
    private class LastWordsGenerator(
        private val fake: FakeGenerator,
        private val event: GeneratorEvent,
    ) : Generator by fake {
        override suspend fun stop() {
            fake.stop()
            fake.emit(event)
        }
    }

    /** Fails once, while it is being cut over to its first track. */
    private class LastWordsSpeaker(private val fake: FakeSpeaker) : Speaker by fake {
        override suspend fun switchTo(trackId: Long) {
            if (fake.switchToCalls.isEmpty()) fake.emit(SpeakerEvent.Error("the output stalled"))
            yield() // as the real one does, waiting for its loop to end
            fake.switchTo(trackId)
        }
    }
}
