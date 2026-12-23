package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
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
    fun startingTheWorkerClearsTheStartTimeout() = runTest {
        val harness = Harness()

        harness.started(this)

        assertEquals(0, harness.timers.scheduled, "the start timeout is cleared once the worker answers")
    }

    @Test
    fun aSecondCallerWaitingOnTheFirstStartGetsTheWorkerWhenTheFirstIsCancelled() = runTest {
        val harness = Harness()
        val first = launch { harness.client.ensureStarted() }
        runCurrent()
        var secondStarted = false
        val second = launch {
            harness.client.ensureStarted()
            secondStarted = true
        }
        runCurrent()
        assertEquals(1, harness.workers.size, "the second caller waits on the first start")

        first.cancelAndJoin()
        harness.workers[0].answerPings()
        second.join()

        assertTrue(secondStarted, "the second caller gets the worker")
        assertEquals(1, harness.workers.size)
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
    fun aMalformedStartReplyFailsTheStartLosesTheWorkerAndTheNextUseStartsAFreshOne() = runTest {
        val harness = Harness()
        val start = launch {
            val failure = assertFailsWith<EmulatorWorkerException> { harness.client.ensureStarted() }
            assertTrue("malformed 'pong'" in (failure.message ?: ""), failure.message)
        }
        runCurrent()
        val pingId = harness.workers[0].posted.single().id as Int
        val raw: dynamic = js("({ type: 'pong' })")
        raw.id = pingId
        harness.workers[0].deliverRaw(raw)
        runCurrent()

        assertTrue(start.isCompleted, "a malformed start reply fails the start at once instead of hanging")
        assertTrue(harness.workers[0].terminated, "the worker that sent a malformed start reply is replaced")
        val second = launch { harness.client.ensureStarted() }
        runCurrent()
        assertEquals(2, harness.workers.size, "the next use starts a fresh worker")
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
    fun aChunkWhosePcmDoesNotMatchItsFramesBreaksTheRender() = runTest {
        val harness = Harness().started(this)
        val listener = RecordingListener()
        harness.client.register(6, listener)
        harness.workers[0].deliver(
            EmulatorWorkerResponse.RenderChunk(
                id = 0, render = 6, seq = 0, zeroFramesBefore = 0, frames = 3,
                pcm = ArrayBuffer(4), loudnessLufs = -20.0, truePeakDbtp = -1.0, diagnostics = null,
            ),
        )
        assertEquals(emptyList(), listener.messages)
        assertTrue("render-chunk" in listener.broken.single(), listener.broken.single())
    }

    @Test
    fun aMalformedMessageNamingNoRenderAndNoRequestLosesTheWorker() = runTest {
        val harness = Harness().started(this)
        val listener = RecordingListener()
        harness.client.register(1, listener)
        // It could have been render 1's end: the render must not wait for it forever.
        harness.workers[0].deliverRaw(js("({ type: 'render-end', id: 0 })"))
        assertTrue(harness.workers[0].terminated)
        assertTrue("malformed 'render-end'" in listener.lost.single(), listener.lost.single())
    }

    @Test
    fun aMalformedMessageForAClosedRenderIsDropped() = runTest {
        val harness = Harness().started(this)
        harness.client.register(1, RecordingListener())
        harness.client.unregister(1)
        harness.workers[0].deliverRaw(js("({ type: 'render-chunk', id: 0, render: 1 })"))
        assertFalse(harness.workers[0].terminated, "a late message for a closed render concerns nobody")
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

    @Test
    fun aMalformedRenderOpenedFailsTheOpenAtOnceAndLeavesTheRouteAndWorker() = runTest {
        // The page registers a render's route before it sends open-render, so a malformed reply
        // names both the pending open (its id) and a live route (its render).
        val harness = Harness().started(this)
        val listener = RecordingListener()
        harness.client.register(2, listener)
        val id = harness.client.nextRequestId()
        var failure: Throwable? = null
        val call = launch {
            failure = assertFailsWith<EmulatorWorkerException> {
                harness.client.request(
                    EmulatorWorkerRequest.OpenRender(
                        id = id, render = 2, core = "usf", mainFile = "main.miniusf", files = emptyList(),
                        trackNumber = 0, trackLengthMs = 1_000L, fadeLengthMs = 0L, title = "t",
                        chunkFrames = 4_096, window = 2,
                    ),
                    timeoutMs = 30_000,
                )
            }
        }
        runCurrent()
        val raw: dynamic = js("({ type: 'render-opened', render: 2 })")
        raw.id = id
        harness.workers[0].deliverRaw(raw)
        runCurrent()

        assertTrue(call.isCompleted, "the open fails at once, not after its 30 s timeout")
        assertTrue("render-opened" in (failure?.message ?: ""), failure?.message)
        assertEquals(emptyList(), listener.broken, "the open's caller handles it; the route is not broken")
        assertFalse(harness.workers[0].terminated, "only that render is affected")
    }

    @Test
    fun aWorkerThatStopsAnsweringDuringARenderIsLostAndTheRenderToldWithin5s() = runTest {
        val harness = Harness().started(this)
        val listener = RecordingListener()
        harness.client.register(1, listener)
        harness.timers.runDue(4_900)
        assertFalse(harness.workers[0].terminated, "a ping only 3.9 s old is not yet a dead worker")
        harness.timers.runDue(200)
        assertTrue(harness.workers[0].terminated)
        assertEquals(1, listener.lost.size)
        assertTrue("stopped answering" in listener.lost[0], listener.lost[0])
    }

    @Test
    fun aRenderRegisteredBeforeTheWorkerStartsIsWatchedOnceItStarts() = runTest {
        val harness = Harness()
        val listener = RecordingListener()
        harness.client.register(1, listener)
        val id = harness.client.nextRequestId()
        val call = launch { harness.client.request(EmulatorWorkerRequest.LoadCore(id, "usf"), timeoutMs = 30_000) }
        runCurrent()
        val worker = harness.workers.single()
        worker.answerPings()
        runCurrent()
        worker.deliver(EmulatorWorkerResponse.CoreLoaded(id, "usf", 1.0))
        call.join()

        // The worker now hangs: it answers nothing more.
        harness.timers.runDue(5_100)
        assertTrue(worker.terminated, "a hung worker is lost even though the render was registered before it started")
        assertTrue("stopped answering" in listener.lost.single(), listener.lost.single())
    }

    @Test
    fun aWorkerThatAnswersPingsIsKeptThroughALongQuietRender() = runTest {
        val harness = Harness().started(this)
        harness.workers[0].autoPong = true
        val listener = RecordingListener()
        harness.client.register(1, listener)
        harness.timers.runDue(60_000)
        assertFalse(harness.workers[0].terminated)
        assertEquals(emptyList(), listener.lost)
        val pings = harness.workers[0].posted.count { it.type == EmulatorWorkerProtocol.PING }
        assertTrue(pings in 2..61, "about one ping a second while quiet, was $pings")
    }

    @Test
    fun chunksCountAsLifeSoAFlowingRenderIsNotPinged() = runTest {
        val harness = Harness().started(this)
        val listener = RecordingListener()
        harness.client.register(1, listener)
        val before = harness.workers[0].posted.size
        repeat(20) { seq ->
            harness.timers.runDue(500)
            harness.workers[0].deliver(chunk(render = 1, seq = seq))
        }
        assertFalse(harness.workers[0].terminated)
        assertEquals(before, harness.workers[0].posted.size, "no ping while chunks arrive")
    }

    @Test
    fun nothingIsWatchedOrScheduledWithNoRenderOpen() = runTest {
        val harness = Harness().started(this)
        val listener = RecordingListener()
        harness.client.register(1, listener)
        harness.client.unregister(1)
        harness.timers.runDue(30_000)
        assertFalse(harness.workers[0].terminated)
        assertEquals(0, harness.timers.scheduled, "the tick stops once nothing is open")
    }

    @Test
    fun aFinishedRenderIsNotWatchedThoughItStaysRegistered() = runTest {
        val harness = Harness().started(this)
        val worker = harness.workers[0]
        harness.client.register(1, RecordingListener())
        worker.deliver(chunk(render = 1, seq = 0))
        worker.deliver(EmulatorWorkerResponse.RenderEnd(0, 1, null, false, -20.0, -1.0))
        val posted = worker.posted.size
        // The render stays registered until it is closed (a paused track keeps it open), but with
        // nothing left to render the worker owes it nothing: no ticks, no pings, no loss.
        harness.timers.runDue(30_000)
        assertEquals(posted, worker.posted.size, "no ping after the render ended")
        assertEquals(0, harness.timers.scheduled, "no timer after the render ended")
        assertFalse(worker.terminated)
    }

    @Test
    fun aBrokenRenderIsNotWatched() = runTest {
        val harness = Harness().started(this)
        harness.client.register(1, RecordingListener())
        harness.workers[0].deliver(chunk(render = 1, seq = 1))
        harness.timers.runDue(30_000)
        assertEquals(0, harness.timers.scheduled)
        assertFalse(harness.workers[0].terminated)
    }

    @Test
    fun aPendingRequestIsBoundedByItsOwnTimeoutAndATimeoutLosesTheWorker() = runTest {
        val harness = Harness().started(this)
        harness.client.register(1, RecordingListener())
        val call = launch {
            val failure = assertFailsWith<EmulatorWorkerException> {
                harness.client.request(EmulatorWorkerRequest.LoadCore(harness.client.nextRequestId(), "usf"), 30_000)
            }
            assertTrue("within 30000 ms" in (failure.message ?: ""), failure.message)
        }
        runCurrent()
        harness.timers.runDue(20_000)
        assertFalse(harness.workers[0].terminated, "a synchronous core load is not judged by pings")
        advanceTimeBy(30_001)
        call.join()
        assertTrue(harness.workers[0].terminated, "a request timeout replaces the worker")
    }

    @Test
    fun aWorkerErrorLosesTheWorker() = runTest {
        val harness = Harness().started(this)
        val listener = RecordingListener()
        harness.client.register(2, listener)
        harness.workers[0].deliver(EmulatorWorkerResponse.WorkerError(-1, "could not be deserialized"))
        assertTrue(harness.workers[0].terminated)
        assertTrue("could not be deserialized" in listener.lost.single(), listener.lost.single())
    }

    @Test
    fun lateEventsFromAReplacedWorkerDoNotTouchItsReplacement() = runTest {
        val harness = Harness().started(this)
        val old = harness.workers[0]
        old.deliver(EmulatorWorkerResponse.WorkerError(-1, "first worker broke"))
        assertTrue(old.terminated)

        val restart = launch { harness.client.ensureStarted() }
        runCurrent()
        val replacement = harness.workers[1]
        replacement.answerPings()
        restart.join()
        val listener = RecordingListener()
        harness.client.register(1, listener)

        old.raiseError("late error")
        old.raiseMessageError()
        old.deliver(EmulatorWorkerResponse.WorkerError(-1, "late worker-error"))
        old.deliver(chunk(render = 1, seq = 0))

        assertFalse(replacement.terminated, "a late event from the old worker must not kill its replacement")
        assertEquals(emptyList(), listener.lost)
        assertEquals(emptyList(), listener.messages, "the old worker's messages are not routed")
        replacement.deliver(chunk(render = 1, seq = 0))
        assertEquals(1, listener.messages.size, "the replacement's own chunk 0 is still expected")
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
            now = { timers.now },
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
        private val due = mutableListOf<Timer>()

        private class Timer(val at: Double, val block: () -> Unit)

        /** Schedules [block] and returns the handle that cancels it. */
        fun schedule(ms: Int, block: () -> Unit): () -> Unit {
            val timer = Timer(now + ms, block)
            due += timer
            return { due.remove(timer) }
        }

        /** Timers waiting to run. */
        val scheduled: Int get() = due.size

        /** Advances the clock by [ms], running every timer that comes due at its own time, in order. */
        fun runDue(ms: Int) {
            val target = now + ms
            while (true) {
                val next = due.filter { it.at <= target }.minByOrNull { it.at } ?: break
                due.remove(next)
                now = next.at
                next.block()
            }
            now = target
        }
    }

    /** A plain object standing in for a DOM Worker: records posts, delivers replies. */
    class FakeWorker {
        val posted = mutableListOf<dynamic>()
        var terminated = false

        /** Answer every ping at once, as a healthy worker would. */
        var autoPong = false
        val worker: Worker

        init {
            val fake: dynamic = js("({})")
            fake.postMessage = { message: dynamic, _: dynamic ->
                posted.add(message)
                if (autoPong && message.type == EmulatorWorkerProtocol.PING) answerPings()
            }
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

        /** Raises the worker's `error` event. */
        fun raiseError(message: String) {
            val event: dynamic = js("({ preventDefault: function() {} })")
            event.message = message
            worker.asDynamic().onerror(event)
        }

        /** Raises the worker's `messageerror` event. */
        fun raiseMessageError() {
            worker.asDynamic().onmessageerror(js("({})"))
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
