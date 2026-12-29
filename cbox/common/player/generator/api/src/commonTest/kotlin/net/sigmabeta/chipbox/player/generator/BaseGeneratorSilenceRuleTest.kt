package net.sigmabeta.chipbox.player.generator

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The generator's half of the shared silence rule: it aborts a track whose leading silence reaches
 * the 5 s timeout, and otherwise passes the PCM through untouched, so a shorter mid-track gap is
 * emitted intact. The trailing cut is the cache writer's job, not the generator's.
 *
 * Both run on a one-buffer pool (the size `RealBufferManager` picks for 4–8 kHz streams): the
 * generator must never ask for a second buffer while still holding the first.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseGeneratorSilenceRuleTest {

    @Test
    fun `five seconds of leading silence aborts the track with the shared message`() = runTest {
        val run = play(
            Segment.Silent(frames = 5 * SAMPLE_RATE),
            Segment.Audible(frames = BUFFER_FRAMES),
        )

        assertEquals(
            listOf("Track produced no audio within the first 5 seconds."),
            run.events.filterIsInstance<GeneratorEvent.Error>().map { it.message },
        )
        assertEquals(
            listOf(PlaybackErrorReason.NO_AUDIO),
            run.events.filterIsInstance<GeneratorEvent.Error>().map { it.reason },
            "the user is told the track had no audio, not that it failed to load",
        )
        assertTrue(run.sent.isEmpty(), "no buffer should be emitted for a track with no audio")
    }

    @Test
    fun `a mid-track gap shorter than five seconds is emitted intact`() = runTest {
        val segments = arrayOf(
            Segment.Audible(frames = 2 * BUFFER_FRAMES),
            // 4.5 s at 1 kHz, deliberately not a multiple of the buffer size.
            Segment.Silent(frames = 4_500),
            Segment.Audible(frames = 2 * BUFFER_FRAMES),
        )
        val run = play(*segments)

        assertTrue(run.events.none { it is GeneratorEvent.Error }, "no error should be emitted")
        assertTrue(run.events.any { it is GeneratorEvent.TrackChange }, "the track should end naturally")
        run.sent.forEachIndexed { index, buffer ->
            assertEquals(index.toLong() * BUFFER_FRAMES, buffer.frameIndex, "buffer $index frame index")
        }
        val expected = expectedPcm(*segments)
        val played = run.sent.fold(ShortArray(0)) { acc, buffer -> acc + buffer.data }
        assertContentEquals(expected, played.copyOf(expected.size), "played PCM must match the source")
        assertTrue(
            played.drop(expected.size).all { it == 0.toShort() },
            "only zero padding may follow the source PCM",
        )
    }

    private class Run(val events: List<GeneratorEvent>, val sent: List<AudioBuffer>)

    private suspend fun TestScope.play(vararg segments: Segment): Run {
        val bufferManager = OneBufferPool()
        val events = mutableListOf<GeneratorEvent>()
        val generator = TestGenerator(
            repository = FakeRepository(mapOf(TRACK_ID to trackOf(TRACK_ID))),
            contentSourceRegistry = ContentSourceRegistry(setOf(EmptyContentSource())),
            bufferManager = bufferManager,
            pcmSourceFactory = SingleSourceFactory(ScriptedSource(SAMPLE_RATE, segments.toList())),
            dispatcher = StandardTestDispatcher(testScheduler),
        )
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            generator.events().collect { events += it }
        }
        try {
            generator.startTrack(TRACK_ID)
            advanceUntilIdle()
        } finally {
            collector.cancel()
            generator.release()
        }
        return Run(events, bufferManager.sent)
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

    /** Plays [segments] back to back; audible frames carry a per-frame value so order is checkable. */
    private class ScriptedSource(
        override val sampleRate: Int,
        segments: List<Segment>,
    ) : PcmTrackSource {
        private val pcm = expectedPcm(*segments.toTypedArray())
        private var cursor = 0

        override val totalFrames: Long? = null
        override val loudnessLufs = Double.NaN
        override val truePeakDbtp = Double.NEGATIVE_INFINITY
        override val isOver: Boolean get() = cursor >= pcm.size

        override suspend fun readFrames(buffer: ShortArray): Int {
            val shorts = minOf(buffer.size, pcm.size - cursor)
            pcm.copyInto(buffer, 0, cursor, cursor + shorts)
            cursor += shorts
            return shorts / SHORTS_PER_FRAME
        }

        override suspend fun seek(framePosition: Long) = Unit

        override fun getLastError(): String? = null

        override suspend fun close() = Unit
    }

    /**
     * A pool with exactly one buffer: [getNextEmptyBuffer] suspends until the buffer comes back,
     * which happens when it is sent (the fake consumer drains it at once). Asking twice before
     * sending deadlocks, exactly as the real one-buffer pool would.
     */
    private class OneBufferPool : ProducerBufferManager {
        val sent: MutableList<AudioBuffer> = mutableListOf()
        private val pool = Channel<ShortArray>(1).apply { trySend(ShortArray(BUFFER_SHORTS)) }

        override suspend fun setSampleRate(sampleRate: Int) = Unit

        override suspend fun getNextEmptyBuffer(): ShortArray = pool.receive()

        override suspend fun sendAudioBuffer(audioBuffer: AudioBuffer) {
            sent += audioBuffer.copy(data = audioBuffer.data.copyOf())
            pool.send(audioBuffer.data)
        }

        override fun discardBefore(seek: Int) = Unit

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
        const val AUDIBLE_BASE = 100
        const val AUDIBLE_SPAN = 1_000

        fun expectedPcm(vararg segments: Segment): ShortArray {
            val pcm = ShortArray(segments.sumOf { it.frames } * SHORTS_PER_FRAME)
            var frame = 0
            segments.forEach { segment ->
                repeat(segment.frames) {
                    if (segment is Segment.Audible) {
                        val value = (AUDIBLE_BASE + frame % AUDIBLE_SPAN).toShort()
                        pcm[frame * SHORTS_PER_FRAME] = value
                        pcm[frame * SHORTS_PER_FRAME + 1] = value
                    }
                    frame++
                }
            }
            return pcm
        }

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
