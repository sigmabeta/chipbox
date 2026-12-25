package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.GeneratorEvent

/** How long the generator may be silent: longer while it opens a track than once it has it open. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorStallTest {

    @Test
    fun `a track that takes long to open is not a stall`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L))))
        harness.emit(GeneratorEvent.Loading(1L))

        advanceTimeBy(14_900L)
        harness.emit(GeneratorEvent.Emitting(producedMs = 100L, trackId = 1L))
        runCurrent()

        assertEquals(listOf(1L), harness.generator.startTrackCalls)
        assertTrue(harness.errors.isEmpty())
        harness.release()
    }

    @Test
    fun `the next track taking long to open is not a stall either`() = runTest {
        val harness = DirectorHarness(this)
        harness.startPlaying(1L, 2L, 3L)
        harness.emit(GeneratorEvent.TrackChange)
        harness.emit(GeneratorEvent.Loading(2L))

        advanceTimeBy(14_900L)
        runCurrent()

        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        assertTrue(harness.errors.isEmpty())
        harness.release()
    }

    @Test
    fun `a track that never opens is a stall after 15 seconds`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L))))
        harness.emit(GeneratorEvent.Loading(1L))

        advanceTimeBy(14_999L)
        runCurrent()
        assertEquals(listOf(1L), harness.generator.startTrackCalls)
        advanceTimeBy(1L)
        runCurrent()

        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        assertEquals(listOf(PlaybackErrorReason.STALLED), harness.errors.map { it.error.reason })
        harness.release()
    }

    @Test
    fun `an open track whose render makes no progress is a stall after 5 seconds`() = runTest {
        val harness = DirectorHarness(this)
        harness.request(SessionRequest.Start(setlistSession(listOf(1L, 2L))))
        harness.emit(GeneratorEvent.Loading(1L))
        advanceTimeBy(8_000L)

        // As the generator reports it while it waits for a render that is stuck.
        repeat(49) {
            harness.emit(GeneratorEvent.Rendering(cachedMs = 0L))
            advanceTimeBy(100L)
        }
        assertEquals(listOf(1L), harness.generator.startTrackCalls)
        advanceTimeBy(100L)
        runCurrent()

        assertEquals(listOf(1L, 2L), harness.generator.startTrackCalls)
        harness.release()
    }
}
