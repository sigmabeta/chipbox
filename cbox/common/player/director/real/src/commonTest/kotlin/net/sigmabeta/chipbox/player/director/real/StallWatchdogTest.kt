package net.sigmabeta.chipbox.player.director.real

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StallWatchdogTest {

    @Test
    fun `fires exactly the timeout after arming`() = runTest {
        val (watchdog, stalls, scope) = newWatchdog()
        watchdog.arm(TIMEOUT_MS)

        advanceTimeBy(TIMEOUT_MS - 1)
        runCurrent()
        assertEquals(0, stalls.size)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(TIMEOUT_MS), stalls)
        assertFalse(watchdog.isArmed, "a fired watchdog is disarmed")
        scope.cancel()
    }

    @Test
    fun `each re-arm pushes the stall out to the timeout after the last arm`() = runTest {
        val (watchdog, stalls, scope) = newWatchdog()
        watchdog.arm(TIMEOUT_MS)
        repeat(10) {
            advanceTimeBy(TIMEOUT_MS / 2)
            watchdog.arm(TIMEOUT_MS)
        }
        val lastArmMs = testScheduler.currentTime

        advanceUntilIdle()

        assertEquals(listOf(lastArmMs + TIMEOUT_MS), stalls, "one stall, a full timeout after the last arm")
        scope.cancel()
    }

    @Test
    fun `re-arming keeps the one watch job instead of launching another`() = runTest {
        val (watchdog, _, scope) = newWatchdog()
        watchdog.arm(TIMEOUT_MS)
        runCurrent()
        val first = scope.coroutineContext[Job]!!.children.single()

        repeat(100) {
            advanceTimeBy(10)
            watchdog.arm(TIMEOUT_MS)
        }
        runCurrent()

        assertEquals(listOf(first), scope.coroutineContext[Job]!!.children.toList())
        assertFalse(first.isCancelled)
        scope.cancel()
    }

    @Test
    fun `disarm stops the watch and nothing fires`() = runTest {
        val (watchdog, stalls, scope) = newWatchdog()
        watchdog.arm(TIMEOUT_MS)
        advanceTimeBy(TIMEOUT_MS / 2)

        watchdog.disarm()
        advanceUntilIdle()

        assertTrue(stalls.isEmpty())
        assertFalse(watchdog.isArmed)
        assertTrue(scope.coroutineContext[Job]!!.children.none(), "no watch job left behind")
        scope.cancel()
    }

    @Test
    fun `arming after a disarm starts a fresh full timeout`() = runTest {
        val (watchdog, stalls, scope) = newWatchdog()
        watchdog.arm(TIMEOUT_MS)
        advanceTimeBy(TIMEOUT_MS - 1)
        watchdog.disarm()
        val rearmMs = testScheduler.currentTime

        watchdog.arm(TIMEOUT_MS)
        advanceUntilIdle()

        assertEquals(listOf(rearmMs + TIMEOUT_MS), stalls)
        scope.cancel()
    }

    @Test
    fun `arming after a stall fired watches again`() = runTest {
        val (watchdog, stalls, scope) = newWatchdog()
        watchdog.arm(TIMEOUT_MS)
        advanceUntilIdle()
        val firstStallMs = testScheduler.currentTime

        watchdog.arm(TIMEOUT_MS)
        advanceUntilIdle()

        assertEquals(listOf(firstStallMs, firstStallMs + TIMEOUT_MS), stalls)
        scope.cancel()
    }

    @Test
    fun `arming for a shorter time than is left fires sooner`() = runTest {
        val (watchdog, stalls, scope) = newWatchdog()
        watchdog.arm(TIMEOUT_MS * 3)
        advanceTimeBy(TIMEOUT_MS)

        watchdog.arm(TIMEOUT_MS)
        advanceUntilIdle()

        assertEquals(listOf(TIMEOUT_MS * 2), stalls)
        scope.cancel()
    }

    private data class Harness(
        val watchdog: StallWatchdog,
        val stalls: List<Long>,
        val scope: CoroutineScope,
    )

    private fun TestScope.newWatchdog(): Harness {
        val stalls = mutableListOf<Long>()
        val scope = CoroutineScope(Job() + StandardTestDispatcher(testScheduler))
        val watchdog = StallWatchdog(
            scope = scope,
            nowMs = { testScheduler.currentTime },
            onStall = { stalls += testScheduler.currentTime },
        )
        return Harness(watchdog, stalls, scope)
    }

    private companion object {
        const val TIMEOUT_MS = 5_000L
    }
}
