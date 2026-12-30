package net.sigmabeta.chipbox.player.speaker.real

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.real.RealBufferManager
import net.sigmabeta.sage.audio.output.AudioOutput
import net.sigmabeta.sage.audio.output.AudioOutputError
import net.sigmabeta.sage.audio.output.AudioOutputErrorListener
import net.sigmabeta.sage.audio.output.AudioRenderer
import net.sigmabeta.sage.logging.Hatchet
import org.junit.runner.RunWith

/**
 * Plays a quiet tone that is never 0 through [RealSpeaker] on a real device, keeps every frame that the output
 * is given, and checks that none of it is silence once the music has begun: after a first start, a resume, a
 * seek in a pause, and a disconnect in one or while playing. The output's own counts leave that silence out.
 *
 * What each step rendered, and how long it took until the device played music, is in logcat under [TAG].
 */
@RunWith(AndroidJUnit4::class)
class RealSpeakerStartDeviceTest {
    private val holes = mutableListOf<String>()

    @Test
    fun playsInOnePieceAfterAStart() = runBlocking {
        withTimeout(TEST_TIMEOUT_MS) {
            repeat(ROUNDS) { round ->
                Session().use { it.playThrough("round $round") }
                Session(rate = NATIVE_RATE).use { it.playThrough("round $round at $NATIVE_RATE Hz") }
                // As in the app, which plays as soon as there is one buffer.
                Session(speed = FAST).use { it.playAtFirstBuffer("round $round, renders at $FAST x") }
                Session(speed = SLOW).use { it.playAtFirstBuffer("round $round, renders at $SLOW x") }
            }
        }
        assertTrue(holes.isEmpty(), "silence in the music: ${holes.joinToString()}")
    }

    @Test
    fun playsInOnePieceAfterADisconnectWhilePlaying() = runBlocking {
        withTimeout(TEST_TIMEOUT_MS) {
            Session().use { it.disconnectRepeatedly("all waiting") }
            Session(rate = NATIVE_RATE).use { it.disconnectRepeatedly("at $NATIVE_RATE Hz") }
            Session(speed = SLOW).use { it.disconnectRepeatedly("renders at $SLOW x") }
        }
        assertTrue(holes.isEmpty(), "silence in the music: ${holes.joinToString()}")
    }

    private inner class Session(speed: Int? = null, private val rate: Int = SAMPLE_RATE) : AutoCloseable {
        private val buffers = RealBufferManager(QuietHatchet)
        private val scope = CoroutineScope(Dispatchers.Default)
        private val producer = Producer(buffers, scope, speed, rate)
        private val tap = Tap()
        private val speaker = RealSpeaker(
            bufferManager = buffers,
            hatchet = QuietHatchet,
            resampler = null,
            outputSampleRateHz = SAMPLE_RATE,
            outputFactory = { rate, options, renderer ->
                val create = RealSpeaker.outputsWarning(QuietHatchet)
                TappedOutput(create.create(rate, options, tap.over(renderer)), tap).also { tap.output = it }
            },
        ).apply {
            // The tone must not become 0.
            setFadeInEnabled(false)
            setNormalizationEnabled(false)
        }

        suspend fun playThrough(name: String) {
            buffers.setSampleRate(rate)
            producer.start(fromFrame = 0L)
            delay(FILL_MS)
            measure("$name, first start") { speaker.play() }

            speaker.pause()
            delay(FILL_MS)
            measure("$name, resume") { speaker.play() }

            speaker.pause()
            measure("$name, seek in a pause") {
                speaker.seek {
                    producer.stop()
                    producer.start(SEEK_TARGET_FRAME)
                    delay(FILL_MS)
                    tap.mark()
                    true
                }
            }

            speaker.pause()
            tap.output?.disconnect()
            delay(FILL_MS)
            measure("$name, disconnect in a pause") { speaker.play() }
        }

        suspend fun playAtFirstBuffer(name: String) {
            buffers.setSampleRate(rate)
            producer.start(fromFrame = 0L)
            while (producer.nextFrame == 0L) delay(1)
            measure("$name, first start") { speaker.play() }
        }

        suspend fun disconnectRepeatedly(name: String) {
            buffers.setSampleRate(rate)
            producer.start(fromFrame = 0L)
            delay(FILL_MS)
            speaker.play()
            repeat(DISCONNECTS) { count ->
                // At another moment between two bursts each time.
                delay(FILL_MS + count * PHASE_STEP_MS)
                // Beside the consume loop and the clock, as the output's own thread is.
                measure("$name, disconnect $count while playing") { scope.launch { tap.output?.disconnect() } }
            }
        }

        private suspend fun measure(step: String, play: suspend () -> Unit) {
            tap.mark()
            play()
            val end = System.nanoTime() + STEP_MS * NANOS_PER_MILLI
            while (System.nanoTime() < end) {
                tap.lookAtClock()
                delay(1)
            }
            val result = tap.result()
            Log.i(TAG, "$step: $result")
            if (result.holes.isNotEmpty()) holes += "$step: ${result.holes}"
        }

        override fun close() {
            scope.cancel()
            try {
                runBlocking { withTimeout(RELEASE_TIMEOUT_MS) { speaker.stop() } }
            } finally {
                speaker.release()
            }
        }
    }

