package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.SpeakerErrorCause
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/** The shown track has the length of the play being heard, which can change while it plays. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorLiveLengthTest {

    @Test
    fun `a new length is shown once and not for each buffer`() = runTest {
        val (harness, shown) = playing(1L)

        harness.hear(1L, LIBRARY_MS)
        assertEquals(listOf(1L to LIBRARY_MS), shown)
        harness.hear(1L, FOUND_MS)
        harness.hear(1L, FOUND_MS)

        assertEquals(listOf(1L to LIBRARY_MS, 1L to FOUND_MS), shown)
        assertEquals(PlayerState.PLAYING, harness.state())
        harness.release()
    }

    @Test
    fun `a speaker that doesn't say the length changes nothing`() = runTest {
        val (harness, shown) = playing(1L)

        harness.emit(SpeakerEvent.Playing(1_000L))
        harness.emit(SpeakerEvent.Playing(1_000L, trackId = 1L))

        assertEquals(listOf(1L to LIBRARY_MS), shown)
        harness.release()
    }

    @Test
    fun `a track rendered ahead with another length doesn't change the one heard`() = runTest {
        val (harness, shown) = playing(1L, 2L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(2L)

        harness.hear(1L, OTHER_MS)
        harness.emit(SpeakerEvent.TrackChange(2L))
        assertEquals(listOf(1L to LIBRARY_MS, 1L to OTHER_MS, 2L to LIBRARY_MS), shown)
        harness.hear(2L, FOUND_MS)

        assertEquals(2L to FOUND_MS, shown.last())
        harness.release()
    }

    @Test
    fun `what is still played of the track before a skip is ignored`() = runTest {
        // The next slot holds the same track or another one, and the old source takes its time to close.
        for (next in listOf(1L, 2L)) {
            val closing = CompletableDeferred<Unit>()
            val (harness, shown) = playing(1L, next, closing = closing)
            harness.request(SessionRequest.SkipForward)

            harness.hear(1L, FOUND_MS)
            assertEquals(listOf(1L to LIBRARY_MS), shown, "before the old source closed")
            closing.complete(Unit)
            harness.hear(1L, FOUND_MS)
            assertEquals(listOf(1L to LIBRARY_MS), shown, "before the new track loaded")

            harness.load(next)
            harness.emit(SpeakerEvent.TrackChange(next))
            harness.hear(next, OTHER_MS)
            assertEquals(next to OTHER_MS, shown.last())
            assertEquals(false, shown.any { it.second == FOUND_MS })
            harness.release()
        }
    }

    @Test
    fun `a repeat is shown with the length that play has`() = runTest {
        val (harness, shown) = playing(1L)
        harness.request(SessionRequest.SetRepeatMode(RepeatMode.ONE))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(1L)
        harness.hear(1L, LIBRARY_MS)
        assertEquals(listOf(1L to LIBRARY_MS), shown, "the repeat is only rendered ahead")

        harness.emit(SpeakerEvent.TrackChange(1L))
        harness.hear(1L, FOUND_MS)
        harness.hear(1L, FOUND_MS)

        assertEquals(listOf(1L to LIBRARY_MS, 1L to FOUND_MS), shown)
        harness.release()
    }

    @Test
    fun `a repeat that goes back to the first length is shown so`() = runTest {
        val (harness, shown) = playing(1L)
        harness.request(SessionRequest.SetRepeatMode(RepeatMode.ONE))
        harness.hear(1L, FOUND_MS)
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(1L)
        harness.emit(SpeakerEvent.TrackChange(1L))
        harness.hear(1L, LIBRARY_MS)

        assertEquals(listOf(LIBRARY_MS, FOUND_MS, LIBRARY_MS), shown.map { it.second })
        harness.release()
    }

    @Test
    fun `the start of a repeat that was dropped doesn't change the length`() = runTest {
        val (harness, shown) = playing(1L, 2L)
        harness.request(SessionRequest.SetRepeatMode(RepeatMode.ONE))
        harness.emit(GeneratorEvent.TrackChange)
        harness.load(1L)
        harness.request(SessionRequest.SetRepeatMode(RepeatMode.OFF))

        // It was at the output already when the queue changed.
        harness.emit(SpeakerEvent.TrackChange(1L))
        harness.hear(1L, FOUND_MS)
        assertEquals(listOf(1L to LIBRARY_MS), shown)

        harness.emit(SpeakerEvent.Buffering(0L))
        harness.load(2L)
        harness.emit(SpeakerEvent.TrackChange(2L))
        harness.hear(2L, FOUND_MS)
        assertEquals(2L to FOUND_MS, shown.last())
        harness.release()
    }

    @Test
    fun `a track read after its length was heard is shown with that length`() = runTest {
        val library = ScriptedLibrary()
        val harness = DirectorHarness(this, library)
        val shown = lengthsShownBy(harness)
        val read = CompletableDeferred<Unit>()
        library.onGetTrack = { id ->
            read.await()
            trackOf(id, FOUND_MS)
        }
        harness.startPlaying(1L)

        // This play still has the old length, which the library doesn't know any more.
        harness.hear(1L, LIBRARY_MS)
        assertEquals(emptyList(), shown)
        read.complete(Unit)

        assertEquals(listOf(1L to LIBRARY_MS), shown)
        harness.release()
    }

    @Test
    fun `the length heard of one track isn't given to the next one read`() = runTest {
        val (harness, shown) = playing(1L, 2L)
        harness.hear(1L, FOUND_MS)
        harness.request(SessionRequest.SkipForward)
        harness.request(SessionRequest.Stop)

        assertEquals(listOf(1L to LIBRARY_MS, 1L to FOUND_MS, 2L to LIBRARY_MS), shown)
        harness.release()
    }

    @Test
    fun `a length found while paused is shown once playback goes on`() = runTest {
        val (harness, shown) = playing(1L)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Play)
        harness.hear(1L, LIBRARY_MS)
        harness.hear(1L, FOUND_MS)

        assertEquals(listOf(1L to LIBRARY_MS, 1L to FOUND_MS), shown)
        harness.release()
    }

    // ---- offsets from when the track was longer ----

    @Test
    fun `a restored offset past the end starts the track from its beginning`() = runTest {
        for (playFirst in listOf(false, true)) {
            val harness = DirectorHarness(this)
            harness.shortenTo(FOUND_MS)
            harness.request(SessionRequest.Restore(setlistSession(listOf(1L, 2L)), positionMs = 100_000L))
            if (playFirst) harness.request(SessionRequest.Play)
            harness.load(1L)
            if (!playFirst) harness.request(SessionRequest.Play)

            assertEquals(listOf(0L), harness.generator.seekCalls)
            assertEquals(0L, harness.playback().position)
            harness.emit(SpeakerEvent.TrackChange(1L))
            harness.hear(1L, FOUND_MS)
            assertEquals(PlayerState.PLAYING, harness.state())
            harness.assertOnTrack(1L)
            harness.release()
        }
    }

    @Test
    fun `an offset sought while paused starts the track over if it was inside what was shown`() = runTest {
        val (harness) = playing(1L, 2L)
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Seek(LIBRARY_MS - 1L))
        harness.shortenTo(FOUND_MS)
        harness.request(SessionRequest.Play)

        assertEquals(listOf(0L), harness.generator.seekCalls)
        assertEquals(0L, harness.playback().position)
        harness.release()
    }

    @Test
    fun `a seek to the shown end goes on in the next track as before`() = runTest {
        val (harness) = playing(1L, 2L)
        harness.generator.trackEndMs = LIBRARY_MS
        harness.request(SessionRequest.Seek(LIBRARY_MS))
        harness.request(SessionRequest.Pause)
        harness.request(SessionRequest.Seek(LIBRARY_MS))
        harness.request(SessionRequest.Play)

        assertEquals(listOf(LIBRARY_MS, LIBRARY_MS), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a seek that loads the track again starts it over when it is shorter now`() = runTest {
        for (paused in listOf(false, true)) {
            val (harness) = playing(1L, 2L)
            if (paused) harness.request(SessionRequest.Pause)
            harness.emit(GeneratorEvent.TrackChange)
            harness.load(2L)
            harness.request(SessionRequest.Seek(LIBRARY_MS - 1L))
            if (paused) harness.request(SessionRequest.Play)

            // The library has the new length by now, and so has the source that is opened.
            harness.shortenTo(FOUND_MS)
            harness.load(1L)

            assertEquals(listOf(0L), harness.generator.seekCalls, "paused $paused")
            harness.assertOnTrack(1L)
            harness.release()
        }
    }

    @Test
    fun `a position the browser blocked starts the track over only if that got shorter`() = runTest {
        // Heard at 50 s, or sought to that but not heard yet.
        for ((isShorter, expected) in listOf(true to 0L, false to 50_000L)) {
            for (isHeard in listOf(true, false)) {
                val (harness) = playing(1L, 2L)
                if (isHeard) harness.hear(1L, LIBRARY_MS) else harness.request(SessionRequest.Seek(50_000L))
                harness.block(atMs = 50_000L)
                harness.generator.seekCalls.clear()
                if (isShorter) harness.shortenTo(FOUND_MS) else harness.generator.trackEndMs = FOUND_MS
                harness.request(SessionRequest.Play)
                harness.load(1L)

                assertEquals(listOf(expected), harness.generator.seekCalls, "shorter $isShorter, heard $isHeard")
                harness.release()
            }
        }
    }

    @Test
    fun `a seek to the shown end that the browser blocked is still that`() = runTest {
        val (harness) = playing(1L, 2L)
        harness.request(SessionRequest.Seek(LIBRARY_MS))
        harness.block(atMs = 0L)
        harness.generator.seekCalls.clear()
        harness.shortenTo(FOUND_MS)
        harness.request(SessionRequest.Play)
        harness.load(1L)

        assertEquals(listOf(LIBRARY_MS), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a saved position starts a shorter track over also when that first failed after the seek`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L, 2L)), positionMs = 50_000L))
        harness.load(1L)
        harness.request(SessionRequest.Play)
        harness.emit(GeneratorEvent.Error("Render failed."))
        assertEquals(PlayerState.ERROR, harness.state())
        harness.generator.seekCalls.clear()
        harness.shortenTo(FOUND_MS)
        harness.request(SessionRequest.Play)
        harness.load(1L)

        assertEquals(listOf(0L), harness.generator.seekCalls)
        harness.release()
    }

    @Test
    fun `a saved position in the fade that the browser blocked still counts as reached`() = runTest {
        val harness = DirectorHarness(this)
        val inFadeMs = LIBRARY_MS + 1_000L
        harness.request(SessionRequest.Restore(setlistSession(listOf(1L, 2L)), positionMs = inFadeMs))
        harness.load(1L)
        harness.request(SessionRequest.Play)
        harness.block(atMs = 0L)
        assertEquals(listOf(inFadeMs), harness.generator.seekCalls)
        harness.shortenTo(FOUND_MS)
        harness.request(SessionRequest.Play)
        harness.load(1L)

        assertEquals(listOf(inFadeMs, 0L), harness.generator.seekCalls)
        harness.release()
    }

    /** Every track is [lengthMs] long by now. */
    private fun DirectorHarness.shortenTo(lengthMs: Long) {
        generator.trackLengthMs = lengthMs
        generator.trackEndMs = lengthMs
    }

    private suspend fun DirectorHarness.block(atMs: Long) =
        emit(SpeakerEvent.Error("Audio output stalled", SpeakerErrorCause.Blocked(atMs)))

    private suspend fun DirectorHarness.hear(trackId: Long, lengthMs: Long) =
        emit(SpeakerEvent.Playing(1_000L, trackId, lengthMs))

    /** A harness playing the first of [ids], and each track it shows from then on, the first included. */
    private suspend fun TestScope.playing(
        vararg ids: Long,
        closing: CompletableDeferred<Unit> = CompletableDeferred(Unit),
    ): Pair<DirectorHarness, List<Pair<Long, Long>>> {
        val harness = DirectorHarness(
            this,
            wrapGenerator = { fake ->
                object : Generator by fake {
                    override suspend fun stop() {
                        fake.stop()
                        closing.await()
                    }
                }
            },
        )
        val shown = lengthsShownBy(harness)
        harness.startPlaying(*ids)
        return harness to shown
    }

    private fun TestScope.lengthsShownBy(harness: DirectorHarness): List<Pair<Long, Long>> {
        val shown = mutableListOf<Pair<Long, Long>>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            harness.director.metadataState().collect { if (it != null) shown += it.id to it.trackLengthMs }
        }
        return shown
    }

    private companion object {
        /** What [trackOf] gives every track. */
        const val LIBRARY_MS = 60_000L
        const val FOUND_MS = 46_000L
        const val OTHER_MS = 52_000L
    }
}
