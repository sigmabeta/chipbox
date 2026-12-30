package net.sigmabeta.chipbox.player.speaker.real

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.resampler.Resampler
import net.sigmabeta.chipbox.player.resampler.ResamplerDebugInfo
import net.sigmabeta.chipbox.player.speaker.OutputSilenceInfo
import net.sigmabeta.sage.audio.output.AudioOutput
import net.sigmabeta.sage.audio.output.AudioOutputError
import net.sigmabeta.sage.audio.output.AudioRenderer
import net.sigmabeta.sage.audio.output.AudioStreamOptions
import net.sigmabeta.sage.audio.output.fake.FakeAudioOutput
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [AudioOutputSpeaker] against SAGE's [FakeAudioOutput]: the stereo layout, the output rate per
 * resampler mode and its rebuild on a rate change, the push-to-pull queue, seek flush, pause and
 * resume, the position clock, and the error paths. The test drives [AudioOutputSpeaker.onAudioReceived]
 * directly, as the consume loop would, and pulls through the renderer the speaker handed the output.
 */
internal class AudioOutputSpeakerTest {

    @Test
    fun `OS mode opens a stereo output at the track rate and keeps left and right apart`() {
        val harness = Harness()
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4) { frame, channel -> sample(frame, channel) })

        val opened = harness.opened.single()
        assertEquals(44_100, opened.rate)
        assertEquals(AudioStreamOptions.STEREO, opened.options.channelCount)
        assertTrue(opened.output.isStarted, "the output starts once audio is queued")

        val rendered = FloatArray(8)
        assertEquals(4, opened.renderer.render(rendered, 4))
        val expected = (0 until 4).flatMap { frame -> listOf(sample(frame, 0), sample(frame, 1)) }
        assertEquals(expected.map { PcmRing.toFloat(it) }, rendered.toList())
    }

    @Test
    fun `a new input rate rebuilds the output and stops the old one`() {
        val harness = Harness()
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4))
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4))
        harness.speaker.onAudioReceived(buffer(rate = 32_000, frames = 4))

        assertEquals(listOf(44_100, 32_000), harness.opened.map { it.rate })
        assertFalse(harness.opened[0].output.isStarted, "the old output is stopped")
        assertTrue(harness.opened[1].output.isStarted)
        assertEquals(4, harness.opened[1].renderer.render(FloatArray(64), 32), "only the new buffer is queued")
    }

    @Test
    fun `in-app resampling opens at the device rate and converts every buffer`() {
        val resampler = DoublingResampler()
        val harness = Harness(resampler = resampler, deviceRate = 48_000)
        harness.speaker.onAudioReceived(buffer(rate = 24_000, frames = 3) { frame, channel -> sample(frame, channel) })

        val opened = harness.opened.single()
        assertEquals(48_000, opened.rate)
        val rendered = FloatArray(12)
        assertEquals(6, opened.renderer.render(rendered, 6))
        val expected = (0 until 3).flatMap { frame ->
            List(2) { listOf(sample(frame, 0), sample(frame, 1)) }.flatten()
        }
        assertEquals(expected.map { PcmRing.toFloat(it) }, rendered.toList())

        val debug = harness.speaker.debugInfo().value.resampler!!
        assertTrue(debug.active)
        assertEquals(24_000, debug.inputRateHz)
        assertEquals(48_000, debug.outputRateHz)
        assertEquals(1, resampler.resets, "a new output resets the resampler")
    }

    @Test
    fun `in-app mode at the device rate passes audio through`() {
        val resampler = DoublingResampler()
        val harness = Harness(resampler = resampler, deviceRate = 48_000)
        harness.speaker.onAudioReceived(buffer(rate = 48_000, frames = 3))
        assertEquals(3, harness.opened.single().renderer.render(FloatArray(64), 32))
        assertEquals(0, resampler.calls)
        assertFalse(harness.speaker.debugInfo().value.resampler!!.active)
    }

    @Test
    fun `flushSink empties the queue, flushes the output and resets the resampler`() {
        val resampler = DoublingResampler()
        val harness = Harness(resampler = resampler)
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 8))

        harness.speaker.flushSink()

        val opened = harness.opened.single()
        assertEquals(0, opened.renderer.render(FloatArray(64), 32), "nothing pre-seek is left to play")
        assertEquals(1, opened.output.flushCount)
        assertEquals(2, resampler.resets)
    }

    @Test
    fun `pause and resume map to the output`() {
        val harness = Harness()
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4))
        val output = harness.opened.single().output

        runBlocking { harness.speaker.pause() }
        assertTrue(output.isPaused)
        harness.speaker.resumeSink()
        assertTrue(output.isPaused, "a buffer may be waiting, which is queued first")
        assertTrue(harness.speaker.stillHasAudio())
        assertFalse(output.isPaused, "there is no buffer")
        assertTrue(output.isStarted)
    }

    @Test
    fun `position is the buffer's track position plus what the output played since`() {
        val harness = Harness(ringFrames = 8_820)
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 8_820, frameIndex = 44_100))
        harness.opened.single().output.renderFrames(4_410)
        assertEquals(1_100L, harness.speaker.positionMs())
        harness.opened.single().output.renderFrames(44_100)
        assertEquals(1_200L, harness.speaker.positionMs(), "silence after the buffer is not part of the track")
    }

    @Test
    fun `position converts output frames at the output rate when resampling`() {
        val harness = Harness(resampler = DoublingResampler(), deviceRate = 48_000, ringFrames = 9_600)
        harness.speaker.onAudioReceived(buffer(rate = 24_000, frames = 4_800, frameIndex = 24_000))
        harness.opened.single().output.renderFrames(4_800)
        assertEquals(1_100L, harness.speaker.positionMs())
    }

    @Test
    fun `an output that cannot start reports it and is retried on the next buffer`() {
        val harness = Harness(startFailures = 1)
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4))
        assertEquals("Audio output unavailable: no line", harness.speaker.debugInfo().value.lastError)
        assertEquals(0L, harness.speaker.positionMs(), "no output is open")

        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4))
        assertEquals(2, harness.opened.size)
        assertTrue(harness.opened[1].output.isStarted)
    }

    @Test
    fun `a disconnect reopens the same output without an error`() {
        val harness = Harness()
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4))
        val output = harness.opened.single().output

        output.raiseError(AudioOutputError(AudioOutputError.Kind.Disconnected, "unplugged"))

        assertTrue(output.isStarted)
        assertNull(output.failure, "stop + start cleared the failure")
        assertNull(harness.speaker.debugInfo().value.lastError)
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4))
        assertEquals(1, harness.opened.size, "the reopened output keeps playing")
    }

    @Test
    fun `another failure reports an error and the next buffer builds a fresh output`() {
        val harness = Harness()
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4))
        harness.opened.single().output.raiseError(AudioOutputError(AudioOutputError.Kind.StreamFailed, "boom"))

        assertEquals("Audio output failed: boom", harness.speaker.debugInfo().value.lastError)
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4))
        assertEquals(2, harness.opened.size)
        assertFalse(harness.opened[0].output.isStarted)
        assertTrue(harness.opened[1].output.isStarted)
    }

    @Test
    fun `a buffer bigger than the queue streams through in order while the output drains`() {
        val harness = Harness(ringFrames = 64)
        val frames = 1_000
        val audio = buffer(rate = 44_100, frames = frames) { frame, channel -> sample(frame, channel) }

        // The first output is built on the first buffer, so prime with a tiny buffer and pump its
        // renderer from another thread while the big one is written.
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 1))
        val renderer = harness.opened.single().renderer
        val received = mutableListOf<Float>()
        val pump = Thread {
            val chunk = FloatArray(32 * 2)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (received.size < (frames + 1) * 2 && System.nanoTime() < deadline) {
                val count = renderer.render(chunk, 32)
                synchronized(received) { received += chunk.take(count * 2) }
                if (count == 0) Thread.sleep(1)
            }
        }
        pump.start()
        harness.speaker.onAudioReceived(audio)
        pump.join(TimeUnit.SECONDS.toMillis(10))

        val expected = listOf(0.toShort(), 0.toShort()) +
            (0 until frames).flatMap { frame -> listOf(sample(frame, 0), sample(frame, 1)) }
        assertEquals(expected.map { PcmRing.toFloat(it) }, synchronized(received) { received.toList() })
    }

    @Test
    fun `an output that stops draining drops the rest instead of wedging the loop`() {
        val harness = Harness(ringFrames = 16, stallTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(50))
        val started = System.nanoTime()
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 100))
        assertTrue(System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5), "the write must give up")
        assertEquals(16, harness.opened.single().renderer.render(FloatArray(256), 128))
    }

    @Test
    fun `teardown stops the output and resets the position`() {
        val harness = Harness()
        harness.speaker.onAudioReceived(buffer(rate = 44_100, frames = 4, frameIndex = 44_100))
        harness.speaker.teardown()
        assertFalse(harness.opened.single().output.isStarted)
        assertEquals(0L, harness.speaker.positionMs())
        assertNull(harness.speaker.debugInfo().value.resampler)
    }

    @Test
    fun `debug info published from two threads at once is not lost`() {
        val speaker = Harness().speaker
        val other = Thread { repeat(DEBUG_UPDATES) { speaker.publishResampler(it) } }
        other.start()
        val lost = (0 until DEBUG_UPDATES).count { count ->
            speaker.publishSilence(count.toLong())
            speaker.debugInfo().value.outputSilence?.shortfallFrames != count.toLong()
        }
        other.join()

        assertEquals(0, lost)
        assertEquals(DEBUG_UPDATES - 1, speaker.debugInfo().value.resampler?.inputRateHz)
    }

    // ---- fixtures ----

    private class Opened(
        val rate: Int,
        val options: AudioStreamOptions,
        val renderer: AudioRenderer,
        val output: FakeAudioOutput,
    )

    private class Harness(
        resampler: Resampler? = null,
        deviceRate: Int = 48_000,
        ringFrames: Int = AudioOutputSpeaker.DEFAULT_RING_CAPACITY_FRAMES,
        stallTimeoutNanos: Long = AudioOutputSpeaker.DEFAULT_WRITE_STALL_TIMEOUT_NANOS,
        private var startFailures: Int = 0,
    ) {
        val opened = mutableListOf<Opened>()

        val speaker = TestSpeaker(
            resampler = resampler,
            deviceRate = deviceRate,
            ringFrames = ringFrames,
            stallTimeoutNanos = stallTimeoutNanos,
            factory = { rate, options, renderer ->
                val fake = FakeAudioOutput(renderer, rate, options = options)
                opened += Opened(rate, options, renderer, fake)
                if (startFailures > 0) {
                    startFailures--
                    FailingStart(fake)
                } else {
                    fake
                }
            },
        )
    }

    /** An output whose platform stream refuses to open. */
    private class FailingStart(delegate: AudioOutput) : AudioOutput by delegate {
        override fun start() = throw IllegalStateException("Could not start", RuntimeException("no line"))
    }

    private class TestSpeaker(
        resampler: Resampler?,
        deviceRate: Int,
        ringFrames: Int,
        stallTimeoutNanos: Long,
        factory: AudioOutputFactory,
    ) : AudioOutputSpeaker(
        bufferManager = NoBuffers,
        hatchet = BluntHatchet(),
        resampler = resampler,
        outputSampleRateHz = deviceRate,
        outputOptions = AudioStreamOptions(channelCount = AudioStreamOptions.STEREO),
        outputFactory = factory,
        dispatcher = Dispatchers.Unconfined,
        ringCapacityFrames = ringFrames,
        writeStallTimeoutNanos = stallTimeoutNanos,
    ) {
        fun positionMs(): Long = readSinkPositionMs()

        fun resumeSink() = onResumed()

        /** What the consume loop asks when it finds no buffer. */
        fun stillHasAudio() = hasAudioToPlay()

        fun publishSilence(frames: Long) = updateSilenceDebug(OutputSilenceInfo(frames, underrunFrames = null))

        fun publishResampler(rate: Int) =
            updateResamplerDebug(ResamplerDebugInfo(mode = "", active = true, inputRateHz = rate, outputRateHz = rate))
    }

    /** Duplicates every frame: a 2x "resampler" whose output is easy to predict. */
    private class DoublingResampler : Resampler {
        var resets = 0
        var calls = 0

        override fun process(
            input: ShortArray,
            inputFrames: Int,
            inputRate: Int,
            outputRate: Int,
            output: ShortArray,
        ): Int {
            calls++
            for (frame in 0 until inputFrames) {
                repeat(2) { copy ->
                    output[(frame * 2 + copy) * 2] = input[frame * 2]
                    output[(frame * 2 + copy) * 2 + 1] = input[frame * 2 + 1]
                }
            }
            return inputFrames * 2
        }

        override fun maxOutputFrames(inputFrames: Int, inputRate: Int, outputRate: Int): Int = inputFrames * 2

        override fun reset() {
            resets++
        }
    }

    private object NoBuffers : ConsumerBufferManager {
        override fun checkForNextAudioBuffer(): AudioBuffer? = null
        override suspend fun waitForNextAudioBuffer(): AudioBuffer = awaitCancellation()
        override suspend fun recycleShortArray(data: ShortArray) = Unit
        override suspend fun drain() = Unit
    }

    private companion object {
        const val DEBUG_UPDATES = 200_000

        fun sample(frame: Int, channel: Int): Short =
            if (channel == 0) (100 + frame).toShort() else (-200 - frame).toShort()

        fun buffer(
            rate: Int,
            frames: Int,
            frameIndex: Long = 0L,
            fill: (frame: Int, channel: Int) -> Short = { _, _ -> 0 },
        ) = AudioBuffer(
            trackId = 1L,
            sampleRate = rate,
            frameIndex = frameIndex,
            data = ShortArray(frames * 2) { index -> fill(index / 2, index % 2) },
            fadeStartMs = Long.MAX_VALUE,
            fadeLengthMs = 0L,
        )
    }
}
