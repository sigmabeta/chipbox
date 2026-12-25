package net.sigmabeta.chipbox.js.worker

import net.sigmabeta.chipbox.js.worker.WorkerLiveness.Action
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class WorkerLivenessTest {
    private val liveness = WorkerLiveness(intervalMs = 1_000.0, timeoutMs = 4_000.0)

    @Test
    fun aQuietWorkerIsPingedAndLostWhenThePingGoesUnanswered() {
        assertEquals(Action.Ping, liveness.tick(1_000.0))
        assertEquals(Action.Nothing, liveness.tick(2_000.0))
        assertEquals(Action.Nothing, liveness.tick(3_000.0))
        assertEquals(Action.Nothing, liveness.tick(4_000.0))
        assertEquals(Action.Nothing, liveness.tick(4_999.0))
        val lose = liveness.tick(5_000.0)
        assertIs<Action.Lose>(lose)
        assertEquals(4_000.0, lose.silentMs)
    }

    @Test
    fun anAnsweredPingKeepsTheWorkerAndTheNextQuietIntervalPingsAgain() {
        assertEquals(Action.Ping, liveness.tick(1_000.0))
        liveness.heard(1_010.0)
        assertEquals(Action.Nothing, liveness.tick(2_000.0))
        assertEquals(Action.Ping, liveness.tick(3_000.0))
        liveness.heard(3_005.0)
        assertEquals(Action.Nothing, liveness.tick(4_000.0))
    }

    @Test
    fun anyMessageCountsAsLife() {
        assertEquals(Action.Ping, liveness.tick(1_000.0))
        assertEquals(Action.Nothing, liveness.tick(2_000.0))
        assertEquals(Action.Nothing, liveness.tick(3_000.0))
        liveness.heard(3_500.0) // a chunk, not the pong
        assertEquals(Action.Nothing, liveness.tick(4_000.0))
        assertEquals(Action.Ping, liveness.tick(5_000.0), "quiet again for an interval")
    }

    @Test
    fun aLateTickMeansThePageStalledSoItPingsAfreshInsteadOfJudging() {
        assertEquals(Action.Ping, liveness.tick(1_000.0))
        // The page was blocked for 9 s: the pong may be queued behind this tick.
        assertEquals(Action.Ping, liveness.tick(10_000.0))
        assertEquals(Action.Nothing, liveness.tick(11_000.0))
        liveness.heard(11_001.0)
        assertEquals(Action.Nothing, liveness.tick(12_000.0))
    }

    @Test
    fun resetForgetsAnOutstandingPing() {
        assertEquals(Action.Ping, liveness.tick(1_000.0))
        liveness.reset()
        liveness.heard(9_500.0)
        assertEquals(Action.Nothing, liveness.tick(10_000.0))
    }
}
