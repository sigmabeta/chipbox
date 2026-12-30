package net.sigmabeta.chipbox.player.speaker.real

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.real.RealBufferManager
import net.sigmabeta.chipbox.player.speaker.OutputSilenceInfo
import net.sigmabeta.sage.logging.Hatchet
import org.junit.runner.RunWith

/**
 * Plays a quiet tone through [RealSpeaker] on a real device, and checks that it counts no silence of its own:
 * neither while it plays steadily, nor for the silence that a pause, a slow seek or the end of the queue
 * makes. The platform's underruns depend on the device, so they are only logged.
 *
 * The counts after each step are in logcat under [TAG], with all that the speaker logs. No emulator core
 * runs, so gaps from rendering too slowly don't show here.
 */
@RunWith(AndroidJUnit4::class)
class RealSpeakerSilenceDeviceTest {
    private val hatchet = LogcatHatchet()
    private val buffers = RealBufferManager(hatchet)
    private val speaker = RealSpeaker(buffers, hatchet, resampler = null, outputSampleRateHz = SAMPLE_RATE)
    private val producerScope = CoroutineScope(Dispatchers.Default)
    private val producer = ToneProducer(buffers, producerScope)

    /** The shortfall after the last step, and what each step since steady play added to it. */
    private var lastShortfall = 0L
    private val shortfalls = mutableListOf<String>()

    @Test
    fun countsNoSilenceThatItIsNotToBlameFor() {
        try {
            runBlocking { withTimeout(TEST_TIMEOUT_MS) { playThrough() } }
        } finally {
            release()
        }
    }

    private suspend fun playThrough() {
        buffers.setSampleRate(SAMPLE_RATE)
        producer.start(fromFrame = 0L)
        // So that the speaker doesn't start with an empty queue, which it reports as running dry.
        delay(PREFILL_MS)

        speaker.play()
        delay(STEADY_MS)
        // A pause samples the counts, so these are of the whole stretch.
        speaker.pause()
        val steady = report("steady play")
        assertNull(speaker.debugInfo().value.lastError, "the speaker reported an error in steady play")
        val position = speaker.currentPositionMs()
        assertTrue(position >= STEADY_MS - MAX_LAG_MS, "$STEADY_MS ms of steady play only got to $position ms")
        assertEquals(0, dryCount(), "the queue ran empty in steady play, so the test fed the speaker too slowly")
        assertEquals(0L, steady.shortfallFrames, "frames were not there in time in steady play")

        delay(PAUSE_MS)
        speaker.play()
        delay(STEP_MS)
        checkShortfall("a pause and resume")

        val hasMoved = speaker.seek {
            producer.stop()
            delay(SLOW_SEEK_MS)
            producer.start(SEEK_TARGET_FRAME)
            true
        }
        assertTrue(hasMoved, "the seek did not happen")
        delay(STEP_MS)
        checkShortfall("a seek with a slow producer")

        val dryBefore = dryCount()
        producer.stop()
        val ranDry = withTimeoutOrNull(RUN_DRY_TIMEOUT_MS) {
            speaker.debugInfo().first { it.underrunCount > dryBefore }
        }
        assertNotNull(ranDry, "the speaker did not report within $RUN_DRY_TIMEOUT_MS ms that the queue had ended")
        delay(DRY_MS)
        checkShortfall("the end of the queue")

        producer.start(producer.nextFrame)
        delay(STEP_MS)
        checkShortfall("a refill after the end of the queue")

        speaker.stop()
        report("the stop")
        assertEquals(1, hatchet.count(CLOSING_LINE), "the counts must be logged once when the output closes")
        assertNull(speaker.debugInfo().value.lastError, "the speaker reported an error")
        assertTrue(shortfalls.isEmpty(), "frames were counted as not there in time: ${shortfalls.joinToString()}")
    }

    /** Notes what [step] added to the shortfall, for the test to fail on once every step was played. Pauses for
     *  a moment, since that samples the counts. */
    private suspend fun checkShortfall(step: String) {
        speaker.pause()
        val shortfall = report(step).shortfallFrames
        if (shortfall != lastShortfall) shortfalls += "${shortfall - lastShortfall} in $step"
        lastShortfall = shortfall
        speaker.play()
    }