    /** What was rendered since the start of a step: frames of silence first, then music with [holes] in it. */
    private data class Result(
        val leadingSilence: Int,
        val holes: List<String>,
        val firstMusicPlayedAfterMs: Long?,
        /** When the device took the first music after the last hole. */
        val inOnePieceAfterMs: Long?,
        val renders: String,
    )

    /** Keeps the left sample of all that the output gets, and when it played how much. */
    private class Tap {
        private val samples = ShortArray(SAMPLE_RATE * TAP_SECONDS)
        private val renderTimes = LongArray(MAX_LISTED_RENDERS)
        private val renderFrames = IntArray(MAX_LISTED_RENDERS)
        private val renderReads = IntArray(MAX_LISTED_RENDERS)
        private var renders = 0

        @Volatile
        private var size = 0

        @Volatile
        var output: TappedOutput? = null

        private var startSize = 0
        private var startPlayed = 0L
        private var startNanos = 0L
        private val clock = mutableListOf<Pair<Long, Long>>()

        fun over(renderer: AudioRenderer) = AudioRenderer { buffer, frames ->
            val read = renderer.render(buffer, frames)
            val at = size
            for (frame in 0 until minOf(frames, samples.size - at)) {
                samples[at + frame] = if (frame < read) (buffer[frame * 2] * PcmRing.PCM_FULL_SCALE).toInt16() else 0
            }
            if (renders < MAX_LISTED_RENDERS) {
                renderTimes[renders] = System.nanoTime()
                renderFrames[renders] = frames
                renderReads[renders] = read
                renders++
            }
            size = minOf(at + frames, samples.size)
            read
        }

        fun mark() {
            startSize = size
            startPlayed = output?.framesPlayed ?: 0L
            startNanos = System.nanoTime()
            renders = 0
            clock.clear()
        }

        /** A stream is about to open: what the one before it rendered isn't part of the step. */
        fun streamOpens() {
            startSize = size
            startPlayed = output?.framesPlayed ?: 0L
            renders = 0
        }

        fun lookAtClock() {
            clock += System.nanoTime() to (output?.framesPlayed ?: 0L)
        }

        fun result(): Result {
            val end = size
            val music = (startSize until end).firstOrNull { samples[it] != SILENT } ?: end
            val holes = mutableListOf<String>()
            var frame = music
            var lastPiece = music
            while (frame < end) {
                val holeStart = (frame until end).firstOrNull { samples[it] == SILENT } ?: break
                frame = (holeStart until end).firstOrNull { samples[it] != SILENT } ?: end
                holes += "${frame - holeStart} frames after ${holeStart - music}"
                lastPiece = frame
            }
            val lead = music - startSize
            val listed = (0 until renders).joinToString(" ") {
                "${(renderTimes[it] - startNanos) / NANOS_PER_MILLI}ms:${renderReads[it]}/${renderFrames[it]}"
            }
            return Result(lead, holes, playedAfterMs(music), playedAfterMs(lastPiece), listed)
        }

