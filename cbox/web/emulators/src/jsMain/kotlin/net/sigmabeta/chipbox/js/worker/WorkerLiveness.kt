package net.sigmabeta.chipbox.js.worker

/**
 * Decides when an emulator worker that ought to be answering has stopped: the page's liveness
 * check for its worker renders. Pure; the caller supplies the clock and acts on the result.
 *
 * The caller [tick]s every [intervalMs] while it is *watching* (a worker render is registered and
 * no request is pending) and reports every message from the worker with [heard]. Anything the
 * worker sends counts as a sign of life, so while chunks flow no ping is needed; when the worker
 * has been quiet for an interval the check asks for a ping, and declares the worker dead when
 * that ping goes unanswered, with nothing else heard, for [timeoutMs].
 *
 * Telling a busy worker from a dead one: once a render is open, the worker's render loop yields
 * to its message loop between chunks and at least every few core buffers while silence is held,
 * so a healthy worker answers a ping within a few buffers' time (tens of milliseconds at full
 * speed, a few hundred under heavy CPU throttling); [timeoutMs] is far above that. The long
 * synchronous calls (a core module's `importScripts`, `loadTrack`) happen inside a pending
 * request, which the caller does not watch: each request is bounded by its own timeout instead.
 *
 * A tick that comes late (more than two intervals after the previous one) means the page itself
 * was stalled, so a reply may be queued behind it; such a tick starts a fresh ping instead of
 * judging the worker.
 */
class WorkerLiveness(private val intervalMs: Double, private val timeoutMs: Double) {
    /** What the caller should do after a [tick]. */
    sealed interface Action {
        data object Nothing : Action

        data object Ping : Action

        /** The worker has not answered a ping for [silentMs]. */
        data class Lose(val silentMs: Double) : Action
    }

    private var lastHeard = Double.NEGATIVE_INFINITY
    private var pingSentAt: Double? = null
    private var lastTick: Double? = null

    /** The worker sent something at [now]. */
    fun heard(now: Double) {
        lastHeard = now
    }

    /** Forgets everything: the caller stopped watching, or has a new worker. */
    fun reset() {
        pingSentAt = null
        lastTick = null
    }

    fun tick(now: Double): Action {
        val previous = lastTick
        lastTick = now
        if (previous != null && now - previous > 2 * intervalMs) {
            pingSentAt = now
            return Action.Ping
        }
        val sent = pingSentAt
        if (sent != null && lastHeard < sent) {
            return if (now - sent >= timeoutMs) Action.Lose(now - sent) else Action.Nothing
        }
        if (now - lastHeard < intervalMs) {
            pingSentAt = null
            return Action.Nothing
        }
        pingSentAt = now
        return Action.Ping
    }
}
