package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import net.sigmabeta.chipbox.player.common.clearTimeoutOnEventLoop
import net.sigmabeta.chipbox.player.common.setTimeoutOnEventLoop
import net.sigmabeta.sage.logging.Hatchet
import org.w3c.dom.Worker

/** The emulator worker could not start, or stopped working; [message] says which and why. */
class EmulatorWorkerException(message: String) : RuntimeException(message)

/**
 * The page's end of the emulator worker (`chipbox-worker.js`): starts it on first use, matches
 * replies to requests by `id`, and routes each worker render's messages to the listener registered
 * for its render number. A message for a render nobody listens to any more (one already closed) is
 * dropped.
 *
 * A render's chunks must arrive in order with no gap (`seq` 0, 1, 2, …), and every message must
 * decode: a gap, or a message that does not decode but names a render, breaks that render
 * ([RenderListener.onRenderBroken]) instead of being skipped, because a skipped chunk or a lost
 * `render-end` would otherwise leave a cache file with audio missing, or a writer waiting forever.
 * A broken render's later chunks are dropped; its `render-closed` is still delivered, so its owner
 * can close it and free the worker's core. A message that does not decode but carries the id of a
 * pending request fails that request; one that names a closed render is dropped; one that names
 * neither a render nor a pending request loses the worker, since it may have been a render's end.
 *
 * A worker that fails to start, raises an `error` or `messageerror` event, reports `worker-error`,
 * does not answer a request in time, or stops answering while a render is in flight ([WorkerLiveness]:
 * pinged when quiet, lost after [LIVENESS_TIMEOUT_MS] without a reply) is terminated and treated as
 * lost: every pending request fails and every listener is told, with an [EmulatorWorkerException]
 * whose message names the cause, so a playback waiting on it ends in an error instead of a hang.
 * The next use starts a fresh worker.
 *
 * Runs on the page's single thread; nothing here is called concurrently.
 */
