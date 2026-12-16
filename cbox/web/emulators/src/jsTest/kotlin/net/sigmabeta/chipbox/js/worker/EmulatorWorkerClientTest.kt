package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.sage.logging.BasicHatchet
import org.w3c.dom.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class EmulatorWorkerClientTest {

    @Test
    fun cancellingTheFirstStartKeepsTheWorker() = runTest {
        val harness = Harness()
        val first = launch { harness.client.ensureStarted() }
        runCurrent()
        assertEquals(1, harness.workers.size)

        first.cancelAndJoin()
        assertFalse(harness.workers[0].terminated, "a cancelled caller must not kill the worker it started")

        harness.workers[0].answerPings()
        harness.client.ensureStarted()
        assertEquals(1, harness.workers.size, "the next caller reuses the started worker")
        assertFalse(harness.workers[0].terminated)
    }

    @Test
    fun aStartThatTimesOutLosesTheWorkerAndTheNextUseStartsAFreshOne() = runTest {
        val harness = Harness()
        val first = launch { assertFailsWith<EmulatorWorkerException> { harness.client.ensureStarted() } }
        runCurrent()
        harness.timers.runDue(EmulatorWorkerClient.START_TIMEOUT_MS.toInt())
        first.join()
        assertTrue(harness.workers[0].terminated)

        val second = launch { harness.client.ensureStarted() }
        runCurrent()
        assertEquals(2, harness.workers.size)
        harness.workers[1].answerPings()
        second.join()
        assertFalse(harness.workers[1].terminated)
    }

    @Test
    fun aWrongProtocolVersionFailsTheStart() = runTest {
        val harness = Harness()
        val first = launch { assertFailsWith<EmulatorWorkerException> { harness.client.ensureStarted() } }
        runCurrent()
        harness.workers[0].answerPings(version = EmulatorWorkerProtocol.VERSION + 1)
        first.join()
        assertTrue(harness.workers[0].terminated)
    }

    /** A client over fake workers and manual timers. */
    class Harness {
        val workers = mutableListOf<FakeWorker>()
        val timers = FakeTimers()
        val client = EmulatorWorkerClient(
            hatchet = BasicHatchet(),
            createWorker = { FakeWorker().also { workers += it }.worker },
            schedule = timers::schedule,
        )
    }

    /** Timers that run only when the test says so; [now] is the fake clock in ms. */
    class FakeTimers {
        var now = 0.0
        private val due = mutableListOf<Pair<Double, () -> Unit>>()

        fun schedule(ms: Int, block: () -> Unit) {
            due += (now + ms) to block
        }

        /** Advances the clock by [ms] and runs every timer that has come due, in order. */
        fun runDue(ms: Int) {
            now += ms
            while (true) {
                val next = due.filter { it.first <= now }.minByOrNull { it.first } ?: return
                due.remove(next)
                next.second()
            }
        }
    }

    /** A plain object standing in for a DOM Worker: records posts, delivers replies. */
    class FakeWorker {
        val posted = mutableListOf<dynamic>()
        var terminated = false
        val worker: Worker

        init {
            val fake: dynamic = js("({})")
            fake.postMessage = { message: dynamic, _: dynamic -> posted.add(message) }
            fake.terminate = { terminated = true }
            worker = fake.unsafeCast<Worker>()
        }

        /** Delivers [response] as the worker's `message` event. */
        fun deliver(response: EmulatorWorkerResponse) = deliverRaw(EmulatorWorkerProtocol.encode(response).message)

        fun deliverRaw(data: Any?) {
            val event: dynamic = js("({})")
            event.data = data
            worker.asDynamic().onmessage(event)
        }

        /** Answers every ping posted so far that has not been answered. */
        fun answerPings(version: Int = EmulatorWorkerProtocol.VERSION) {
            val pings = posted.filter { it.type == EmulatorWorkerProtocol.PING && it.answered != true }
            for (ping in pings) {
                ping.answered = true
                deliver(EmulatorWorkerResponse.Pong(ping.id as Int, EmulatorWorkerProtocol.BUNDLE, version))
            }
        }
    }
}
