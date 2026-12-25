package net.sigmabeta.chipbox.player.generator

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ProducerBufferManager
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.sage.logging.BluntHatchet

/** Whether a seek still counts: once the generator has found a track over, it renders no more of it. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseGeneratorSeekTest {

    @Test
    fun `a seek in a track that has not ended counts and also one past its end`() = runTest {
        val rig = Rig(this)
        rig.start(1L)

        assertTrue(rig.generator.seek(500L))
        assertTrue(rig.generator.seek(5_000L), "the end isn't found yet")
        assertEquals(0, rig.trackChanges)
        rig.generator.release()
    }

    @Test
    fun `a seek back before the end is found keeps the track going`() = runTest {
        val rig = Rig(this)
        rig.start(1L)
        rig.generator.seek(5_000L)

        assertTrue(rig.generator.seek(0L))
        rig.takeBuffer()

        assertEquals(0, rig.trackChanges)
        rig.generator.release()
    }

    @Test
    fun `a seek back once the end is found comes too late until the next track is open`() = runTest {
        val rig = Rig(this)
        rig.start(1L)
        rig.generator.seek(5_000L)
        rig.takeBuffer()
        assertEquals(1, rig.trackChanges)

        assertFalse(rig.generator.seek(0L))

        rig.start(2L)
        assertTrue(rig.generator.seek(0L), "this is about the next track")
        rig.generator.release()
    }

    /** A generator with a buffer pool of one, so that it goes on only when that is taken. */
    private class Rig(private val scope: TestScope) {
        private val pool = OneBufferPool()
        var trackChanges = 0
            private set

        val generator: Generator = TestGenerator(pool, StandardTestDispatcher(scope.testScheduler))

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                generator.events().collect { if (it is GeneratorEvent.TrackChange) trackChanges++ }
            }
        }

        /** Loads [trackId] and renders its first buffer. */
        suspend fun start(trackId: Long) {
            generator.startTrack(trackId)
            scope.runCurrent()
        }

        fun takeBuffer() {
            pool.giveBack()
            scope.runCurrent()
        }
    }

    private class TestGenerator(
        bufferManager: ProducerBufferManager,
        dispatcher: CoroutineDispatcher,
    ) : BaseGenerator(
        FakeRepository(listOf(1L, 2L).associateWith(::trackOf)),
        ContentSourceRegistry(emptySet()),
        bufferManager,
        BluntHatchet(),
        dispatcher,
    ) {
        override val pcmSourceFactory = object : PcmTrackSource.Factory {
            override val requiresContent = false
            override suspend fun open(track: Track, bytes: ByteArray): PcmTrackSource = OneSecondSource()
        }
    }

    private class OneSecondSource : PcmTrackSource {
        private var cursor = 0L
        override val sampleRate = 44_100
        override val totalFrames = 44_100L
        override val isOver get() = cursor >= totalFrames

        override suspend fun readFrames(buffer: ShortArray): Int {
            val frames = (totalFrames - cursor).coerceIn(0L, buffer.size / 2L).toInt()
            buffer.fill(1_000)
            cursor += frames
            return frames
        }

        override suspend fun seek(framePosition: Long) {
            cursor = framePosition
        }

        override fun getLastError(): String? = null

        override suspend fun close() = Unit
    }

    private class OneBufferPool : ProducerBufferManager {
        private val empty = Channel<ShortArray>(Channel.UNLIMITED)

        fun giveBack() = empty.trySend(ShortArray(8))

        // Each track gets one buffer.
        override suspend fun setSampleRate(sampleRate: Int) {
            giveBack()
        }

        override suspend fun getNextEmptyBuffer(): ShortArray = empty.receive()

        override suspend fun sendAudioBuffer(audioBuffer: AudioBuffer) = Unit

        override suspend fun reset() = Unit
    }

    private companion object {
        fun trackOf(id: Long) = Track(
            id = id,
            path = "/library/$id.psf",
            source = "test",
            title = "Track $id",
            trackLengthMs = 1_000L,
            trackNumber = 0,
            fadeLengthMs = 0L,
            game = null,
            artists = null,
            platform = Platform.OTHER,
        )
    }
}