class EmulatorWorkerClient(
    private val hatchet: Hatchet,
    private val scriptUrl: String = SCRIPT_URL,
    // Seams for tests under Node, which has no Worker: what to start and how to wait. [schedule]
    // returns a handle cancelling the scheduled block.
    private val createWorker: (String) -> Worker = { url -> Worker(url) },
    private val schedule: (ms: Int, block: () -> Unit) -> () -> Unit = { ms, block ->
        val handle = setTimeoutOnEventLoop(ms, block)
        val cancel: () -> Unit = { clearTimeoutOnEventLoop(handle) }
        cancel
    },
    private val now: () -> Double = ::performanceNow,
) {
    /** What a worker render's owner receives. */
    interface RenderListener {
        /** A `render-chunk` (in order), `render-loop-searched`, `render-end` or `render-closed` for this render. */
        fun onMessage(response: EmulatorWorkerResponse)

        /**
         * The render's message stream is broken ([message] says how): no more chunks or end will
         * be delivered, though the worker still runs and answers `close-render`.
         */
        fun onRenderBroken(message: String)

        /** The worker is gone; nothing more will arrive. */
        fun onWorkerLost(message: String)
    }

    private var worker: Worker? = null

    private var started: CompletableDeferred<Unit>? = null

    private var nextId = 1

    private var nextRender = 1

    private val pending = mutableMapOf<Int, CompletableDeferred<EmulatorWorkerResponse>>()

    /**
     * A registered render: its listener, the next chunk `seq` it expects, whether it broke, and
     * whether its `render-end` arrived.
     */
    private class Route(val listener: RenderListener) {
        var nextSeq = 0
        var broken = false
        var ended = false

        /** Still owed chunks or an end by the worker, so worth watching. */
        val inFlight: Boolean get() = !broken && !ended
    }

    private val routes = mutableMapOf<Int, Route>()

    private val liveness = WorkerLiveness(LIVENESS_INTERVAL_MS.toDouble(), LIVENESS_TIMEOUT_MS.toDouble())

    /** Whether a liveness tick is scheduled. */
    private var ticking = false

    /** A fresh request id. */
    fun nextRequestId(): Int = nextId++

    /** A fresh worker render number. */
    fun nextRenderNumber(): Int = nextRender++

    /** Starts the worker if it is not running and waits until it answers `ping`. */
    @OptIn(ExperimentalCoroutinesApi::class) // getCompleted() on a deferred known to be complete
    suspend fun ensureStarted() {
        started?.let {
            it.await()
            return
        }
        val ready = CompletableDeferred<Unit>()
        started = ready
        val created = try {
            createWorker(scriptUrl)
        } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
            started = null
            throw EmulatorWorkerException("The emulator worker ($scriptUrl) could not be created: ${t.message}")
        }
        worker = created
        // Each handler belongs to this worker: an event that arrives after it was replaced (queued
        // before its terminate()) must not route to, or kill, the worker that replaced it.
        created.onmessage = { event -> if (worker === created) onMessage(event.data) }
        created.onerror = { event ->
            val detail = event.asDynamic().message as? String
            event.preventDefault()
            if (worker === created) {
                lose(
                    if (ready.isCompleted) {
                        "The emulator worker stopped: ${detail ?: "error event"}"
                    } else {
                        "The emulator worker ($scriptUrl) failed to start: ${detail ?: "the script did not load"}"
                    },
                )
            }
        }
        created.asDynamic().onmessageerror = { _: dynamic ->
            if (worker === created) lose("The emulator worker sent a message that could not be read")
        }
        // The start completes or fails on its own (the pong, or the timer), not in the caller's
        // coroutine: a caller cancelled while waiting (a skip during the first play) only stops
        // waiting, and the worker it started stays usable for the next caller.
        val id = nextRequestId()
        val pong = CompletableDeferred<EmulatorWorkerResponse>()
        pending[id] = pong
        var cancelStartTimeout: (() -> Unit)? = null
        pong.invokeOnCompletion { cause ->
            cancelStartTimeout?.invoke()
            cancelStartTimeout = null
            pending.remove(id)
            if (worker !== created) return@invokeOnCompletion
            if (cause != null) {
                lose(cause.message ?: "The emulator worker's start failed")
                return@invokeOnCompletion
            }
            val reply = pong.getCompleted()
            if (reply is EmulatorWorkerResponse.Pong && reply.protocolVersion == EmulatorWorkerProtocol.VERSION) {
                hatchet.i("Emulator worker started (${reply.bundle}, protocol ${reply.protocolVersion}).")
                ready.complete(Unit)
                // A render registered before this worker existed (registration comes before the
                // request that started it) is watched from now on.
                ensureTicking()
            } else {
                lose("The emulator worker answered ping with $reply, not protocol ${EmulatorWorkerProtocol.VERSION}")
            }
        }
        cancelStartTimeout = schedule(START_TIMEOUT_MS.toInt()) {
            if (worker === created && !ready.isCompleted) {
                lose("The emulator worker ($scriptUrl) did not answer within $START_TIMEOUT_MS ms")
            }
        }
        post(EmulatorWorkerRequest.Ping(id))
        // Cancellation propagates from here without touching the worker; a failed start surfaces
        // as the EmulatorWorkerException that lose() completed `ready` with.
        ready.await()
    }

    /**
     * Starts the worker if needed, posts [request] and waits up to [timeoutMs] for the reply with
     * its id. Throws [EmulatorWorkerException] when the worker is lost or does not answer in time.
     */
    suspend fun request(request: EmulatorWorkerRequest, timeoutMs: Long): EmulatorWorkerResponse {
        ensureStarted()
        val target = worker
        val reply = CompletableDeferred<EmulatorWorkerResponse>()
        pending[request.id] = reply
        try {
            post(request)
            return withTimeout(timeoutMs) { reply.await() }
        } catch (timeout: TimeoutCancellationException) {
            // A worker that cannot answer within the bound is hung (a request runs synchronously
            // in it at worst for a core load or a track load): replace it.
            val message = "The emulator worker did not answer ${request::class.simpleName} within $timeoutMs ms"
            if (worker === target) lose(message)
            throw EmulatorWorkerException(message)
        } finally {
            pending.remove(request.id)
        }
    }

    /** Posts [request] without waiting for anything; a no-op when the worker is not running. */
    fun post(request: EmulatorWorkerRequest) {
        val target = worker ?: return
        val encoded = EmulatorWorkerProtocol.encode(request)
        target.postMessage(encoded.message, encoded.transfer)
    }

    /** Whether a worker is running (it may still be starting). */
    val isRunning: Boolean get() = worker != null

    fun register(render: Int, listener: RenderListener) {
        routes[render] = Route(listener)
        ensureTicking()
    }

    fun unregister(render: Int) {
        routes.remove(render)
    }

    private fun onMessage(data: Any?) {
        liveness.heard(now())
        val response = try {
            EmulatorWorkerProtocol.decodeResponse(data)
        } catch (malformed: MalformedWorkerMessage) {
            onMalformed(data, malformed)
            return
        }
        val render = when (response) {
            is EmulatorWorkerResponse.RenderChunk -> response.render
            is EmulatorWorkerResponse.RenderLoopSearched -> response.render
            is EmulatorWorkerResponse.RenderEnd -> response.render
            is EmulatorWorkerResponse.RenderClosed -> response.render
            else -> null
        }
        if (response is EmulatorWorkerResponse.WorkerError) {
            lose("The emulator worker could not read a message from the page: ${response.message}")
            return
        }
        if (render == null) {
            // A liveness ping's pong has no pending request and ends here.
            pending[response.id]?.complete(response)
            return
        }
        // A closed render's late messages land here with no route and are dropped.
        val route = routes[render] ?: return
        when {
            response is EmulatorWorkerResponse.RenderClosed -> route.listener.onMessage(response)

            route.broken -> Unit

            response is EmulatorWorkerResponse.RenderChunk && response.seq != route.nextSeq -> breakRoute(
                render,
                route,
                "Worker render $render lost audio: expected chunk ${route.nextSeq}, received chunk ${response.seq}",
            )

            else -> {
                if (response is EmulatorWorkerResponse.RenderChunk) route.nextSeq++
                if (response is EmulatorWorkerResponse.RenderEnd) route.ended = true
                route.listener.onMessage(response)
            }
        }
    }

    private fun onMalformed(data: Any?, malformed: MalformedWorkerMessage) {
        val type = EmulatorWorkerProtocol.typeOf(data)
        val render = EmulatorWorkerProtocol.renderOf(data)
        val route = render?.let { routes[it] }
        val request = pending[EmulatorWorkerProtocol.idOf(data)]
        val message = "The emulator worker sent a malformed '$type' message: ${malformed.message}"
        when {
            // A reply to a request still waiting, first: a render's route is registered before
            // its open-render is sent, so a malformed render-opened names both. Failing the open
            // ends it at once, and its caller closes the render.
            request != null -> request.completeExceptionally(EmulatorWorkerException(message))

            route != null && !route.broken -> breakRoute(render, route, "Worker render $render failed. $message")

            // A render that is closed or already broken: nobody waits for this message.
            render != null -> hatchet.w("Dropped: $message")

            // Nothing says whom it was for, and it may have been a render's end, which that render
            // would otherwise wait for forever while the worker keeps answering pings. A worker of
            // the right protocol version never sends this, so it is a broken worker: replace it.
            else -> lose(message)
        }
    }

    private fun breakRoute(render: Int, route: Route, message: String) {
        hatchet.e(message)
        route.broken = true
        route.listener.onRenderBroken(message)
    }

    /**
     * Schedules liveness ticks while a render is in flight: registered, and neither ended nor
     * broken. A render that has ended stays registered until it is closed (a paused track keeps
     * it open for as long as it is paused), but the worker owes it nothing more, so nothing is
     * watched and no timer runs. A render still in flight is watched even while the page is
     * paused and grants no credit: a worker that died meanwhile would otherwise leave the writer
     * waiting forever when playback resumes.
     *
     * A render whose loop search let the page seal its cache file early never ends: the page takes no
     * more chunks, so the worker waits for credit and sends no `render-end`. It counts as in flight,
     * and is pinged, until its source closes.
     */
    private fun ensureTicking() {
        if (ticking || worker == null || routes.values.none { it.inFlight }) return
        ticking = true
        // The compiler rejects a bare call (unused return value under -Werror), and the handle is
        // not needed: each tick reschedules itself while a render is in flight.
        schedule(LIVENESS_INTERVAL_MS, ::tick).let {}
    }

    private fun tick() {
        ticking = false
        if (worker == null || routes.values.none { it.inFlight }) {
            liveness.reset()
            return
        }
        if (pending.isNotEmpty()) {
            // A pending request may run synchronously in the worker; its own timeout bounds it.
            liveness.reset()
        } else {
            when (val action = liveness.tick(now())) {
                WorkerLiveness.Action.Nothing -> Unit

                WorkerLiveness.Action.Ping -> post(EmulatorWorkerRequest.Ping(nextRequestId()))

                is WorkerLiveness.Action.Lose -> {
                    lose(
                        "The emulator worker stopped answering: no reply to a ping for " +
                            "${action.silentMs.toInt()} ms while a render was in flight",
                    )
                    return
                }
            }
        }
        ensureTicking()
    }

    /** Terminates the worker and fails everything waiting on it; the next use starts a new one. */
    private fun lose(message: String) {
        val lost = worker ?: return
        hatchet.e(message)
        worker = null
        liveness.reset()
        lost.terminate()
        val failure = EmulatorWorkerException(message)
        started?.completeExceptionally(failure)
        started = null
        val waiting = pending.values.toList()
        pending.clear()
        waiting.forEach { it.completeExceptionally(failure) }
        val owners = routes.values.map { it.listener }
        routes.clear()
        owners.forEach { it.onWorkerLost(message) }
    }

    companion object {
        /** Where the server serves the worker bundle (see `apps/js-worker`). */
        const val SCRIPT_URL = "/chipbox-worker.js"

        /** Start to `pong` is ~15 ms when healthy; this only bounds a broken start. */
        const val START_TIMEOUT_MS = 10_000L

        /** How often a watched worker is checked, and pinged when it has been quiet this long. */
        const val LIVENESS_INTERVAL_MS = 1_000

        /**
         * How long a ping may go unanswered, with nothing else heard, before the worker is lost.
         * A healthy worker answers between core buffers: ~50 ms at most for the slowest family at
         * full speed, ~250 ms under 4x CPU throttling.
         */
        const val LIVENESS_TIMEOUT_MS = 4_000
    }
}
