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

    // ---- a seek that lands while a buffer is being read ----

    @Test
    fun `a seek back while the end is being read goes on from there`() = runTest {
        val rig = Rig(this)
        rig.start(1L)
        rig.generator.seek(5_000L)

        rig.source.duringNextRead = { assertTrue(rig.generator.seek(0L)) }
        rig.takeBuffer()

        assertEquals(emptyList(), rig.errors)
        assertEquals(listOf(0L to 0L, 0L to 0L), rig.sent)
        assertEquals(0, rig.trackChanges)
        rig.generator.release()
    }

    @Test
    fun `a buffer read across a seek is read again from the target`() = runTest {
        val rig = Rig(this)
        rig.start(1L)

        rig.source.duringNextRead = { rig.generator.seek(500L) }
        rig.takeBuffer()
        rig.takeBuffer()

        assertEquals(listOf(0L to 0L, 22_050L to 22_050L, 22_054L to 22_054L), rig.sent)
        rig.generator.release()
    }

    @Test
    fun `a seek past the end leaves nothing of a buffer being read`() = runTest {
        val rig = Rig(this)
        rig.start(1L)

        rig.source.duringNextRead = { rig.generator.seek(5_000L) }
        rig.takeBuffer()

        assertEquals(listOf(0L to 0L, 220_500L to -AUDIBLE), rig.sent, "the last one is silent")
        assertEquals(1, rig.trackChanges)
        rig.generator.release()
    }

    @Test
    fun `a source with nothing to give still fails once after a seek`() = runTest {
        val rig = Rig(this)
        rig.start(1L)

        rig.source.isEmpty = true
        rig.source.duringNextRead = { rig.generator.seek(500L) }
        rig.takeBuffer()

        assertEquals(listOf("Source returned 0 frames."), rig.errors)
        assertEquals(listOf(0L to 0L), rig.sent)
        rig.generator.release()
    }

    @Test
    fun `a buffer rendered before a seek is told apart from one of the target`() = runTest {
        val rig = Rig(this)
        rig.start(1L)

        // The first is rendered, but still on its way to the queue, when the seek comes.
        rig.beforeNextSend = { rig.generator.seek(500L) }
        rig.takeBuffer()
        rig.takeBuffer()

        assertEquals(listOf(0L, 4L, 22_050L), rig.sent.map { it.first })
        assertEquals(listOf(true, true, false), rig.isStale)
        rig.generator.release()
    }

    /** A generator with a buffer pool of one, so that it goes on only when that is taken. */
    private class Rig(private val scope: TestScope) {
        private val pool = OneBufferPool()
        private val testGenerator = TestGenerator(pool, StandardTestDispatcher(scope.testScheduler))
        val generator: Generator = testGenerator
        val source get() = testGenerator.source
        val errors = mutableListOf<String>()
        var trackChanges = 0
            private set

        /** The frame each buffer was sent as, and the one its audio is from. */
        val sent get() = pool.sent.map { it.frameIndex to it.data[0].toLong() - AUDIBLE }

        /** Whether each buffer sent is one that the consumer doesn't get any more. */
        val isStale get() = pool.sent.map { it.seek < pool.oldestSeek }

        var beforeNextSend by pool::beforeNextSend

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                generator.events().collect {
                    if (it is GeneratorEvent.TrackChange) trackChanges++
                    if (it is GeneratorEvent.Error) errors += it.message
                }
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
        lateinit var source: OneSecondSource

        override val pcmSourceFactory = object : PcmTrackSource.Factory {
            override val requiresContent = false
            override suspend fun open(track: Track, bytes: ByteArray): PcmTrackSource =
                OneSecondSource().also { source = it }
        }
    }

    /** Every sample is [AUDIBLE] more than the number of the frame its read starts at. */
    private class OneSecondSource : PcmTrackSource {
        private var cursor = 0L
        var isEmpty = false

        /** Runs once, before the cursor moves past what was read. */
        var duringNextRead: (suspend () -> Unit)? = null
        override val sampleRate = 44_100
        override val totalFrames = 44_100L
        override val isOver get() = cursor >= totalFrames

        override suspend fun readFrames(buffer: ShortArray): Int {
            val frames = if (isEmpty) 0 else (totalFrames - cursor).coerceIn(0L, buffer.size / 2L).toInt()
            if (frames > 0) buffer.fill((cursor + AUDIBLE).toShort())
            duringNextRead?.also { duringNextRead = null }?.invoke()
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
        val sent = mutableListOf<AudioBuffer>()

        var oldestSeek = 0
            private set

        /** Runs once, with a buffer that isn't in the queue yet. */
        var beforeNextSend: (suspend () -> Unit)? = null

        fun giveBack() = empty.trySend(ShortArray(8))

        // Each track gets one buffer.
        override suspend fun setSampleRate(sampleRate: Int) {
            giveBack()
        }

        override suspend fun getNextEmptyBuffer(): ShortArray = empty.receive()

        override suspend fun sendAudioBuffer(audioBuffer: AudioBuffer) {
            beforeNextSend?.also { beforeNextSend = null }?.invoke()
            sent += audioBuffer
        }

        override fun discardBefore(seek: Int) {
            oldestSeek = seek
        }

        override suspend fun reset() = Unit
    }

    private companion object {
        /** Loud enough not to be trimmed as leading silence. */
        const val AUDIBLE = 1_000L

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
