package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.sage.logging.BasicHatchet
import org.khronos.webgl.ArrayBuffer
import org.w3c.dom.Worker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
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

    @Test
    fun aChunkGapBreaksTheRenderDropsLaterChunksAndStillDeliversClosed() = runTest {
        val harness = Harness().started(this)
        val listener = RecordingListener()
        harness.client.register(7, listener)
        val worker = harness.workers[0]

        worker.deliver(chunk(render = 7, seq = 0))
        worker.deliver(chunk(render = 7, seq = 2))
        worker.deliver(chunk(render = 7, seq = 3))
        worker.deliver(EmulatorWorkerResponse.RenderEnd(0, 7, null, false, -20.0, -1.0))
        worker.deliver(EmulatorWorkerResponse.RenderClosed(9, 7))

        assertEquals(1, listener.broken.size)
        assertTrue("expected chunk 1, received chunk 2" in listener.broken[0], listener.broken[0])
        assertEquals(listOf(0), listener.messages.filterIsInstance<EmulatorWorkerResponse.RenderChunk>().map { it.seq })
        assertTrue(listener.messages.none { it is EmulatorWorkerResponse.RenderEnd }, "a broken render's end is dropped")
        assertIs<EmulatorWorkerResponse.RenderClosed>(listener.messages.last())
        assertFalse(worker.terminated, "a broken render does not lose the worker")
    }

    @Test
    fun inOrderChunksAndTheEndReachTheListener() = runTest {
        val harness = Harness().started(this)
        val listener = RecordingListener()
        harness.client.register(3, listener)
        repeat(3) { harness.workers[0].deliver(chunk(render = 3, seq = it)) }
        harness.workers[0].deliver(EmulatorWorkerResponse.RenderEnd(0, 3, null, false, -20.0, -1.0))
        assertEquals(emptyList(), listener.broken)
        assertEquals(4, listener.messages.size)
    }

    @Test
    fun aMalformedMessageNamingARenderBreaksThatRender() = runTest {
        val harness = Harness().started(this)
        val listener = RecordingListener()
        val other = RecordingListener()
        harness.client.register(4, listener)
        harness.client.register(5, other)
        harness.workers[0].deliverRaw(js("({ type: 'render-chunk', id: 0, render: 4, seq: 0 })"))

        assertEquals(1, listener.broken.size)
        assertTrue("render-chunk" in listener.broken[0], listener.broken[0])
        assertEquals(emptyList(), other.broken, "other renders are untouched")
        harness.workers[0].deliver(chunk(render = 4, seq = 0))
        assertEquals(emptyList(), listener.messages, "a broken render's later chunks are dropped")
    }

    @Test
    fun aMalformedReplyFailsThePendingRequestWithItsId() = runTest {
        val harness = Harness().started(this)
        val id = harness.client.nextRequestId()
        val call = launch {
            val failure = assertFailsWith<EmulatorWorkerException> {
                harness.client.request(EmulatorWorkerRequest.LoadCore(id, "usf"), timeoutMs = 30_000)
            }
            assertTrue("core-loaded" in (failure.message ?: ""), failure.message)
        }
        runCurrent()
        val raw: dynamic = js("({ type: 'core-loaded' })")
        raw.id = id
        harness.workers[0].deliverRaw(raw)
        call.join()
    }

    private fun chunk(render: Int, seq: Int) = EmulatorWorkerResponse.RenderChunk(
        id = 0, render = render, seq = seq, zeroFramesBefore = 0, frames = 1,
        pcm = ArrayBuffer(4), loudnessLufs = -20.0, truePeakDbtp = -1.0, diagnostics = null,
    )

    /** Records what the client routes to one render. */
    class RecordingListener : EmulatorWorkerClient.RenderListener {
        val messages = mutableListOf<EmulatorWorkerResponse>()
        val broken = mutableListOf<String>()
        val lost = mutableListOf<String>()
        override fun onMessage(response: EmulatorWorkerResponse) {
            messages += response
        }
        override fun onRenderBroken(message: String) {
            broken += message
        }
        override fun onWorkerLost(message: String) {
            lost += message
        }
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

        /** Starts the client's worker and answers its ping. */
        suspend fun started(scope: kotlinx.coroutines.test.TestScope): Harness {
            val start = scope.launch { client.ensureStarted() }
            scope.runCurrent()
            workers[0].answerPings()
            start.join()
            return this
        }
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
