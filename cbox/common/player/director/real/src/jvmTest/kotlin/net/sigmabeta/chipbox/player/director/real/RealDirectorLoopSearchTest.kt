package net.sigmabeta.chipbox.player.director.real

import java.io.IOException
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.player.common.LoopDetection
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest

/**
 * A play whose length a loop search changes, from the render to what is heard and shown: where the fade is
 * and that there is only one, where the play ends, and what seeks and pauses around the answer do.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirectorLoopSearchTest {

    // ---- the length changes ----

    @Test
    fun `a play that gets shorter fades and ends at the new length`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 30)
        rig.run(10.s)
        assertEquals(listOf(1L to DEFAULT_LENGTH_MS), rig.shown)

        rig.answer(LOOP_OF_46_S, untilSecond = 60)
        rig.run(1.s)
        assertEquals(listOf(1L to DEFAULT_LENGTH_MS, 1L to 46_000L), rig.shown)

        rig.run(60.s)
        rig.assertFadedOnce(startMs = 46_000L)
        assertEquals(listOf(DEFAULT_LENGTH_MS, 46_000L), rig.speaker.played.map { it.fadeStartMs }.distinct())
        assertEquals(2, rig.shown.size, "once per change")
        assertEquals(PlayerState.STOPPED, rig.harness.state())
        assertEquals(listOf<Long?>(46_000L), rig.saves)
        rig.release()
    }

    @Test
    fun `a play that gets longer fades and ends at the new length`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 156)
        rig.run(149.s)
        rig.answer(LOOP_OF_162_S, untilSecond = 170)

        rig.run(60.s)
        rig.assertFadedOnce(startMs = 162_000L)
        assertEquals(listOf(1L to DEFAULT_LENGTH_MS, 1L to 162_000L), rig.shown)
        assertEquals(PlayerState.STOPPED, rig.harness.state())
        rig.release()
    }

    @Test
    fun `a song that ends by itself is heard to its end without a fade`() = runTest {
        for (endSecond in listOf(40L, 160L)) {
            val rig = ScriptedRig()
            rig.playWithAudio(untilSecond = 162)
            rig.run(10.s)
            rig.answer(LoopDetection.Ended(endSecond * RATE))

            rig.run(170.s)
            assertEquals(listOf(1L to DEFAULT_LENGTH_MS, 1L to endSecond * 1_000L), rig.shown)
            assertEquals(endSecond * 1_000L - BUFFER_MS, rig.speaker.played.last().startMs)
            rig.assertGains(startMs = endSecond * 1_000L)
            assertEquals(PlayerState.STOPPED, rig.harness.state())
            rig.release()
        }
    }

    @Test
    fun `an answer that comes too late counts from the repeat on`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 100)
        rig.request(SessionRequest.SetRepeatMode(RepeatMode.ONE))
        rig.run(60.s)
        rig.answer(LOOP_OF_46_S, untilSecond = 160)

        rig.run(1.s)
        assertEquals(listOf(1L to DEFAULT_LENGTH_MS, 1L to 68_000L), rig.shown, "the end of the loop it is in")
        rig.run(14.s)
        rig.assertFadedOnce(startMs = 68_000L, plays = 0)
        assertEquals(1L to 46_000L, rig.shown.last(), "the repeat")

        rig.request(SessionRequest.SetRepeatMode(RepeatMode.OFF))
        rig.run(60.s)
        rig.assertFadedOnce(startMs = 46_000L, plays = 1)
        assertEquals(3, rig.shown.size)
        rig.release()
    }

    @Test
    fun `an answer during the fade changes nothing`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 156)
        rig.run(152.s)
        rig.answer(LOOP_OF_162_S, untilSecond = 170)

        rig.run(20.s)
        rig.assertFadedOnce(startMs = DEFAULT_LENGTH_MS)
        assertEquals(listOf(1L to DEFAULT_LENGTH_MS), rig.shown)
        rig.release()
    }

    @Test
    fun `an answer at any moment around either end gives one fade`() = runTest {
        // Each buffer of the last half second, which is as far as the reader is ahead, and just past the ends.
        val around = { seconds: Int -> (-6..2).map { seconds * 1_000L + it * BUFFER_MS } }
        val cases = around(46).map { it to LOOP_OF_46_S } + around(150).map { it to LOOP_OF_162_S }
        for ((heardMs, loop) in cases) {
            val rig = ScriptedRig()
            rig.playWithAudio(untilSecond = 156)
            rig.run(heardMs.milliseconds)
            rig.answer(loop, untilSecond = 170)
            rig.run(130.s)

            val lengthMs = rig.shown.last().second
            val lengths = setOf(DEFAULT_LENGTH_MS, loop.lengthMs, NEXT_LOOP_END_MS)
            assertTrue(lengthMs in lengths, "$lengthMs, answered at $heardMs")
            rig.assertFadedOnce(startMs = lengthMs)
            assertEquals(PlayerState.STOPPED, rig.harness.state())
            rig.release()
        }
    }

    @Test
    fun `a song that opens with silence plays its whole fade`() = runTest {
        for (loop in listOf(null, LOOP_OF_46_S)) {
            val rig = ScriptedRig()
            rig.silentStart(seconds = 2)
            rig.playWithAudio(untilSecond = 156)
            rig.run(10.s)
            loop?.let { rig.answer(it, untilSecond = 156) }
            rig.run(160.s)

            val lengthMs = loop?.lengthMs ?: DEFAULT_LENGTH_MS
            rig.assertFadedOnce(startMs = lengthMs - 2_000L)
            assertEquals(1L to lengthMs, rig.shown.last(), "the length in the library stays on screen")
            assertEquals(PlayerState.STOPPED, rig.harness.state())
            rig.release()
        }
    }

    // ---- seeks ----

    @Test
    fun `a seek plays its target from the first buffer on however fast that is rendered`() = runTest {
        for (target in listOf(20.s, 0.s)) {
            val rig = ScriptedRig(seekTakes = 1.s)
            rig.playWithAudio(untilSecond = 60)
            rig.run(5.s)
            rig.speaker.played.clear()

            rig.seek(target)
            rig.run(4.s)

            val expected = List(16) { target.inWholeMilliseconds + it * BUFFER_MS }
            assertEquals(expected, rig.speaker.played.map { it.startMs }.take(16))
            rig.release()
        }
    }

    @Test
    fun `a seek to just before the new end leaves room for the answer`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 60)
        rig.run(5.s)
        rig.seek(44.s)
        rig.run(500.milliseconds)
        rig.answer(LOOP_OF_46_S, untilSecond = 60)

        rig.run(20.s)
        assertEquals(1L to 46_000L, rig.shown.last())
        rig.assertFadedOnce(startMs = 46_000L)
        rig.release()
    }

    @Test
    fun `a seek past the new end moves it to the end of that loop also after going back`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 60)
        rig.run(5.s)
        rig.seek(48.s)
        rig.run(1.s)
        rig.answer(LOOP_OF_46_S, untilSecond = 160)
        rig.run(1.s)
        rig.seek(10.s)

        rig.run(150.s)
        assertEquals(listOf(1L to DEFAULT_LENGTH_MS, 1L to NEXT_LOOP_END_MS), rig.shown)
        rig.assertFadedOnce(startMs = NEXT_LOOP_END_MS)
        rig.release()
    }

    @Test
    fun `a seek back out of the fade before the answer leaves nothing of it`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 156)
        rig.run(1.s)
        rig.seek(152.s)
        rig.run(1.s)
        rig.speaker.played.clear()
        rig.seek(10.s)
        rig.answer(LOOP_OF_46_S, untilSecond = 156)

        rig.run(60.s)
        rig.assertFadedOnce(startMs = 46_000L)
        assertEquals(10_000L, rig.speaker.played.first().startMs)
        rig.release()
    }

    @Test
    fun `seeks after the answer go by the new end`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 30, 1L, 2L)
        rig.run(5.s)
        rig.answer(LOOP_OF_46_S, untilSecond = 60)
        rig.run(1.s)

        for (target in listOf(45.s, 48.s)) {
            rig.speaker.played.clear()
            rig.seek(target)
            rig.run(1.s)
            assertEquals(target.inWholeMilliseconds, rig.speaker.played.first().startMs)
            rig.assertGains(startMs = 46_000L)
        }
        rig.speaker.played.clear()
        rig.seek(60.s)
        rig.run(1.s)
        val audible = rig.speaker.played.filter { buffer -> buffer.samples.any { it != 0.toShort() } }
        assertEquals(setOf(2L), audible.map { it.trackId }.toSet())
        rig.harness.assertPlays(2L)
        rig.release()
    }

    // ---- pauses ----

    @Test
    fun `an answer during a pause counts once playback goes on`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 30)
        rig.run(10.s)
        rig.request(SessionRequest.Pause)
        rig.answer(LOOP_OF_46_S, untilSecond = 60)
        rig.run(30.s)
        assertEquals(listOf(1L to DEFAULT_LENGTH_MS), rig.shown)

        rig.request(SessionRequest.Play)
        rig.run(60.s)
        assertEquals(listOf(1L to DEFAULT_LENGTH_MS, 1L to 46_000L), rig.shown)
        rig.assertFadedOnce(startMs = 46_000L)
        assertEquals(PlayerState.STOPPED, rig.harness.state())
        rig.release()
    }

    @Test
    fun `a paused seek past an end that came meanwhile starts the track over`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 30, 1L, 2L)
        rig.run(10.s)
        rig.request(SessionRequest.Pause)
        rig.seek(100.s)
        rig.answer(LOOP_OF_46_S, untilSecond = 60)
        rig.run(1.s)
        rig.speaker.played.clear()

        rig.request(SessionRequest.Play)
        rig.run(1.s)
        assertEquals(0L, rig.speaker.played.first().startMs)
        assertEquals(1L to 46_000L, rig.shown.last())
        rig.harness.assertPlays(1L)
        rig.release()
    }

    // ---- the end, and past it ----

    @Test
    fun `a seek into silence that was cut off the end goes on in the next track`() = runTest {
        // Shown as 10 s, but there is audio for 8 s only, and the length never changes.
        for (paused in listOf(false, true)) {
            val rig = ScriptedRig(silentSeconds = 2)
            rig.playWithAudio(untilSecond = 30, 2L, 1L)
            rig.run(3.s)
            assertEquals(2L to 10_000L, rig.shown.last())

            if (paused) rig.request(SessionRequest.Pause)
            rig.seek(9.s)
            if (paused) rig.request(SessionRequest.Play)
            rig.run(1.s)

            rig.harness.assertPlays(1L)
            rig.release()
        }
    }

    @Test
    fun `a paused seek to the shown end goes on in the next track also when the end moved`() = runTest {
        val rig = ScriptedRig()
        rig.playWithAudio(untilSecond = 30, 1L, 2L)
        rig.run(5.s)
        rig.request(SessionRequest.Pause)
        rig.seek(150.s)
        rig.answer(LOOP_OF_46_S, untilSecond = 60)
        rig.run(1.s)
        rig.request(SessionRequest.Play)
        rig.run(1.s)

        rig.harness.assertPlays(2L)
        rig.release()
    }

    @Test
    fun `a new seek in a restored session goes by the length shown`() = runTest {
        for ((target, next) in listOf(150.s to 2L, 120.s to 1L)) {
            val rig = ScriptedRig()
            rig.renderAudio(untilSecond = 30)
            rig.request(SessionRequest.Restore(setlistSession(listOf(1L, 2L)), positionMs = 5_000L))
            rig.run(1.s)
            assertEquals(1L to DEFAULT_LENGTH_MS, rig.shown.last())
            rig.seek(target)
            rig.answer(LOOP_OF_46_S, untilSecond = 60)
            rig.run(1.s)
            rig.request(SessionRequest.Play)
            rig.run(1.s)

            rig.harness.assertPlays(next)
            rig.release()
        }
    }

    @Test
    fun `a seek to the shown end keeps its meaning when the track first fails to load`() = runTest {
        // To the end of the fade, to the end, and before the end.
        for ((target, expected) in listOf(
            156.s to PlayerState.STOPPED,
            150.s to PlayerState.STOPPED,
            120.s to PlayerState.PLAYING,
        )) {
            val rig = ScriptedRig()
            val opening = CompletableDeferred<Unit>()
            rig.beforeOpen { opening.await() }
            rig.playWithAudio(untilSecond = 30, 1L)
            assertEquals(1L to DEFAULT_LENGTH_MS, rig.shown.last())
            rig.seek(target)
            opening.completeExceptionally(IOException("not there"))
            rig.run(1.s)
            assertEquals(PlayerState.ERROR, rig.harness.state())

            rig.beforeOpen { }
            rig.libraryLength(46_000L)
            rig.request(SessionRequest.Play)
            rig.run(1.s)

            assertEquals(expected, rig.harness.state(), "$target")
            // A seek right after a load drops what the generator queued before the speaker was sought.
            if (expected == PlayerState.PLAYING) assertTrue(rig.speaker.played.first().startMs <= 500L)
            rig.release()
        }
    }

    @Test
    fun `a seek while playing past an end that isn't shown yet starts the track over`() = runTest {
        for ((target, next) in listOf(100.s to 1L, 150.s to 2L)) {
            val rig = ScriptedRig()
            rig.playWithAudio(untilSecond = 30, 1L, 2L)
            rig.run(10.s)
            rig.answer(LOOP_OF_46_S, untilSecond = 60)
            rig.run(0.s)
            assertEquals(1L to DEFAULT_LENGTH_MS, rig.shown.last())
            rig.speaker.played.clear()

            rig.seek(target)
            rig.run(1.s)

            rig.harness.assertPlays(next)
            if (next == 1L) {
                assertEquals(0L, rig.speaker.played.first().startMs)
                assertEquals(1L to 46_000L, rig.shown.last())
            }
            rig.release()
        }
    }

    // ---- a length that was found before ----

    @Test
    fun `a session saved past the length found since starts its track over`() = runTest {
        for (savedMs in listOf(100_000L, 48_000L)) {
            val rig = ScriptedRig()
            rig.libraryLength(46_000L)
            rig.request(SessionRequest.Restore(setlistSession(listOf(1L, 2L)), savedMs))
            rig.run(1.s)
            rig.request(SessionRequest.Play)
            rig.run(1.s)

            val expected = if (savedMs < 52_000L) savedMs else 0L
            assertEquals(expected, rig.speaker.played.first().startMs)
            rig.harness.assertPlays(1L)
            rig.release()
        }
    }

    // ---- through the detector ----

    @Test
    fun `the real detector's answer changes the length shown and where the play ends`() = runTest {
        val launcher = HeldLauncher(holdAt = 20.s)
        val rig = LoopSearchRig(this, LoopingCore(), launcher)
        rig.play(1L)
        rig.run(10.s)
        assertEquals(listOf(1L to DEFAULT_LENGTH_MS), rig.shown)

        launcher.goOn.complete(Unit)
        rig.run(1.s)
        assertEquals(2, rig.shown.size)
        val lengthMs = rig.shown.last().second
        assertTrue(abs(lengthMs - 14_000L) <= 100L, "$lengthMs ms")
        assertEquals(listOf<Long?>(lengthMs), rig.saves)

        rig.run(60.s)
        assertEquals(PlayerState.STOPPED, rig.harness.state())
        val last = rig.speaker.played.last()
        val endMs = lengthMs + FADE_MS
        assertTrue(last.startMs <= endMs && last.startMs + 2 * BUFFER_MS >= endMs, "${last.startMs} of $endMs")

        // The next play has it from the start, out of the cache.
        rig.speaker.played.clear()
        rig.request(SessionRequest.Play)
        rig.run(1.s)
        assertEquals(setOf(lengthMs), rig.speaker.played.map { it.fadeStartMs }.toSet())
        assertEquals(1L to lengthMs, rig.shown.last())
        rig.release()
    }

    // ---- helpers ----

    /** A [LoopSearchRig] whose render the test scripts. */
    private class ScriptedRig(scope: TestScope, private val launcher: ScriptedLauncher, seekTakes: Duration) {
        val rig = LoopSearchRig(scope, launcher = launcher, seekTakes = seekTakes)
        val shown get() = rig.shown
        val saves get() = rig.saves
        val speaker get() = rig.speaker
        val harness get() = rig.harness

        fun beforeOpen(block: suspend () -> Unit) {
            rig.beforeOpen = block
        }

        fun silentStart(seconds: Int) = launcher.first.silentStart(seconds)

        fun renderAudio(untilSecond: Int) = launcher.first.audio(untilSecond)

        fun playWithAudio(untilSecond: Int, vararg ids: Long = longArrayOf(1L)) {
            renderAudio(untilSecond)
            rig.play(*ids)
        }

        fun answer(detection: LoopDetection) = launcher.first.answer(detection)

        fun answer(loop: Loop, untilSecond: Int) {
            answer(loop.detection)
            launcher.first.audio(untilSecond)
        }

        suspend fun run(time: Duration) = rig.run(time)
        suspend fun seek(to: Duration) = rig.seek(to)
        fun request(request: SessionRequest) = rig.request(request)
        fun libraryLength(lengthMs: Long) = rig.libraryLength(lengthMs)
        fun release() = rig.release()

        /** Play number [plays] of track 1 faded once from [startMs] and was silent, and over, after the fade. */
        fun assertFadedOnce(startMs: Long, plays: Int = 0) {
            var starts = -1
            val play = speaker.played.filter {
                if (it.startMs == 0L || starts < 0) starts++
                starts == plays
            }
            assertGains(startMs, play)
            val last = play.last()
            val endMs = startMs + FADE_MS
            assertTrue(last.startMs < endMs && last.startMs + BUFFER_MS >= endMs, "ended at ${last.startMs}")
        }

        /** Every frame played was as loud as one fade from [startMs] makes it. */
        fun assertGains(startMs: Long, play: List<TimedSpeaker.Played> = speaker.played) {
            for (buffer in play) {
                for (i in buffer.samples.indices) {
                    val atMs = buffer.startMs + i * SAMPLE_STEP * 1_000.0 / RATE
                    val gain = (1.0 - (atMs - startMs) / FADE_MS).coerceIn(0.0, 1.0)
                    val error = buffer.samples[i] / LOUD.toDouble() - gain
                    assertTrue(abs(error) <= 0.001, "gain off by $error at $atMs ms")
                }
            }
        }
    }

    private fun TestScope.ScriptedRig(silentSeconds: Int = 0, seekTakes: Duration = Duration.ZERO) =
        ScriptedRig(this, ScriptedLauncher(silentSeconds = silentSeconds), seekTakes)

    private suspend fun DirectorHarness.assertPlays(trackId: Long) {
        assertEquals(PlayerState.PLAYING, state())
        assertEquals(listOf(trackId), activeTrackIds())
    }

    private class Loop(val lengthMs: Long, val detection: LoopDetection.Found)

    private companion object {
        /** 2 s of intro and a 22 s loop, played twice. */
        val LOOP_OF_46_S =
            Loop(46_000L, LoopDetection.Found(loopStartSec = 2.0, loopLengthSec = 22.0, confirmSec = 69.0))

        /** Where a play that is just past 46 s ends then. */
        const val NEXT_LOOP_END_MS = 68_000L

        /** 2 s of intro and an 80 s loop, played twice. */
        val LOOP_OF_162_S =
            Loop(162_000L, LoopDetection.Found(loopStartSec = 2.0, loopLengthSec = 80.0, confirmSec = 163.0))
    }
}
