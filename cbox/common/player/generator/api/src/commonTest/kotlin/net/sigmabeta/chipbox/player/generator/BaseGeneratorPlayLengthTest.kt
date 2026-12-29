package net.sigmabeta.chipbox.player.generator

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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

/** A source whose length changes while it is open: where buffers fade, and where an old offset goes. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseGeneratorPlayLengthTest {

    @Test
    fun `buffers fade at the track's length until the source has another`() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.takeBuffer()
        rig.source.playLengthMs = 700L
        rig.takeBuffer()

        assertEquals(listOf(1_000L, 1_000L, 700L), rig.fadeStarts)
        rig.generator.release()
    }

    @Test
    fun `a length found while a buffer is read counts for that buffer`() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.source.duringNextRead = { rig.source.playLengthMs = 700L }
        rig.takeBuffer()

        assertEquals(listOf(1_000L, 700L), rig.fadeStarts)
        rig.generator.release()
    }

    @Test
    fun `an offset inside the track or its fade is sought to`() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.source.playLengthMs = 700L

        for (offset in listOf(0L, 500L, 700L, 899L)) {
            assertEquals(offset, rig.generator.seekOrRestart(offset, chosenLengthMs = 1_000L))
            assertEquals(offset, rig.source.cursor)
        }
        rig.generator.release()
    }

    @Test
    fun `an offset past the end the track has by now starts it over`() = runTest {
        val rig = Rig(this)
        rig.start()
        assertEquals(950L, rig.generator.seekOrRestart(950L, chosenLengthMs = 1_000L))
        rig.source.playLengthMs = 700L

        assertEquals(0L, rig.generator.seekOrRestart(950L, chosenLengthMs = 1_000L))
        rig.takeBuffer()
        rig.takeBuffer()

        assertEquals(listOf(0L, 4L), rig.sent.takeLast(2).map { it.frameIndex })
        rig.generator.release()
    }

    @Test
    fun `an offset that is past the end for another reason stays there`() = runTest {
        val rig = Rig(this)
        rig.start()

        // The length is the same, but the audio ends before it.
        rig.source.audioEndMs = 800L
        assertEquals(900L, rig.generator.seekOrRestart(900L, chosenLengthMs = 1_000L))

        rig.source.playLengthMs = 700L
        assertEquals(1_000L, rig.generator.seekOrRestart(1_000L, chosenLengthMs = 1_000L), "the end shown then")
        assertEquals(950L, rig.generator.seekOrRestart(950L, chosenLengthMs = null), "nothing was shown")
        assertEquals(950L, rig.generator.seekOrRestart(950L, chosenLengthMs = 700L), "it was as short then")
        assertEquals(true, rig.generator.seek(950L))
        assertEquals(950L, rig.source.cursor)
        rig.generator.release()
    }

    @Test
    fun `a position that was reached starts the track over when that is over there`() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.source.playLengthMs = 700L

        assertEquals(899L, rig.generator.seekOrRestart(899L, Generator.REACHED_POSITION))
        assertEquals(0L, rig.generator.seekOrRestart(1_100L, Generator.REACHED_POSITION))
        rig.generator.release()
    }

    @Test
    fun `an offset comes too late once the end was found`() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.generator.seek(5_000L)
        rig.takeBuffer()

        assertNull(rig.generator.seekOrRestart(500L, chosenLengthMs = 1_000L))
        assertNull(rig.generator.seekOrRestart(5_000L, Generator.REACHED_POSITION))
        rig.generator.release()
    }

    /** A generator with a buffer pool of one, so that it goes on only when that is taken. */
    private class Rig(private val scope: TestScope) {
        private val pool = OneBufferPool()
        val source = ShrinkingSource()
        val generator: Generator = TestGenerator(pool, source, StandardTestDispatcher(scope.testScheduler))
        val sent get() = pool.sent
        val fadeStarts get() = sent.map { it.fadeStartMs }

        suspend fun start() {
            generator.startTrack(TRACK.id)
            scope.runCurrent()
        }

        fun takeBuffer() {
            pool.giveBack()
            scope.runCurrent()
        }
    }

    private class TestGenerator(
        bufferManager: ProducerBufferManager,
        source: PcmTrackSource,
        dispatcher: CoroutineDispatcher,
    ) : BaseGenerator(
        FakeRepository(mapOf(TRACK.id to TRACK)),
        ContentSourceRegistry(emptySet()),
        bufferManager,
        BluntHatchet(),
        dispatcher,
    ) {
        override val pcmSourceFactory = object : PcmTrackSource.Factory {
            override val requiresContent = false
            override suspend fun open(track: Track, bytes: ByteArray): PcmTrackSource = source
        }
    }

    /** One frame per millisecond. */
    private class ShrinkingSource : PcmTrackSource {
        var cursor = 0L
            private set
        var duringNextRead: (() -> Unit)? = null
        override var playLengthMs: Long? = null
        var audioEndMs = Long.MAX_VALUE
        override val sampleRate = 1_000
        override val totalFrames: Long? = null
        private val endFrame
            get() = minOf(audioEndMs, (playLengthMs ?: TRACK.trackLengthMs) + TRACK.fadeLengthMs)
        override val isOver get() = cursor >= endFrame

        override suspend fun readFrames(buffer: ShortArray): Int {
            val frames = (endFrame - cursor).coerceIn(0L, buffer.size / 2L).toInt()
            buffer.fill(1_000, 0, frames * 2)
            cursor += frames
            duringNextRead?.also { duringNextRead = null }?.invoke()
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

        fun giveBack() = empty.trySend(ShortArray(8))

        override suspend fun setSampleRate(sampleRate: Int) {
            giveBack()
        }

        override suspend fun getNextEmptyBuffer(): ShortArray = empty.receive()

        override suspend fun sendAudioBuffer(audioBuffer: AudioBuffer) {
            sent += audioBuffer
        }

        override fun discardBefore(seek: Int) = Unit

        override suspend fun reset() = Unit
    }

    private companion object {
        val TRACK = Track(
            id = 1L,
            path = "/library/1.psf",
            source = "test",
            title = "Track 1",
            trackLengthMs = 1_000L,
            trackNumber = 0,
            fadeLengthMs = 200L,
            game = null,
            artists = null,
            platform = Platform.OTHER,
        )
    }
}
