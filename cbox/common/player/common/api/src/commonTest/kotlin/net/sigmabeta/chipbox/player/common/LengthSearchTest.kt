package net.sigmabeta.chipbox.player.common

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LengthSearchTest {

    // ---- a loop ----

    @Test
    fun `a loop is answered once the song had until 3 minutes 30 to end`() {
        val run = Run(looping)

        assertLoops(run.untilSecond(300))
        assertEquals(210.0 * RATE, run.frames.toDouble(), BUFFER.toDouble())
        assertEquals(run.answer, run.search.onFinished(), "the first answer is final")
    }

    @Test
    fun `a loop confirmed after 3 minutes 30 is answered at once`() {
        val run = Run(Song(loopSeconds = 110))

        val found = assertIs<LoopDetection.Found>(run.untilSecond(300))
        assertTrue(found.confirmSec > 210.0)
        assertEquals(found.confirmSec * RATE, run.frames.toDouble(), BUFFER.toDouble())
    }

    @Test
    fun `a failure gives the loop that was held back and nothing before there is one`() {
        assertEquals(LoopDetection.Searching, Run(looping).apply { untilSecond(40) }.search.onFailed())

        val run = Run(looping)
        assertEquals(LoopDetection.Searching, run.untilSecond(100))
        assertLoops(run.search.onFailed())
    }

    // ---- the render ends ----

    @Test
    fun `a render that ends before 3 minutes 30 ends the song with a loop before that or without`() {
        for (endSecond in listOf(30, 100, 209)) {
            val run = Run(looping)
            assertEquals(LoopDetection.Searching, run.untilSecond(endSecond))
            assertEquals(LoopDetection.Ended(endSecond * RATE), run.search.onFinished())
        }
    }

    @Test
    fun `the silence or held level a render ends in isn't part of the song`() {
        for (level in listOf<Short>(0, 125)) {
            val run = Run(looping.with(30..99, level))
            run.untilSecond(33)
            assertEquals(LoopDetection.Ended(30 * RATE), run.search.onFinished(), "level $level")
        }
    }

    @Test
    fun `a render without a frame has no length`() {
        assertEquals(LoopDetection.NoLoop, LengthSearch(RATE.toInt()).onFinished())
    }

    // ---- a held level ----

    @Test
    fun `a level held for 5 seconds ends the song where that began`() {
        for (second in listOf(20, 100)) {
            val run = Run(looping.with(second..second + 4, 125))
            assertEquals(LoopDetection.Ended(second * RATE), run.untilSecond(300))
            assertEquals((second + 5.0) * RATE, run.frames.toDouble(), BUFFER.toDouble())
        }
    }

    @Test
    fun `a level held for less is ordinary audio`() {
        assertLoops(Run(looping.with(20..23, 125)).untilSecond(300))
        val almost = Song(loopSeconds = 4, holds = listOf(Hold(20 * RATE, 25 * RATE - 1, 125)))
        assertLoops(Run(almost).untilSecond(300))
    }

    @Test
    fun `channels held at different levels are held`() {
        val run = Run(looping.with(20..99, 125), rightOffset = 300)
        assertEquals(LoopDetection.Ended(20 * RATE), run.untilSecond(300))
    }

    @Test
    fun `a level held from the start isn't an ending`() {
        val run = Run(looping.with(0..7, 125))
        assertEquals(LoopDetection.Searching, run.untilSecond(30))
        assertEquals(LoopDetection.Ended(30 * RATE), run.search.onFinished())
    }

    @Test
    fun `silence or a level and then another level before the music isn't an ending`() {
        for (before in listOf<Short>(0, 60)) {
            assertLoops(Run(looping.with(0..0, before).with(1..7, 125)).untilSecond(300))
        }
    }

    @Test
    fun `a level held after 100 ms of moving audio in total ends the song and after less doesn't`() {
        val tenth = RATE / 10
        assertEquals(LoopDetection.Ended(tenth), Run(looping.heldFrom(tenth)).untilSecond(30))
        assertEquals(LoopDetection.Searching, Run(looping.heldFrom(tenth - 1)).untilSecond(30))

        // Silence doesn't count: a second of it, then 50 ms of tone.
        val late = looping.with(0..0, 0).heldFrom(RATE + RATE / 20)
        assertEquals(LoopDetection.Searching, Run(late).untilSecond(30))

        // 60 ms, a second at one level, and 60 ms again.
        val parts = Song(loopSeconds = 4, holds = listOf(Hold(480, 480 + RATE, 60))).heldFrom(960 + RATE)
        assertEquals(LoopDetection.Ended(960 + RATE), Run(parts).untilSecond(30))
    }

    @Test
    fun `a level held for good from the start or after a click has no loop and no end`() {
        for (from in listOf(0L, RATE / 20)) {
            val run = Run(looping.heldFrom(from))
            assertEquals(LoopDetection.NoLoop, run.untilSecond(311), "from $from")
            assertEquals(300.0 * RATE, run.frames.toDouble(), BUFFER.toDouble(), "not held back")
        }
    }

    @Test
    fun `a render that ends without any moving audio has no length`() {
        for (song in listOf(looping.heldFrom(0L), looping.with(0..0, 0).heldFrom(RATE))) {
            val run = Run(song)
            run.untilSecond(30)
            assertEquals(LoopDetection.NoLoop, run.search.onFinished())
        }
    }

    @Test
    fun `a song shorter than 100 ms ends where its render does or where it stops moving`() {
        val click = RATE / 20
        assertEquals(LoopDetection.Ended(click), Run(looping).apply { untilFrame(click) }.search.onFinished())
        for (level in listOf<Short>(0, 125)) {
            val run = Run(looping.with(0..99, level).startingWith(click))
            run.untilSecond(3)
            assertEquals(LoopDetection.Ended(click), run.search.onFinished(), "level $level")
        }
    }

    @Test
    fun `a level then silence ends the song where the level began`() {
        val run = Run(looping.with(30..32, 125).with(33..99, 0))
        run.untilSecond(36)
        assertEquals(LoopDetection.Ended(30 * RATE), run.search.onFinished())
    }

    @Test
    fun `a new level after silence or another level is where the song ends`() {
        for (before in listOf<Short>(0, 60)) {
            val run = Run(looping.with(30..32, before).with(33..99, 125))
            assertEquals(LoopDetection.Ended(33 * RATE), run.untilSecond(300), "after level $before")
        }
    }

    // ---- open at 3:30, or at the limit ----

    @Test
    fun `a stretch open at 3 minutes 30 is followed until it is decided`() {
        assertEquals(LoopDetection.Ended(208 * RATE), Run(looping.with(208..299, 125)).untilSecond(300))

        for (level in listOf<Short>(0, 125)) {
            val run = Run(looping.with(208..211, level))
            assertLoops(run.untilSecond(300))
            assertEquals(212.0 * RATE, run.frames.toDouble(), BUFFER.toDouble(), "level $level")
        }
    }

    @Test
    fun `a stretch open at the 5 minute limit is followed until it is decided`() {
        val run = Run(Song(loopSeconds = null).with(298..310, 125))
        assertEquals(LoopDetection.Ended(298 * RATE), run.untilSecond(310))
    }

    // ---- buffers ----

    @Test
    fun `the answer doesn't depend on the size of the buffers`() {
        val songs = listOf(
            looping,
            looping.with(100..104, 125),
            looping.with(208..211, 125),
            looping.with(208..209, 125).with(210..211, 0),
            looping.with(206..210, 125),
            looping.with(0..0, 0).with(1..7, 125),
            looping.heldFrom(RATE / 20),
        )
        for (song in songs) {
            val answers = listOf(1, 333, BUFFER, 65_536).map { Run(song, bufferFrames = it).untilSecond(311) }
            assertEquals(1, answers.toSet().size, "$answers")
        }
    }

    // ---- helpers ----

    private fun assertLoops(detection: LoopDetection) {
        val found = assertIs<LoopDetection.Found>(detection)
        assertEquals(4.0, found.loopLengthSec, 0.05)
    }

    private class Hold(val from: Long, val until: Long, val level: Short)

    /** Random tones, an eighth of a second each, never silent: 2 s, then a loop or no repeats at all. */
    private class Song(private val loopSeconds: Int?, private val holds: List<Hold> = emptyList()) {
        private val tones = Random(7).let { random ->
            List(320 * TONES_PER_SECOND) {
                (100.0 + random.nextDouble() * 3_000.0) to (4_000.0 + random.nextDouble() * 12_000.0)
            }
        }

        /** This song at [level] during [seconds]. */
        fun with(seconds: IntRange, level: Short) =
            Song(loopSeconds, holds + Hold(seconds.first * RATE, (seconds.last + 1) * RATE, level))

        /** This song at one level from [frame] on. */
        fun heldFrom(frame: Long) = Song(loopSeconds, holds + Hold(frame, Long.MAX_VALUE, 125))

        /** This song without its holds in the first [frames] frames. */
        fun startingWith(frames: Long) =
            Song(loopSeconds, holds.map { Hold(maxOf(it.from, frames), it.until, it.level) })

        fun sampleAt(frame: Long): Int {
            for (hold in holds) if (frame in hold.from until hold.until) return hold.level.toInt()
            val intro = 2 * RATE
            val at = if (loopSeconds == null || frame < intro) frame else intro + (frame - intro) % (loopSeconds * RATE)
            val (hz, amplitude) = tones[(at * TONES_PER_SECOND / RATE).toInt()]
            val sample = (amplitude * sin(2 * PI * hz * at / RATE)).toInt()
            return if (abs(sample) <= SILENCE_THRESHOLD_AMPLITUDE) SILENCE_THRESHOLD_AMPLITUDE + 1 else sample
        }
    }

    /** Feeds [song] to a search, whole silent buffers as a frame count. */
    private class Run(
        private val song: Song,
        private val bufferFrames: Int = BUFFER,
        private val rightOffset: Int = 0,
    ) {
        val search = LengthSearch(RATE.toInt())
        var frames = 0L
            private set
        var answer: LoopDetection = LoopDetection.Searching
            private set

        /** Goes on until there is an answer or [second] is reached. */
        fun untilSecond(second: Int): LoopDetection = untilFrame(second * RATE)

        fun untilFrame(end: Long): LoopDetection {
            val buffer = ShortArray(bufferFrames * SHORTS_PER_FRAME)
            while (frames < end && answer == LoopDetection.Searching) {
                val count = minOf(bufferFrames.toLong(), end - frames).toInt()
                for (i in 0 until count) {
                    val sample = song.sampleAt(frames + i)
                    buffer[i * SHORTS_PER_FRAME] = sample.toShort()
                    buffer[i * SHORTS_PER_FRAME + 1] = (sample + rightOffset).toShort()
                }
                val isSilent = isBufferSilent(buffer, count)
                answer = if (isSilent) search.onSilentFrames(count) else search.onBuffer(buffer, count)
                frames += count
            }
            return answer
        }
    }

    private val looping = Song(loopSeconds = 4)

    private companion object {
        const val RATE = 8_000L
        const val BUFFER = 4_096
        const val TONES_PER_SECOND = 8
    }
}