    private fun report(step: String): OutputSilenceInfo {
        val silence = assertNotNull(speaker.debugInfo().value.outputSilence, "no counts were published after $step")
        hatchet.i(
            "After $step: shortfallFrames=${silence.shortfallFrames}, underrunFrames=${silence.underrunFrames}, " +
                "ran dry ${dryCount()} times, at ${speaker.currentPositionMs()} ms.",
        )
        return silence
    }

    private fun dryCount(): Int = speaker.debugInfo().value.underrunCount

    /** Closes the output and its threads, whatever state a failure left them in. */
    private fun release() {
        producerScope.cancel()
        try {
            runBlocking { withTimeout(RELEASE_TIMEOUT_MS) { speaker.stop() } }
        } finally {
            speaker.release()
        }
    }

    /** Fills the queue with a sine as fast as it takes it, as a generator does. */
    private class ToneProducer(private val buffers: RealBufferManager, private val scope: CoroutineScope) {
        @Volatile
        var nextFrame = 0L
            private set

        @Volatile
        private var isRunning = false
        private var job: Job? = null
        private var seek = 0

        /** Goes on at [fromFrame]. What was sent before is stale if that isn't where it was. */
        fun start(fromFrame: Long) {
            if (fromFrame != nextFrame) buffers.discardBefore(++seek)
            nextFrame = fromFrame
            isRunning = true
            job = scope.launch { while (isRunning) send() }
        }

        /** Lets the buffer under way go out, so that its array isn't lost to the pool. */
        suspend fun stop() {
            isRunning = false
            job?.join()
        }

        private suspend fun send() {
            val data = buffers.getNextEmptyBuffer()
            val frames = data.size / 2
            for (frame in 0 until frames) {
                // The tone repeats every second, which keeps the argument small.
                val second = ((nextFrame + frame) % SAMPLE_RATE).toDouble() / SAMPLE_RATE
                val sample = (sin(2 * PI * TONE_HZ * second) * AMPLITUDE).roundToInt().toShort()
                data[frame * 2] = sample
                data[frame * 2 + 1] = sample
            }
            buffers.sendAudioBuffer(
                AudioBuffer(
                    trackId = 1L,
                    sampleRate = SAMPLE_RATE,
                    frameIndex = nextFrame,
                    data = data,
                    fadeStartMs = TRACK_LENGTH_MS,
                    fadeLengthMs = 0L,
                    seek = seek,
                ),
            )
            nextFrame += frames
        }
    }

    /** Logs to logcat and keeps the messages. Unlike SAGE's `RecordingHatchet`, for several threads. */
    private class LogcatHatchet : Hatchet {
        private val messages = mutableListOf<String>()

        fun count(start: String): Int = synchronized(messages) { messages.count { it.startsWith(start) } }

        override fun v(message: String) = log(Log.VERBOSE, message)
        override fun d(message: String) = log(Log.DEBUG, message)
        override fun i(message: String) = log(Log.INFO, message)
        override fun w(message: String) = log(Log.WARN, message)
        override fun e(message: String) = log(Log.ERROR, message)

        override fun log(severity: Int, message: String) {
            synchronized(messages) { messages += message }
            Log.println(severity, TAG, message)
        }
    }

    private companion object {
        const val TAG = "SpeakerSilenceTest"
        const val CLOSING_LINE = "Silence the audio output played in the music until it closed"

        const val SAMPLE_RATE = 48_000
        const val TONE_HZ = 440

        /** About -40 dB below full scale. */
        const val AMPLITUDE = 330.0

        const val PREFILL_MS = 500L
        const val STEADY_MS = 30_000L

        /** Opening the stream takes part of the steady stretch. */
        const val MAX_LAG_MS = 2_000L
        const val PAUSE_MS = 1_000L
        const val STEP_MS = 3_000L

        /** Longer than the 500 ms of short renders that SAGE leaves out after a flush. */
        const val SLOW_SEEK_MS = 1_500L
        const val SEEK_TARGET_FRAME = 60L * SAMPLE_RATE
        const val DRY_MS = 2_000L
        const val RUN_DRY_TIMEOUT_MS = 5_000L
        const val TRACK_LENGTH_MS = 600_000L

        const val TEST_TIMEOUT_MS = 80_000L
        const val RELEASE_TIMEOUT_MS = 8_000L
    }
}
