package net.sigmabeta.chipbox.player.director.real

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.real.AudioOutputSpeaker
import net.sigmabeta.sage.audio.output.AudioStreamOptions
import net.sigmabeta.sage.audio.output.fake.FakeAudioOutput
import net.sigmabeta.sage.logging.BluntHatchet

/** The director over the real speaker and an output that hangs without an error: a [FakeAudioOutput] plays
 *  only what a test makes it play. */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorHungOutputTest {

    @Test
    fun `an output that hangs in a track ends the session on it and play opens a fresh one`() = runTest {
        val rig = Rig(this)
        rig.start(1L, 2L)

        // More of the track than may be lost, and then the next one.
        repeat(100) { rig.queue(trackId = 1L) }
        repeat(100) { rig.queue(trackId = 2L) }
        delay(100)

        assertEquals(PlayerState.ERROR, rig.harness.state())
        assertEquals(listOf(PlaybackErrorReason.AUDIO_OUTPUT_FAILED), rig.harness.errors.map { it.error.reason })
        rig.harness.assertOnTrack(1L)
        assertFalse(rig.outputs.any { it.isStarted })

        // The generator starts with an empty queue.
        rig.buffers.drain()
        rig.harness.request(SessionRequest.Play)
        runCurrent()
        rig.harness.load(1L)
        rig.queue(trackId = 1L)
        delay(10)
        assertEquals(PlayerState.PLAYING, rig.harness.state())
        assertTrue(rig.outputs.last().isStarted)
        rig.harness.assertOnTrack(1L)
        rig.release()
    }

    @Test
    fun `an output that hangs before a track at another rate doesn't cost that track`() = runTest {
        val rig = Rig(this)
        rig.start(1L, 2L, 3L)
        rig.harness.emit(GeneratorEvent.TrackChange)
        runCurrent()
        rig.harness.load(2L)
        rig.queue(trackId = 2L, sampleRate = 32_000)

        // Leaves the 2 s that stopping an output can take within the 5 s of the stall guard.
        delay(2_000)
        assertEquals(listOf(44_100, 32_000), rig.outputs.map { it.sampleRate })
        assertTrue(rig.outputs.last().isStarted)
        assertEquals(PlayerState.PLAYING, rig.harness.state())
        assertTrue(rig.harness.errors.isEmpty())
        rig.harness.assertOnTrack(2L)
        rig.release()
    }

    private class Rig(private val scope: TestScope) {
        val buffers = QueuedBuffers()
        val outputs = mutableListOf<FakeAudioOutput>()
        private val dispatcher = StandardTestDispatcher(scope.testScheduler)
        private var nextFrame = 0L

        private val speaker = AudioOutputSpeaker(
            bufferManager = buffers,
            hatchet = BluntHatchet(),
            resampler = null,
            outputSampleRateHz = 48_000,
            outputOptions = AudioStreamOptions(channelCount = AudioStreamOptions.STEREO),
            outputFactory = { rate, options, renderer ->
                FakeAudioOutput(renderer, rate, options = options).also { outputs += it }
            },
            dispatcher = dispatcher,
            ringCapacityFrames = 2 * BUFFER_FRAMES,
            // In real time, unlike the rest.
            writeStallTimeoutNanos = 50_000_000L,
            timeSource = scope.testScheduler.timeSource,
        )

        val harness = DirectorHarness(scope, queueingDispatcher = dispatcher, wrapSpeaker = { speaker })

        /** Plays the first of [ids], up to where its output hangs with a full buffer left to play. */
        suspend fun start(vararg ids: Long) {
            scope.runCurrent()
            harness.request(SessionRequest.Start(setlistSession(ids.toList())))
            scope.runCurrent()
            harness.load(ids.first())
            queue(ids.first())
            delay(10)
            outputs.single().renderFrames(BUFFER_FRAMES / 2)
            queue(ids.first())
            delay(10)
            assertEquals(PlayerState.PLAYING, harness.state())
        }

        suspend fun queue(trackId: Long, sampleRate: Int = 44_100) {
            buffers.queue(trackId, nextFrame, sampleRate, BUFFER_FRAMES)
            nextFrame += BUFFER_FRAMES
        }

        fun release() {
            harness.release()
            speaker.release()
        }
    }

    private companion object {
        const val BUFFER_FRAMES = 100
    }
}
