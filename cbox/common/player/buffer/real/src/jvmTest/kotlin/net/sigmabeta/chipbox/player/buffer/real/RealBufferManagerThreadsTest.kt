package net.sigmabeta.chipbox.player.buffer.real

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.test.Test
import kotlin.test.assertEquals

/** The producer and the consumer on threads of their own, as in the app. */
class RealBufferManagerThreadsTest {
    @Test
    fun everyBufferArrivesInOrder_andThePoolEndsWhole_throughManyRateChanges() = runBlocking {
        val manager = RealBufferManager(BluntHatchet())
        // Tracks from shorter than a pool to longer, so that both the pool and the queue run out at times.
        val sent = List(TRACKS) { track -> List(1 + track % MAX_TRACK_BUFFERS) { track.toLong() to it.toLong() } }

        val heard = withTimeout(TIMEOUT_MS) {
            launch(Dispatchers.Default) {
                sent.forEachIndexed { index, track -> manager.render(track, RATES[index % RATES.size]) }
            }
            async(Dispatchers.Default) {
                List(sent.sumOf { it.size }) {
                    val buffer = manager.checkForNextAudioBuffer() ?: manager.waitForNextAudioBuffer()
                    manager.recycleShortArray(buffer.data)
                    buffer.trackId to buffer.frameIndex
                }
            }.await()
        }

        assertEquals(sent.flatten(), heard)
        val info = manager.debugInfo().value
        assertEquals(0, info.fullBuffersQueued)
        assertEquals(info.capacity, info.emptyArraysAvailable)
        val arrays = withTimeout(TIMEOUT_MS) { List(info.capacity) { manager.getNextEmptyBuffer() } }
        assertEquals(info.capacity, arrays.distinctBy { System.identityHashCode(it) }.size)
        assertEquals(0, manager.debugInfo().value.emptyArraysAvailable)
    }

    private suspend fun RealBufferManager.render(track: List<Pair<Long, Long>>, rate: Int) {
        setSampleRate(rate)
        track.forEach { (trackId, frameIndex) ->
            sendAudioBuffer(
                AudioBuffer(
                    trackId = trackId,
                    sampleRate = rate,
                    frameIndex = frameIndex,
                    data = getNextEmptyBuffer(),
                    fadeStartMs = 0L,
                    fadeLengthMs = 0L,
                ),
            )
        }
    }

    private companion object {
        val RATES = listOf(44_100, 32_000, 48_000)

        const val TRACKS = 600
        const val MAX_TRACK_BUFFERS = 20
        const val TIMEOUT_MS = 20_000L
    }
}
