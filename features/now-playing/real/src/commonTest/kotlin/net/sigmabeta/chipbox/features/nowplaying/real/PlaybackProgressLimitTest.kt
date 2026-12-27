package net.sigmabeta.chipbox.features.nowplaying.real

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.director.ChipboxPlaybackState
import net.sigmabeta.chipbox.player.director.PlayerState
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackProgressLimitTest {

    private fun playback(
        state: PlayerState,
        position: Long,
        cachedMs: Long = 0L,
        generatorProducedMs: Long = 0L,
    ) = ChipboxPlaybackState(
        state = state,
        position = position,
        generatorProducedMs = generatorProducedMs,
        playbackSpeed = 1.0f,
        skipForwardAllowed = false,
        error = null,
        cachedMs = cachedMs,
    )

    @Test
    fun `twenty ticks a second of playback emit once per second`() = runTest {
        val ticks = flow {
            repeat(60) { i ->
                emit(
                    playback(
                        PlayerState.PLAYING,
                        position = i * 50L,
                        cachedMs = 0L,
                        generatorProducedMs = i * 50L + 200L,
                    ),
                )
                delay(50L)
            }
        }

        val emitted = ticks.limitPlaybackProgress().toList()

        assertEquals(listOf(0L, 1000L, 2000L), emitted.map { it.position })
    }

    @Test
    fun `play state change is emitted immediately`() = runTest {
        val source = MutableSharedFlow<ChipboxPlaybackState>(extraBufferCapacity = 16)
        val emissions = mutableListOf<ChipboxPlaybackState>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            source.limitPlaybackProgress().collect { emissions += it }
        }

        source.emit(playback(PlayerState.PLAYING, position = 2_100L))
        source.emit(playback(PlayerState.PAUSED, position = 2_120L))
        runCurrent()

        assertEquals(listOf(PlayerState.PLAYING, PlayerState.PAUSED), emissions.map { it.state })
        assertEquals(listOf(2_100L, 2_120L), emissions.map { it.position })
        collector.cancel()
    }

    @Test
    fun `a seek inside playback is emitted immediately in both directions`() = runTest {
        val source = MutableSharedFlow<ChipboxPlaybackState>(extraBufferCapacity = 16)
        val emissions = mutableListOf<ChipboxPlaybackState>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            source.limitPlaybackProgress().collect { emissions += it }
        }

        source.emit(playback(PlayerState.PLAYING, position = 1_000L))
        source.emit(playback(PlayerState.PLAYING, position = 1_050L))
        source.emit(playback(PlayerState.PLAYING, position = 5_000L))
        source.emit(playback(PlayerState.PLAYING, position = 1_500L))
        source.emit(playback(PlayerState.PLAYING, position = 1_520L))
        runCurrent()

        assertEquals(listOf(1_000L, 5_000L, 1_500L), emissions.map { it.position })
        collector.cancel()
    }

    @Test
    fun `growing cache while paused emits once per second and ends on the latest value`() = runTest {
        val source = MutableSharedFlow<ChipboxPlaybackState>(extraBufferCapacity = 64)
        val emissions = mutableListOf<ChipboxPlaybackState>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            source.limitPlaybackProgress().collect { emissions += it }
        }

        source.emit(playback(PlayerState.PAUSED, position = 1_000L, cachedMs = 100L))
        assertEquals(listOf(100L), emissions.map { it.cachedMs })

        // First withheld tick starts the one-second pending window at t=100.
        advanceTimeBy(100L)
        source.emit(playback(PlayerState.PAUSED, position = 1_000L, cachedMs = 200L))
        runCurrent()
        assertEquals(listOf(100L), emissions.map { it.cachedMs })

        // Keep growing the cache every 100ms without crossing the pending deadline at t=1100.
        repeat(8) { i ->
            advanceTimeBy(100L)
            source.emit(playback(PlayerState.PAUSED, position = 1_000L, cachedMs = 300L + i * 100L))
            runCurrent()
        }
        assertEquals(listOf(100L), emissions.map { it.cachedMs })

        advanceTimeBy(200L)
        runCurrent()
        assertEquals(listOf(100L, 1_000L), emissions.map { it.cachedMs })

        // A later window ends on the newest cached value too.
        source.emit(playback(PlayerState.PAUSED, position = 1_000L, cachedMs = 1_100L))
        advanceTimeBy(400L)
        source.emit(playback(PlayerState.PAUSED, position = 1_000L, cachedMs = 1_600L))
        advanceTimeBy(400L)
        source.emit(playback(PlayerState.PAUSED, position = 1_000L, cachedMs = 1_900L))
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(listOf(100L, 1_000L, 1_900L), emissions.map { it.cachedMs })
        collector.cancel()
    }

    @Test
    fun `a pending paused tick is not emitted after resuming`() = runTest {
        val source = MutableSharedFlow<ChipboxPlaybackState>(extraBufferCapacity = 16)
        val emissions = mutableListOf<ChipboxPlaybackState>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            source.limitPlaybackProgress().collect { emissions += it }
        }

        source.emit(playback(PlayerState.PAUSED, position = 1_000L, cachedMs = 100L))
        advanceTimeBy(100L)
        source.emit(playback(PlayerState.PAUSED, position = 1_000L, cachedMs = 200L))
        runCurrent()
        assertEquals(1, emissions.size)

        // Resuming emits at once (rule 1) and must cancel the pending paused tick.
        advanceTimeBy(100L)
        source.emit(playback(PlayerState.PLAYING, position = 1_010L, cachedMs = 200L))
        runCurrent()

        advanceTimeBy(2_000L)
        runCurrent()
        assertEquals(listOf(PlayerState.PAUSED, PlayerState.PLAYING), emissions.map { it.state })
        assertEquals(listOf(100L, 200L), emissions.map { it.cachedMs })
        collector.cancel()
    }
}
