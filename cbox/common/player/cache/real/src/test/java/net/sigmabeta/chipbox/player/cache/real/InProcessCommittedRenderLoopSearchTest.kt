package net.sigmabeta.chipbox.player.cache.real

import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.cache.fake.ScriptedSource
import net.sigmabeta.chipbox.player.cache.fake.Segment
import net.sigmabeta.chipbox.player.cache.fake.SyntheticEmulator
import net.sigmabeta.chipbox.player.cache.fake.SyntheticMusic
import net.sigmabeta.chipbox.player.cache.fake.parityTrack
import net.sigmabeta.chipbox.player.common.LoopDetection
import net.sigmabeta.chipbox.player.emulators.RENDER_BUFFER_FRAMES
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** When a searching render sends its [RenderStep.LoopSearched]. The answers themselves are the detector's. */
internal class InProcessCommittedRenderLoopSearchTest {

    @Test
    fun `a track that ends or falls silent sends its end just before it finishes`() = runTest {
        val tone = Segment.Tone(frames = 10 * RATE, amplitude = 8_000.0)
        for (segments in listOf(listOf(tone), listOf(tone, Segment.Silence(frames = 8 * RATE)))) {
            val steps = steps(segments, searchForLoop = true)

            assertIs<RenderStep.Finished>(steps.last())
            val end = assertIs<LoopDetection.Ended>(assertIs<RenderStep.LoopSearched>(steps[steps.size - 2]).detection)
            assertEquals(10.0 * RATE, end.endFrame.toDouble(), 1.0)
            assertEquals(1, steps.count { it is RenderStep.LoopSearched })
        }
    }

    @Test
    fun `the 5 minute limit counts a held gap, and the answer follows the chunk that reached it`() = runTest {
        val steps = steps(GappedMusic(), searchForLoop = true)

        val answer = steps.indexOfFirst { it is RenderStep.LoopSearched }
        val committed = steps.take(answer).filterIsInstance<RenderStep.Chunk>()
            .sumOf { it.zeroFramesBefore + it.frames }
        assertEquals(LoopDetection.NoLoop, assertIs<RenderStep.LoopSearched>(steps[answer]).detection)
        assertEquals(300.0 * RATE, committed.toDouble(), RENDER_BUFFER_FRAMES.toDouble())
        assertEquals(1, steps.count { it is RenderStep.LoopSearched })
        assertIs<RenderStep.Chunk>(steps[answer + 1])
    }

    @Test
    fun `a loop held back for the ending check goes out before the failure`() = runTest {
        val core = SyntheticEmulator(RATE, loopSeconds = 4, endFrame = 100L * RATE, error = "core exploded")
        val failed = steps(SyntheticSource(core))

        assertIs<RenderStep.Failed>(failed.last())
        assertIs<LoopDetection.Found>(assertIs<RenderStep.LoopSearched>(failed[failed.size - 2]).detection)
        assertEquals(1, failed.count { it is RenderStep.LoopSearched })
    }

    @Test
    fun `a render that fails, or wasn't asked to search, sends no answer`() = runTest {
        val tone = listOf(Segment.Tone(frames = 10 * RATE, amplitude = 8_000.0))

        val failed = steps(tone, searchForLoop = true, error = "core exploded")
        assertIs<RenderStep.Failed>(failed.last())
        assertEquals(0, failed.count { it is RenderStep.LoopSearched })

        assertEquals(0, steps(tone, searchForLoop = false).count { it is RenderStep.LoopSearched })
    }

    @Test
    fun `a failing render reports every frame it rendered, held silence included`() = runTest {
        val music = listOf(Segment.Tone(frames = 10 * RATE, amplitude = 8_000.0), Segment.Silence(frames = 4 * RATE))

        val failed = assertIs<RenderStep.Failed>(steps(music, searchForLoop = true, error = "core exploded").last())
        assertEquals("core exploded", failed.message)
        assertEquals(14L * RATE, failed.framesRendered)

        val source = ScriptedSource(music, "core exploded", RATE, toneHz = 441.0)
        val throwing = object : PcmTrackSource by source {
            override suspend fun readFrames(buffer: ShortArray): Int =
                source.readFrames(buffer).also { check(it > 0) { "core crashed" } }
        }
        val crashed = assertIs<RenderStep.Failed>(steps(throwing, searchForLoop = true).last())
        assertEquals("Writer crash: core crashed", crashed.message)
        assertEquals(14L * RATE, crashed.framesRendered)
    }

    private suspend fun steps(
        segments: List<Segment>,
        searchForLoop: Boolean,
        error: String? = null,
    ): List<RenderStep> = steps(ScriptedSource(segments, error, RATE, toneHz = 441.0), searchForLoop)

    private suspend fun steps(source: PcmTrackSource, searchForLoop: Boolean = true): List<RenderStep> {
        val render = InProcessCommittedRender(source, searchForLoop)
        val steps = mutableListOf<RenderStep>()
        do steps += render.next() while (steps.last() !is RenderStep.Finished && steps.last() !is RenderStep.Failed)
        return steps
    }

    /** Plays [core] until it stops. */
    private class SyntheticSource(private val core: SyntheticEmulator) : PcmTrackSource {
        init {
            core.loadTrack(parityTrack(305_000L))
        }

        override val sampleRate = RATE
        override val totalFrames: Long? = null
        override val isOver get() = core.trackOver
        override suspend fun readFrames(buffer: ShortArray): Int = core.generateBuffer(buffer)
        override suspend fun seek(framePosition: Long) = throw UnsupportedOperationException()
        override fun getLastError(): String? = core.getLastError()
        override suspend fun close() = Unit
    }

    /** 310 s that never repeat, with 4 s of silence after every 100 s. */
    private class GappedMusic : PcmTrackSource {
        private val music = SyntheticMusic(RATE, loopSeconds = null)
        private var frame = 0L

        override val sampleRate = RATE
        override val totalFrames: Long? = null
        override val isOver get() = frame >= 310L * RATE

        override suspend fun readFrames(buffer: ShortArray): Int {
            if (isOver) return 0
            for (i in 0 until buffer.size / 2) {
                val sample = if (frame / RATE % 104 >= 100) 0 else music.sampleAt(frame)
                buffer[i * 2] = sample
                buffer[i * 2 + 1] = sample
                frame++
            }
            return buffer.size / 2
        }

        override suspend fun seek(framePosition: Long) = throw UnsupportedOperationException()
        override fun getLastError(): String? = null
        override suspend fun close() = Unit
    }

    private companion object {
        const val RATE = 8_000
    }
}
