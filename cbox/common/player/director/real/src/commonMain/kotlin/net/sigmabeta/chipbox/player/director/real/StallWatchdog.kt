package net.sigmabeta.chipbox.player.director.real

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.time.TimeSource

/**
 * Calls [onStall] once [timeoutMs] pass without an [arm], unless [disarm] comes first.
 *
 * [arm] runs on every progress signal, about 20 times a second while audio plays. Rather than
 * cancel and relaunch a timer each time, it moves a deadline that one sleeping job checks when it
 * wakes; the job sleeps again until the deadline if it has moved. So the stall still fires exactly
 * [timeoutMs] after the last [arm], with no job or cancellation per tick.
 *
 * Not thread-safe: call it from one thread, as [RealDirector]'s single-threaded scope does.
 *
 * @param nowMs a monotonic clock in milliseconds, on the same time base as [delay] in [scope]
 *   (a test passes its scheduler's virtual time)
 */
internal class StallWatchdog(
    private val scope: CoroutineScope,
    private val timeoutMs: Long,
    private val nowMs: () -> Long,
    private val onStall: suspend () -> Unit,
) {
    private var deadlineMs = 0L
    private var job: Job? = null

    // Set while [onStall] runs. An [arm] then must not just move the deadline, since the job is
    // past checking it; it restarts the timer instead, as a re-arm always did.
    private var firing = false

    /** Whether a stall is being watched for. */
    val isArmed: Boolean get() = job != null

    /** Watch for a stall, or push the deadline of the current watch out to [timeoutMs] from now. */
    fun arm() {
        deadlineMs = nowMs() + timeoutMs
        if (job == null || firing) {
            job?.cancel()
            firing = false
            job = scope.launch { watch() }
        }
    }

    /** Stop watching. Does nothing when not armed. */
    fun disarm() {
        job?.cancel()
        job = null
        firing = false
    }

    private suspend fun watch() {
        var remainingMs = deadlineMs - nowMs()
        while (remainingMs > 0) {
            delay(remainingMs)
            remainingMs = deadlineMs - nowMs()
        }
        val self = currentCoroutineContext().job
        firing = true
        onStall()
        if (job === self) {
            job = null
            firing = false
        }
    }

    companion object {
        /** A [nowMs] on the system's monotonic clock, for production use. */
        fun monotonicClock(): () -> Long {
            val start = TimeSource.Monotonic.markNow()
            return { start.elapsedNow().inWholeMilliseconds }
        }
    }
}
