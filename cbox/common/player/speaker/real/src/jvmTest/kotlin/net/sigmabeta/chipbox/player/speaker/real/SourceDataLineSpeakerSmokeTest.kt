package net.sigmabeta.chipbox.player.speaker.real

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.logging.Hatchet
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The desktop speaker's binding against SAGE's real `DesktopAudioOutput`: a stereo line opens at the track's
 * rate, the position advances as the line plays, and a rate change reopens it. It plays silence, so
 * nothing is audible. With no audio line on the machine (a headless CI runner) the output cannot
 * start and the test says so and passes, as SAGE's own desktop output test does.
 */
internal class SourceDataLineSpeakerSmokeTest {

    @Test
    fun `plays through a real line, advances the position and reopens on a rate change`() {
        val speaker = DesktopSpeaker()
        try {
            speaker.onAudioReceived(silence(rate = 44_100, frames = 22_050))
            val unavailable = speaker.debugInfo().value.lastError
            if (unavailable != null) {
                println("SKIP: no audio line on this machine ($unavailable)")
                return
            }
            assertTrue(awaitPosition(speaker, atLeastMs = 200), "the line should play the queued audio")

            speaker.onAudioReceived(silence(rate = 48_000, frames = 24_000, frameIndex = 0))
            assertTrue(
                speaker.debugInfo().value.lastError == null,
                "a 48 kHz line should open: ${speaker.debugInfo().value.lastError}",
            )
            assertTrue(awaitPosition(speaker, atLeastMs = 200), "the reopened line should play too")
        } finally {
            speaker.teardown()
        }
    }

    @Test
    fun `the output's warning about a renderer that falls behind reaches Hatchet`() {
        val warnings = LinkedBlockingQueue<String>()
        val hatchet = object : Hatchet by BluntHatchet() {
            override fun w(message: String) {
                warnings += message
            }
        }
        val output = SourceDataLineSpeaker.outputsWarning(hatchet)
            .create(44_100, SourceDataLineSpeaker.OUTPUT_OPTIONS) { _, _ -> 0 }
        try {
            output.start()
            val warning = warnings.poll(5, TimeUnit.SECONDS)
            assertTrue(warning.orEmpty().contains("not keeping up"), "Hatchet got: $warning")
        } catch (ex: IllegalStateException) {
            println("SKIP: no audio line on this machine (${ex.cause?.message ?: ex.message})")
        } finally {
            output.stop()
        }
    }

    private fun awaitPosition(speaker: DesktopSpeaker, atLeastMs: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            if (speaker.positionMs() >= atLeastMs) return true
            Thread.sleep(10)
        }
        return false
    }

    /** [SourceDataLineSpeaker]'s exact output binding, with the position reader exposed. */
    private class DesktopSpeaker :
        AudioOutputSpeaker(
            bufferManager = NoBuffers,
            hatchet = BluntHatchet(),
            resampler = null,
            outputSampleRateHz = 48_000,
            outputOptions = SourceDataLineSpeaker.OUTPUT_OPTIONS,
            outputFactory = SourceDataLineSpeaker.outputsWarning(BluntHatchet()),
            dispatcher = Dispatchers.Unconfined,
        ) {
        fun positionMs(): Long = readSinkPositionMs()
    }

    private fun silence(rate: Int, frames: Int, frameIndex: Long = 0L) = AudioBuffer(
        trackId = 1L,
        sampleRate = rate,
        frameIndex = frameIndex,
        data = ShortArray(frames * 2),
        fadeStartMs = Long.MAX_VALUE,
        fadeLengthMs = 0L,
    )

    private object NoBuffers : ConsumerBufferManager {
        override fun checkForNextAudioBuffer(): AudioBuffer? = null
        override suspend fun waitForNextAudioBuffer(): AudioBuffer = awaitCancellation()
        override suspend fun recycleShortArray(data: ShortArray) = Unit
        override suspend fun drain() = Unit
    }
}