        private fun playedAfterMs(frame: Int): Long? =
            clock.firstOrNull { it.second > startPlayed + frame - startSize }
                ?.let { (it.first - startNanos) / NANOS_PER_MILLI }

        private fun Float.toInt16() = roundToInt().toShort()
    }

    /** [output], which can be told that its device went away. The speaker then restarts it. That only calls the
     *  listener: unlike after a real disconnect, the old stream goes on taking audio until the speaker stops it. */
    private class TappedOutput(private val output: AudioOutput, private val tap: Tap) : AudioOutput by output {
        private var listener: AudioOutputErrorListener? = null

        override fun setErrorListener(listener: AudioOutputErrorListener?) {
            this.listener = listener
            output.setErrorListener(listener)
        }

        override fun start() {
            tap.streamOpens()
            output.start()
        }

        fun disconnect() {
            listener?.onError(AudioOutputError(AudioOutputError.Kind.Disconnected, "simulated"))
        }
    }

    /** Fills the queue with a sawtooth, at [speed] times the speed it plays at or as fast as it can. */
    private class Producer(
        private val buffers: RealBufferManager,
        private val scope: CoroutineScope,
        private val speed: Int?,
        private val rate: Int,
    ) {
        @Volatile
        var nextFrame = 0L
            private set

        @Volatile
        private var isRunning = false
        private var job: Job? = null
        private var seek = 0

        fun start(fromFrame: Long) {
            if (fromFrame != nextFrame) buffers.discardBefore(++seek)
            nextFrame = fromFrame
            isRunning = true
            job = scope.launch { while (isRunning) send() }
        }

        suspend fun stop() {
            isRunning = false
            job?.join()
        }

        private suspend fun send() {
            val data = buffers.getNextEmptyBuffer()
            val frames = data.size / 2
            speed?.let { delay(frames * MILLIS_PER_SECOND / rate / it) }
            for (frame in 0 until frames) {
                val sample = ((nextFrame + frame) % PERIOD_FRAMES + 1).toShort()
                data[frame * 2] = sample
                data[frame * 2 + 1] = sample
            }
            buffers.sendAudioBuffer(
                AudioBuffer(
                    trackId = 1L,
                    sampleRate = rate,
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

    private object QuietHatchet : Hatchet {
        override fun v(message: String) = Unit
        override fun d(message: String) = Unit
        override fun i(message: String) = Unit
        override fun w(message: String) = log(Log.WARN, message)
        override fun e(message: String) = log(Log.ERROR, message)

        override fun log(severity: Int, message: String) {
            val _ = Log.println(severity, TAG, message)
        }
    }

    private companion object {
        const val TAG = "SpeakerStartTest"
        const val SAMPLE_RATE = 48_000

        /** Of many a track, which the platform then resamples. */
        const val NATIVE_RATE = 32_000
        const val SILENT: Short = 0
        const val MILLIS_PER_SECOND = 1_000L
        const val NANOS_PER_MILLI = 1_000_000L

        /** A sawtooth of 160 Hz, about -40 dB below full scale. */
        const val PERIOD_FRAMES = 300

        const val ROUNDS = 3
        const val FAST = 10
        const val SLOW = 3

        /** Long enough for the queue to fill up. */
        const val FILL_MS = 300L
        const val STEP_MS = 1_200L
        const val DISCONNECTS = 10
        const val PHASE_STEP_MS = 7L
        const val TAP_SECONDS = 20
        const val MAX_LISTED_RENDERS = 12
        const val SEEK_TARGET_FRAME = 60L * SAMPLE_RATE
        const val TRACK_LENGTH_MS = 600_000L
        const val TEST_TIMEOUT_MS = 120_000L
        const val RELEASE_TIMEOUT_MS = 8_000L
    }
}
