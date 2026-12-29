package net.sigmabeta.chipbox.player.generator

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ProducerBufferManager
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.sage.logging.BluntHatchet

/**
 * The cache writer runs on another thread, so its audio can arrive right after a read that found none, and
 * before the generator asks whether the source is still rendering. That read isn't the end of anything.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseGeneratorRenderRaceTest {

    @Test
    fun `audio that arrives just after the first read came back empty is played`() = runTest {
        val played = play(RacingSource(framesBeforeRace = 0))

        assertEquals(emptyList(), played.errors)
        assertEquals(listOf(List(BUFFER_SHORTS) { AUDIBLE }), played.buffers)
    }

    @Test
    fun `audio that arrives just after a read for the rest of a buffer came back empty fills it`() = runTest {
        val played = play(RacingSource(framesBeforeRace = 3))

        assertEquals(emptyList(), played.errors)
        assertEquals(listOf(List(BUFFER_SHORTS) { AUDIBLE }), played.buffers)
    }

    @Test
    fun `a render that fails just after a read came back empty ends the wait`() = runTest {
        val played = play(RacingSource(framesBeforeRace = 0, failure = "the core crashed"))

        assertEquals(listOf("the core crashed"), played.errors)
        assertTrue(played.buffers.isEmpty())
    }

    private class Played(val buffers: List<List<Short>>, val errors: List<String>)

    private suspend fun TestScope.play(source: PcmTrackSource): Played {
        val buffers = mutableListOf<List<Short>>()
        val errors = mutableListOf<String>()
        val generator = TestGenerator(source, buffers, StandardTestDispatcher(testScheduler))
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            generator.events().collect { if (it is GeneratorEvent.Error) errors += it.message }
        }
        generator.startTrack(1L)
        advanceUntilIdle()
        generator.release()
        return Played(buffers, errors)
    }

    /** One buffer of audio, of which the writer adds what follows [framesBeforeRace] at the end of the first
     *  read that finds nothing. With a [failure] it fails there instead. */
    private class RacingSource(framesBeforeRace: Int, private val failure: String? = null) : PcmTrackSource {
        private var rendered = framesBeforeRace
        private var cursor = 0
        private var error: String? = null
        override val sampleRate = 1_000
        override val totalFrames: Long? = null
        override val isOver get() = cursor == FRAMES
        override val awaitingRender get() = error == null && cursor == rendered && rendered < FRAMES

        override suspend fun readFrames(buffer: ShortArray): Int {
            val frames = minOf(rendered - cursor, buffer.size / 2)
            buffer.fill(AUDIBLE, 0, frames * 2)
            cursor += frames
            if (frames == 0) {
                if (failure == null) rendered = FRAMES else error = failure
            }
            return frames
        }

        override suspend fun seek(framePosition: Long) = Unit

        override fun getLastError(): String? = error

        override suspend fun close() = Unit
    }

    private class TestGenerator(
        source: PcmTrackSource,
        sent: MutableList<List<Short>>,
        dispatcher: CoroutineDispatcher,
    ) : BaseGenerator(
        FakeRepository(mapOf(1L to TRACK)),
        ContentSourceRegistry(emptySet()),
        object : ProducerBufferManager {
            override suspend fun setSampleRate(sampleRate: Int) = Unit
            override suspend fun getNextEmptyBuffer() = ShortArray(BUFFER_SHORTS)
            override suspend fun sendAudioBuffer(audioBuffer: AudioBuffer) {
                sent += audioBuffer.data.toList()
            }
            override fun discardBefore(seek: Int) = Unit

            override suspend fun reset() = Unit
        },
        BluntHatchet(),
        dispatcher,
    ) {
        override val pcmSourceFactory = object : PcmTrackSource.Factory {
            override val requiresContent = false
            override suspend fun open(track: Track, bytes: ByteArray): PcmTrackSource = source
        }
    }

    private companion object {
        const val FRAMES = 8
        const val BUFFER_SHORTS = FRAMES * 2
        const val AUDIBLE: Short = 1_000

        val TRACK = Track(
            id = 1L,
            path = "/library/1.psf",
            source = "test",
            title = "Track 1",
            trackLengthMs = 8L,
            trackNumber = 0,
            fadeLengthMs = 0L,
            game = null,
            artists = null,
            platform = Platform.OTHER,
        )
    }
}
