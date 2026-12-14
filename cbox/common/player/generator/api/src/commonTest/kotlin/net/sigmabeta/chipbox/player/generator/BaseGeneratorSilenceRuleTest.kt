package net.sigmabeta.chipbox.player.generator

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.contentsource.ContentSource
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ProducerBufferManager
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regression guard for the shared silence rule at the generator layer: after audio has started,
 * a continuous silent run of 5 s ends the track at the start of that run instead of playing the
 * silence and any audio that follows it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseGeneratorSilenceRuleTest {

    @Test
    fun `a five second silent run after audio ends the track at the start of the run`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bufferManager = RecordingBufferManager()
        val events = mutableListOf<GeneratorEvent>()
        val source = ScriptedSource(
            sampleRate = SAMPLE_RATE,
            segments = listOf(
                Segment.Audible(frames = 2 * BUFFER_FRAMES),
                // 6 s of silence at 1 kHz: above the shared 5 s threshold.
                Segment.Silent(frames = 6 * BUFFER_FRAMES),
                Segment.Audible(frames = BUFFER_FRAMES),
            ),
        )
        val generator = TestGenerator(
            repository = FakeRepository(mapOf(TRACK_ID to trackOf(TRACK_ID))),
            contentSourceRegistry = ContentSourceRegistry(setOf(EmptyContentSource())),
            bufferManager = bufferManager,
            pcmSourceFactory = SingleSourceFactory(source),
            dispatcher = dispatcher,
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            generator.events().collect { events += it }
        }

        try {
            generator.startTrack(TRACK_ID)
            advanceUntilIdle()

            assertEquals(
                2,
                bufferManager.sent.size,
                "only the two audible buffers before the 5 s gap should be emitted",
            )
            assertTrue(
                events.any { it is GeneratorEvent.TrackChange },
                "the track should end naturally at the start of the silent run",
            )
            assertTrue(events.none { it is GeneratorEvent.Error }, "no error should be emitted")
        } finally {
            collector.cancel()
            generator.release()
        }
    }

    private class TestGenerator(
        repository: Repository,
        contentSourceRegistry: ContentSourceRegistry,
        bufferManager: ProducerBufferManager,
        override val pcmSourceFactory: PcmTrackSource.Factory,
        dispatcher: CoroutineDispatcher,
    ) : BaseGenerator(repository, contentSourceRegistry, bufferManager, BluntHatchet(), dispatcher)

    private class SingleSourceFactory(private val source: PcmTrackSource) : PcmTrackSource.Factory {
        override suspend fun open(track: Track, bytes: ByteArray): PcmTrackSource = source
    }

    private sealed interface Segment {
        val frames: Int

        data class Audible(override val frames: Int) : Segment
        data class Silent(override val frames: Int) : Segment
    }

    private class ScriptedSource(
        override val sampleRate: Int,
        segments: List<Segment>,
    ) : PcmTrackSource {
        override val totalFrames: Long? = null
        override val loudnessLufs = Double.NaN
        override val truePeakDbtp = Double.NEGATIVE_INFINITY
        override val isOver: Boolean get() = segmentsRemaining.isEmpty()

        private val segmentsRemaining: ArrayDeque<Segment> = ArrayDeque(segments)

        override suspend fun readFrames(buffer: ShortArray): Int {
            val segment = segmentsRemaining.firstOrNull() ?: return 0
            return when (segment) {
                is Segment.Audible -> {
                    val frames = minOf(segment.frames, buffer.size / SHORTS_PER_FRAME)
                    for (i in 0 until frames * SHORTS_PER_FRAME) buffer[i] = PATTERN
                    consume(segment, frames)
                    frames
                }

                is Segment.Silent -> {
                    val frames = minOf(segment.frames, buffer.size / SHORTS_PER_FRAME)
                    for (i in 0 until frames * SHORTS_PER_FRAME) buffer[i] = 0
                    consume(segment, frames)
                    frames
                }
            }
        }

        private fun consume(segment: Segment, frames: Int) {
            segmentsRemaining.removeFirst()
            val remaining = segment.frames - frames
            if (remaining <= 0) return
            val tail = when (segment) {
                is Segment.Audible -> Segment.Audible(remaining)
                is Segment.Silent -> Segment.Silent(remaining)
            }
            segmentsRemaining.addFirst(tail)
        }

        override suspend fun seek(framePosition: Long) = Unit

        override fun getLastError(): String? = null

        override suspend fun close() = Unit
    }

    private class RecordingBufferManager : ProducerBufferManager {
        val sent: MutableList<AudioBuffer> = mutableListOf()

        override suspend fun setSampleRate(sampleRate: Int) = Unit

        override suspend fun getNextEmptyBuffer(): ShortArray = ShortArray(BUFFER_SHORTS)

        override suspend fun sendAudioBuffer(audioBuffer: AudioBuffer) {
            sent += audioBuffer.copy(data = audioBuffer.data.copyOf())
        }

        override suspend fun reset() = Unit
    }

    private class EmptyContentSource : ContentSource {
        override val sourceId = SOURCE_NAME
        override suspend fun openBytes(identifier: String): ByteArray = ByteArray(0)
    }

    private companion object {
        const val TRACK_ID = 1L
        const val SAMPLE_RATE = 1_000
        const val BUFFER_FRAMES = 1_024
        const val BUFFER_SHORTS = BUFFER_FRAMES * SHORTS_PER_FRAME
        const val SOURCE_NAME = "test"
        const val PATTERN: Short = 1_234

        fun trackOf(id: Long): Track = Track(
            id = id,
            path = "/library/track-$id.psf",
            source = SOURCE_NAME,
            title = "Track $id",
            trackLengthMs = 60_000L,
            trackNumber = 0,
            fadeLengthMs = 0L,
            game = null,
            artists = null,
            platform = Platform.OTHER,
        )
    }
}
