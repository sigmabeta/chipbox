package net.sigmabeta.chipbox.player.speaker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.buffer.ProducerBufferManager
import net.sigmabeta.chipbox.player.buffer.real.RealBufferManager
import net.sigmabeta.sage.logging.BluntHatchet

/** The consume loop over the real buffer queue, through tracks of different sample rates. */
class BaseSpeakerSampleRateTest {

    @Test
    fun `every buffer is played in order through tracks of alternating rates`() = runTest {
        val buffers = RealBufferManager(BluntHatchet())
        val speaker = SlowSpeaker(buffers, StandardTestDispatcher(testScheduler))
        speaker.play()

        // Faster than the speaker, so each track is loaded while the one before is still to be heard.
        backgroundScope.launch {
            RATES.forEachIndexed { index, rate -> buffers.renderTrack(index.toLong(), rate) }
        }
        delay(RATES.size * BUFFERS_PER_TRACK * BUFFER_MS * 2)

        val expected = RATES.flatMapIndexed { index, rate ->
            List(BUFFERS_PER_TRACK) { Played(index.toLong(), rate, it.toLong()) }
        }
        assertEquals(expected, speaker.played)
        speaker.release()
    }

    private suspend fun ProducerBufferManager.renderTrack(trackId: Long, rate: Int) {
        setSampleRate(rate)
        repeat(BUFFERS_PER_TRACK) { index ->
            sendAudioBuffer(
                AudioBuffer(
                    trackId = trackId,
                    sampleRate = rate,
                    frameIndex = index.toLong(),
                    data = getNextEmptyBuffer(),
                    fadeStartMs = 60_000L,
                    fadeLengthMs = 0L,
                ),
            )
        }
    }

    private data class Played(val trackId: Long, val sampleRate: Int, val frameIndex: Long)

    /** Takes [BUFFER_MS] over each buffer. */
    private class SlowSpeaker(
        buffers: ConsumerBufferManager,
        dispatcher: CoroutineDispatcher,
    ) : BaseSpeaker(buffers, BluntHatchet(), dispatcher) {
        val played = mutableListOf<Played>()

        override fun onAudioReceived(audio: AudioBuffer) {
            played += Played(audio.trackId, audio.sampleRate, audio.frameIndex)
        }

        override suspend fun awaitSinkCapacity() = delay(BUFFER_MS)

        override fun teardown() = Unit
    }

    private companion object {
        val RATES = listOf(44_100, 32_000, 44_100, 32_000, 44_100)

        const val BUFFERS_PER_TRACK = 15
        const val BUFFER_MS = 46L
    }
}
