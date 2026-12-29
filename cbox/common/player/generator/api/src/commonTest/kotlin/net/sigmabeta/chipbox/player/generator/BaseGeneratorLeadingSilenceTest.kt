package net.sigmabeta.chipbox.player.generator

import kotlin.test.Test
import kotlin.test.assertEquals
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
import net.sigmabeta.sage.logging.Hatchet

/** A track that opens with silence: position 0 is its first sound, whichever way playback gets there. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseGeneratorLeadingSilenceTest {

    @Test
    fun `a position is the same place in the audio after a start a restart and a seek`() = runTest {
        val rig = Rig(this)
        rig.start()
        rig.takeBuffer()
        rig.generator.seek(0L)
        rig.takeBuffer()
        rig.generator.seek(500L)
        rig.takeBuffer()
        rig.takeBuffer()

        assertEquals(
            listOf(0L to 10L, 4L to 14L, 0L to 10L, 500L to 510L, 504L to 514L),
            rig.sent.map { it.frameIndex to it.sourceFrame() },
        )
        rig.generator.release()
    }

    @Test
    fun `a seek while the silence is still being read counts from the first sound`() = runTest {
        for (targetMs in listOf(0L, 500L)) {
            val rig = Rig(this)
            rig.source.duringNextRead = { rig.generator.seek(targetMs) }
            rig.start()
            rig.takeBuffer()

            assertEquals(
                listOf(targetMs to targetMs + SILENT_MS, targetMs + 4L to targetMs + 4L + SILENT_MS),
                rig.sent.map { it.frameIndex to it.sourceFrame() },
            )
            rig.generator.release()
        }
    }

    @Test
    fun `the audio ends with the fade`() = runTest {
        for (foundMs in listOf(null, 700L)) {
            val rig = Rig(this)
            rig.start()
            rig.takeBuffer()
            rig.source.playLengthMs = foundMs
            while (rig.trackChanges == 0) rig.takeBuffer()

            val last = rig.sent.last { it.data[0] > 0 }
            val endMs = last.frameIndex + last.data.count { it > 0 } / 2
            assertEquals(last.fadeStartMs + last.fadeLengthMs, endMs, "length found: $foundMs")
            rig.generator.release()
        }
    }

    @Test
    fun `a position that was reached starts the track over at its first sound when it is over there`() = runTest {
        val rig = Rig(this)
        rig.start()

        val lastMs = TRACK.trackLengthMs + TRACK.fadeLengthMs - SILENT_MS - 1L
        assertEquals(lastMs, rig.generator.seekOrRestart(lastMs, Generator.REACHED_POSITION))
        rig.source.playLengthMs = 700L
        assertEquals(0L, rig.generator.seekOrRestart(lastMs, Generator.REACHED_POSITION))
        rig.takeBuffer()

        assertEquals(0L to 10L, rig.sent.last().let { it.frameIndex to it.sourceFrame() })
        rig.generator.release()
    }

    @Test
    fun `a place before the shown end that is past the last sound plays what is shown to be left`() = runTest {
        val rig = Rig(this, TRACK.copy(fadeLengthMs = 0L))
        rig.start()

        // The last sound is at 989 ms, and the length on screen is 1,000 ms.
        val shownMs = TRACK.trackLengthMs
        assertEquals(985L, rig.generator.seekOrRestart(995L, chosenLengthMs = shownMs))
        rig.takeBuffer()
        assertEquals(985L to 995L, rig.sent.last().let { it.frameIndex to it.sourceFrame() })

        assertEquals(989L, rig.generator.seekOrRestart(989L, chosenLengthMs = shownMs), "there is a sound there")
        assertEquals(shownMs, rig.generator.seekOrRestart(shownMs, chosenLengthMs = shownMs), "the end")
        rig.takeBuffer()
        assertEquals(1, rig.trackChanges)
        rig.generator.release()
    }

    @Test
    fun `a track that gets shorter before its first sound is found still starts over`() = runTest {
        val rig = Rig(this)
        rig.source.duringNextRead = {
            assertEquals(950L, rig.generator.seekOrRestart(950L, chosenLengthMs = TRACK.trackLengthMs))
            rig.source.playLengthMs = 700L
        }
        rig.start()

        assertEquals(listOf(0L to 10L), rig.sent.map { it.frameIndex to it.sourceFrame() })
        assertEquals(0, rig.trackChanges)
        rig.generator.release()
    }

    @Test
    fun `the log gives the whole length that was trimmed`() = runTest {
        val log = mutableListOf<String>()
        val rig = Rig(this, hatchet = RecordingHatchet(log))
        rig.start()

        assertTrue(log.any { "trimmed 10 frame(s) of leading silence" in it }, "$log")
        rig.generator.release()
    }

    @Test
    fun `what is cached counts from the first sound too`() = runTest {
        val rig = Rig(this)
        rig.source.cachedFrames = 500L
        rig.start()
        assertEquals(500L - SILENT_MS, rig.events.filterIsInstance<GeneratorEvent.Emitting>().last().cachedMs)

        rig.source.isStarved = true
        rig.takeBuffer()
        assertEquals(GeneratorEvent.Rendering(500L - SILENT_MS), rig.events.last())
        rig.generator.release()
    }

    /** The frame of the source that this buffer starts with. */
    private fun AudioBuffer.sourceFrame() = data[0].toLong() - AUDIBLE

    /** A generator with a buffer pool of one, so that it goes on only when that is taken. */
    private class Rig(
        private val scope: TestScope,
        private val track: Track = TRACK,
        hatchet: Hatchet = BluntHatchet(),
    ) {
        private val pool = OneBufferPool()
        val source = SilentStartSource(track)
        val generator: Generator =
            TestGenerator(track, pool, source, hatchet, StandardTestDispatcher(scope.testScheduler))
        val sent get() = pool.sent
        val events = mutableListOf<GeneratorEvent>()
        val trackChanges get() = events.count { it is GeneratorEvent.TrackChange }

        init {
            scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
                generator.events().collect { events += it }
            }
        }

        suspend fun start() {
            generator.startTrack(track.id)
            scope.runCurrent()
        }

        fun takeBuffer() {
            pool.giveBack()
            scope.runCurrent()
        }
    }

    private class TestGenerator(
        track: Track,
        bufferManager: ProducerBufferManager,
        source: PcmTrackSource,
        hatchet: Hatchet,
        dispatcher: CoroutineDispatcher,
    ) : BaseGenerator(
        FakeRepository(mapOf(track.id to track)),
        ContentSourceRegistry(emptySet()),
        bufferManager,
        hatchet,
        dispatcher,
    ) {
        override val pcmSourceFactory = object : PcmTrackSource.Factory {
            override val requiresContent = false
            override suspend fun open(track: Track, bytes: ByteArray): PcmTrackSource = source
        }
    }

    /** One frame per millisecond: [SILENT_MS] of silence, then samples of [AUDIBLE] more than their frame. */
    private class SilentStartSource(private val track: Track) : PcmTrackSource {
        private var cursor = 0L

        /** Runs once, before the cursor moves past what was read. */
        var duringNextRead: (suspend () -> Unit)? = null
        override var playLengthMs: Long? = null
        override var cachedFrames = 0L

        /** Its render is behind the cursor for now. */
        var isStarved = false
        override val awaitingRender get() = isStarved
        override val sampleRate = 1_000
        override val totalFrames: Long? = null
        private val endFrame get() = (playLengthMs ?: track.trackLengthMs) + track.fadeLengthMs
        override val isOver get() = cursor >= endFrame

        override suspend fun readFrames(buffer: ShortArray): Int {
            if (isStarved) return 0
            val frames = (endFrame - cursor).coerceIn(0L, buffer.size / 2L).toInt()
            for (i in 0 until frames * 2) {
                val frame = cursor + i / 2
                buffer[i] = if (frame < SILENT_MS) 0 else (AUDIBLE + frame).toShort()
            }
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

    private class RecordingHatchet(private val log: MutableList<String>) : Hatchet by BluntHatchet() {
        override fun i(message: String) {
            log += message
        }
    }

    private companion object {
        /** Two buffers and a half. */
        const val SILENT_MS = 10L
        const val AUDIBLE = 1_000L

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
