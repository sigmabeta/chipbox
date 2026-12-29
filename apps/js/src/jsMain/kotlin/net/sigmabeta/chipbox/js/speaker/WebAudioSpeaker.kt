@file:Suppress("FunctionName", "VariableNaming")

package net.sigmabeta.chipbox.js.speaker

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.Promise
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.common.OUTPUT_START_TIMEOUT_MS
import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import net.sigmabeta.chipbox.player.common.STALL_TIMEOUT_MS
import net.sigmabeta.chipbox.player.common.setTimeoutOnEventLoop
import net.sigmabeta.chipbox.player.resampler.Resampler
import net.sigmabeta.chipbox.player.resampler.ResamplerDebugInfo
import net.sigmabeta.chipbox.player.speaker.AudioInitEvent
import net.sigmabeta.chipbox.player.speaker.AudioInitPhase
import net.sigmabeta.chipbox.player.speaker.AudioInitState
import net.sigmabeta.chipbox.player.speaker.BaseSpeaker
import net.sigmabeta.chipbox.player.speaker.ClockPosition
import net.sigmabeta.chipbox.player.speaker.reduce
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.logging.Hatchet
import org.khronos.webgl.Float32Array
import org.w3c.dom.MessagePort
import org.w3c.dom.MessageEvent
import org.w3c.dom.events.Event

/**
 * [BaseSpeaker] backed by Web Audio. Resamples each [AudioBuffer]'s S16 PCM to the AudioContext's
 * rate with the injected single-technique [resampler], converts to Float32, and posts it to
 * `chipbox-audio-worklet.js` — now a plain FIFO that plays frames at the context rate.
 *
 * ### Gesture unlock
 * Browsers only let an `AudioContext` start from a user gesture; Safari is strict about the
 * `resume()` call being inside the click handler. [prepareForPlayback] creates the context and
 * resumes it synchronously from [net.sigmabeta.chipbox.player.director.Director.request], so the
 * first play is audible without a second click.
 *
 * ### Prewarm
 * The first `new AudioContext()` in a browser process is a ~50 ms main-thread task. Once the browser
 * lets the page start audio (a user activation, or Firefox's autoplay policy), the context is
 * created while the page is idle and suspended at once, so the first play's gesture only resumes
 * it. Before that, nothing is created early (Chrome warns in the console about a context created
 * without activation), and a play that comes first creates the context in its gesture as before.
 *
 * ### Worklet lifecycle
 * The node/context survive [teardown] (a stop only flushes the FIFO) — rebuilding them on every
 * play would re-trigger the autoplay gate and, historically, leave the sink permanently mute after
 * an end-of-setlist. Initialization is modelled by [AudioInitState] (`Idle → Preparing → Ready |
 * Failed`) with a bounded timeout and one retry; a terminal failure emits a visible
 * [net.sigmabeta.chipbox.player.speaker.SpeakerEvent.Error]. The consume loop waits for
 * [awaitSinkReady] before dequeuing a buffer, so frames that arrive while the worklet loads are
 * held by producer backpressure instead of being dropped, and a failed/suspended sink can neither
 * drain a track at CPU speed nor block the loop forever.
 *
 * The [resampler] is resolved from the user's saved setting when the graph builds this (changing it
 * takes effect on the next launch — no live switching). A worklet stream must always reach the
 * context rate, so OS mode maps to the linear kernel in DI rather than bypassing; only a source rate
 * already equal to the context rate skips resampling.
 *
 * The worklet posts `{type: "consumed", frames}` back after each FIFO head shift (in output frames);
 * [awaitSinkCapacity] uses those to throttle the consume loop to actual playback rate, so
 * `SpeakerEvent.TrackChange` (and now-playing metadata) stays aligned with audible output.
 * [hasAudioToPlay] uses them to let the worklet play its queue out at the end. A context that stops
 * running meanwhile is waited for like before a buffer ([awaitSinkReady]).
 *
 * ### Context states
 * Besides "suspended", a context can be "interrupted": the system took the audio away, as a phone call
 * does on an iPhone. It goes on by itself afterwards, and may reject `resume()` until then. `state` is
 * also behind: it reads "running" for a while after `suspend()`. So the wait for a context goes by its
 * state and not by what `resume()` returns, and a play resumes it whatever the state reads.
 */
class WebAudioSpeaker(
    bufferManager: ConsumerBufferManager,
    hatchet: Hatchet,
    private val resampler: Resampler?,
    dispatchers: SageDispatchers,
) : BaseSpeaker(bufferManager, hatchet, dispatchers.computation) {

    private val initScope = CoroutineScope(SupervisorJob() + dispatchers.computation)
    private var initJob: Job? = null
    private val initState = MutableStateFlow(AudioInitState())

    private var audioContext: AudioContext? = null
    private var workletNode: AudioWorkletNode? = null
    private var workletPort: MessagePort? = null
    private var pageHideInstalled = false

    // Native rate of the audio currently flowing; a change is a discontinuity that resets the
    // resampler. JS is single-threaded so a plain var is safe.
    private var currentInputRate: Int = 0
    private var resampleBuffer: ShortArray = ShortArray(0)

    // Driven by AudioContext.currentTime, at realtime. Going by the buffers would race ahead of
    // playback, because the consume loop drains BufferManager faster than realtime when the cache is
    // far render-ahead.
    private val clockPosition = ClockPosition()

    // Backpressure accounting in OUTPUT (context-rate) frames — both reset on flush.
    // `postedOutputFrames` is the cumulative total handed to the worklet since the last flush;
    // `consumedOutputFrames` is what the worklet has reported as fully output. The delta is the
    // queue depth `awaitSinkCapacity` keeps below [MAX_QUEUE_DEPTH_FRAMES].
    private var postedOutputFrames: Long = 0L
    private val consumedOutputFrames = MutableStateFlow(0L)

    // Prewarm: the first `new AudioContext()` in a browser process is a ~50 ms main-thread task.
    // Done while the page is idle, the click that starts playback only resumes the context.
    private var released = false
    private var activationListener: ((Event) -> Unit)? = null

    init {
        schedulePrewarm()
    }

    override fun prepareForPlayback() {
        val ctx = ensureContext() ?: return
        if (initState.value.isReady) {
            // Already unlocked; a pause (or an OS policy) may have suspended the context.
            resumeContext(ctx)
            return
        }
        beginInit(ctx)
    }

    override fun isSinkReady(): Boolean = initState.value.isReady && audioContext?.state == "running"

    override suspend fun awaitSinkReady(): Boolean {
        val current = initState.value
        if (current.isReady) return awaitContextRunning()

        // Defensive: if playback was started through a path that did not go through the gesture
        // seam, start initialization here rather than waiting for an init that was never begun.
        if (current.phase == AudioInitPhase.IDLE || current.mayRetry) {
            val ctx = ensureContext()
            if (ctx != null) beginInit(ctx)
        }

        val awaited = audioContext
        val settled = when {
            initState.value.isReady -> initState.value

            initState.value.isTerminalFailure -> initState.value

            else -> withTimeoutOrNull(OUTPUT_START_TIMEOUT_MS) {
                initState.first { it.isReady || it.isTerminalFailure }
            }
        }

        // The time was up for a context that a play has since replaced. The new one gets its own.
        if (settled == null && audioContext !== awaited) return true
        if (settled == null) {
            failTerminal("the AudioWorklet didn't become ready in time")
            return false
        }
        return settled.isReady
    }

    /** A context that isn't running takes buffers without playing them, which would be reported as playing.
     *  Wait for the browser to let it run. */
    private suspend fun awaitContextRunning(): Boolean {
        val ctx = audioContext ?: return true
        resumeContext(ctx)
        val _ = withTimeoutOrNull(OUTPUT_WAIT_TIMEOUT_MS) { ctx.awaitRunningOrClosed() }
        // A play has replaced it meanwhile: the consume loop asks again, about the new one.
        if (audioContext !== ctx || ctx.state == "running") return true
        emitNotRunning(ctx)
        return false
    }

    override fun onAudioReceived(audio: AudioBuffer) {
        val port = workletPort ?: return
        val ctx = audioContext ?: return
        val outputRate = ctx.sampleRate.toInt()

        clockPosition.onBuffer(
            trackId = audio.trackId,
            frameIndex = audio.frameIndex,
            frames = audio.data.size / SHORTS_PER_FRAME,
            sampleRate = audio.sampleRate,
            nowSeconds = ctx.currentTime,
        )

        if (audio.sampleRate != currentInputRate) {
            currentInputRate = audio.sampleRate
            // A new input rate is a discontinuity; the resampler also self-resets, but clear it
            // here so the first buffer at the new rate never carries phase from the previous one.
            resampler?.reset()
            updateResamplerDebug(
                ResamplerDebugInfo(
                    mode = resampler?.let { it::class.simpleName } ?: "OS",
                    active = isResampling(outputRate),
                    inputRateHz = audio.sampleRate,
                    outputRateHz = outputRate,
                )
            )
        }

        // Produce interleaved S16 at the context rate (resampled, or the input as-is when bypassed),
        // then convert to Float32 and post. The worklet just plays it.
        val converter = resampler
        val outputData: ShortArray
        val outputFrames: Int
        if (converter == null || !isResampling(outputRate)) {
            outputData = audio.data
            outputFrames = audio.data.size / SHORTS_PER_FRAME
        } else {
            val inputFrames = audio.data.size / SHORTS_PER_FRAME
            val neededShorts = converter.maxOutputFrames(inputFrames, currentInputRate, outputRate) * SHORTS_PER_FRAME
            if (resampleBuffer.size < neededShorts) resampleBuffer = ShortArray(neededShorts)
            outputFrames = converter.process(audio.data, inputFrames, currentInputRate, outputRate, resampleBuffer)
            outputData = resampleBuffer
        }

        val sampleCount = outputFrames * SHORTS_PER_FRAME
        val floats = Float32Array(sampleCount)
        for (i in 0 until sampleCount) {
            floats.asDynamic()[i] = outputData[i].toFloat() / Short.MAX_VALUE.toFloat()
        }
        val message = js("{}")
        message.type = "buffer"
        message.samples = floats
        port.postMessage(message)
        postedOutputFrames += outputFrames.toLong()
    }

    /** True when the injected kernel actually converts — a kernel is set and the source rate differs
     *  from the context [outputRate]. */
    private fun isResampling(outputRate: Int): Boolean = resampler != null && currentInputRate != outputRate

    override suspend fun awaitSinkCapacity() {
        // One window in two halves: after a blocked main thread or a sleeping tab, the timer can run out
        // before the `consumed` messages that queued up meanwhile are handled. They are in the second half.
        val hasCapacity = hasCapacityWithin(OUTPUT_WAIT_TIMEOUT_MS / 2) ||
            hasCapacityWithin(OUTPUT_WAIT_TIMEOUT_MS / 2)

        // Deliberately terminal, with no in-place retry: the queue has been full and the worklet
        // has reported no progress for the whole window, and a browser-suspended context can only
        // be resumed from a user gesture anyway. The director's ERROR + Play recovery loads the track
        // again with a fresh budget and a real gesture behind it: from what was heard of it when the
        // browser blocked audio, else from the top (see RealDirector.restartCurrentTrack).
        if (!hasCapacity) {
            val ctx = audioContext
            if (ctx == null || ctx.state == "running") {
                emitError("Audio output stalled: the audio worklet stopped reporting progress.")
            } else {
                emitNotRunning(ctx)
            }
            // The director responds to SpeakerEvent.Error with StopSpeaker, which cancels this
            // loop; waiting for that cancellation cannot spin or drain the buffer manager.
            awaitCancellation()
        }
    }

    /** A closed context is gone, and the next play makes another. Any other that doesn't run is kept from it by
     *  the browser until the user presses play again, which goes on from here. */
    private fun emitNotRunning(ctx: AudioContext) = when (ctx.state) {
        "closed" -> emitError("Audio output stalled: the AudioContext was closed.")

        else -> emitBlocked(
            "Audio output stalled: the AudioContext is ${ctx.state} (the browser blocked playback; press play again).",
        )
    }

    private suspend fun hasCapacityWithin(timeoutMs: Long): Boolean {
        // A pause cancels this wait before it suspends the context, so one that isn't running here means
        // the browser blocked audio: no `consumed` message comes unless it can be resumed.
        audioContext?.takeIf { it.state != "running" }?.let(::resumeContext)
        return withTimeoutOrNull(timeoutMs) {
            consumedOutputFrames.first { consumed -> postedOutputFrames - consumed <= MAX_QUEUE_DEPTH_FRAMES }
        } != null
    }

    /** The context's rate is fixed, so a track at another rate needs no wait, but the end of the queue does. */
    override fun hasAudioToPlay(): Boolean =
        workletPort != null && consumedOutputFrames.value < postedOutputFrames

    override fun flushSink() {
        clockPosition.onFlush()
        forgetQueue()
        val port = workletPort ?: return
        val flush = js("{}")
        flush.type = "flush"
        port.postMessage(flush)
    }

    private fun forgetQueue() {
        postedOutputFrames = 0L
        consumedOutputFrames.value = 0L
        resampler?.reset()
    }

    override fun onPaused() {
        // An attempt to start would resume the context during the pause, or run out of time on one that can't
        // run yet, and report that. The next play makes another.
        abandonStart()
        // AudioContext.currentTime freezes under suspend(), so the position reference stays
        // valid across pause without any tracking on our end.
        // One that the browser suspended is told too: it may have been asked to resume, and would play on
        // in the pause as soon as the browser lets it.
        audioContext?.suspend()?.ignoreFailure("suspend", hatchet)
    }

    override fun onResumed() {
        audioContext?.let(::resumeContext)
    }

    override fun teardown() {
        // Stop only discards queued audio. The node + context intentionally survive: closing and
        // rebuilding them would re-trigger the user-gesture gate on the next play (and the old
        // `initStarted = true` latch left every play after an end-of-setlist silent).
        flushSink()
        clockPosition.reset()
        // Reset the rate gate so the next play re-resets the (injected, fixed) resampler.
        currentInputRate = 0
        updateResamplerDebug(null)

        abandonStart()
    }

    /** Drop an attempt to start that is in flight or has failed; the next play gets a fresh two-attempt
     *  budget. A ready sink keeps its state so playback is instantly usable. */
    private fun abandonStart() {
        val current = initState.value
        if (current.phase == AudioInitPhase.PREPARING || current.phase == AudioInitPhase.FAILED) {
            initJob?.cancel()
            initJob = null
            initState.value = current.reduce(AudioInitEvent.Reset)
        }
    }

    override fun release() {
        super.release()
        released = true
        removeActivationListener()
        initJob?.cancel()
        initJob = null
        initScope.cancel()
        audioContext?.let { closeContext(it) }
        audioContext = null
        workletNode = null
        workletPort = null
        initState.value = AudioInitState()
    }

    // BaseSpeaker.currentPositionMs is final and returns the value last sampled here on the consume
    // coroutine; we derive it from AudioContext.currentTime (which advances at realtime and freezes
    // under suspend()), so position survives pause/seek without per-buffer tracking.
    override fun readSinkPositionMs(): Long {
        val ctx = audioContext ?: return 0L
        return clockPosition.positionMs(ctx.currentTime)
    }

    // ---- initialization ----

    private fun beginInit(ctx: AudioContext) {
        val current = initState.value
        val next = current.reduce(AudioInitEvent.Prepare)
        if (next.phase != AudioInitPhase.PREPARING || next == current) return
        initState.value = next
        // Resume inside this synchronous call (the user gesture) before the async module load.
        resumeContext(ctx)
        launchInitAttempt(ctx)
    }

    private fun launchInitAttempt(ctx: AudioContext) {
        initJob = initScope.launch {
            val completed = try {
                withTimeoutOrNull(INIT_TIMEOUT_MS) {
                    if (workletPort == null) {
                        ctx.audioWorklet.addModule(WORKLET_URL).await("AudioWorklet.addModule")
                        // Without a count, a node with nothing connected to its input has one output channel.
                        val node = AudioWorkletNode(ctx, "chipbox-audio", js("({ outputChannelCount: [2] })"))
                        node.connect(ctx.destination)
                        node.port.onmessage = ::onWorkletMessage
                        workletNode = node
                        workletPort = node.port
                    }
                    // Modern browsers start the context suspended until a user gesture has run.
                    if (ctx.state != "running") resumeContext(ctx)
                    ctx.awaitRunningOrClosed()
                    check(ctx.state != "closed") { "the AudioContext was closed" }
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                // addModule/node/resume rejections land here. Without this catch they escaped as an
                // unhandled SupervisorJob exception and left the state stuck in Preparing.
                onInitAttemptFailed(ctx, t.message ?: t::class.simpleName ?: t.toString())
                return@launch
            }
            if (completed == null) {
                onInitAttemptFailed(
                    ctx,
                    "timed out after ${INIT_TIMEOUT_MS / MILLIS_PER_SECOND} seconds",
                )
            } else {
                initState.value = initState.value.reduce(AudioInitEvent.Succeeded)
                hatchet.i("WebAudioSpeaker: worklet ready (rate=${ctx.sampleRate}).")
            }
        }
    }

    private fun onInitAttemptFailed(ctx: AudioContext, message: String) {
        var next = initState.value.reduce(AudioInitEvent.Failed(message))
        initState.value = next
        if (next.mayRetry) {
            hatchet.w("WebAudioSpeaker: init failed ($message); retrying once.")
            next = next.reduce(AudioInitEvent.Prepare)
            initState.value = next
            if (next.phase == AudioInitPhase.PREPARING) launchInitAttempt(ctx)
        } else if (next.isTerminalFailure) {
            hatchet.e("WebAudioSpeaker: init failed permanently: $message")
            // With the worklet loaded, all that was left to wait for is the browser resuming the context.
            val isBlocked = workletPort != null && ctx.state != "running" && ctx.state != "closed"
            if (isBlocked) emitNotRunning(ctx) else emitError("Audio output couldn't start: $message.")
        }
    }

    /**
     * Backstop for a preparation that never settles (e.g. the init coroutine was starved). Mark the
     * state terminal so [awaitSinkReady] returns and the consume loop exits; teardown resets it so
     * the next play can try again.
     */
    private fun failTerminal(message: String) {
        if (initState.value.isTerminalFailure) return
        initState.value = initState.value.copy(
            phase = AudioInitPhase.FAILED,
            attempts = maxOf(initState.value.attempts, AudioInitState.MAX_ATTEMPTS),
            message = message,
        )
        hatchet.e("WebAudioSpeaker: $message")
        emitError("Audio output couldn't start: $message.")
    }

    private fun onWorkletMessage(event: MessageEvent) {
        val data = event.data
        if (data != null && data.asDynamic().type == "consumed") {
            val frames = (data.asDynamic().frames as Number).toLong()
            consumedOutputFrames.value = frames
        }
    }

    private fun ensureContext(): AudioContext? {
        val existing = audioContext
        if (existing != null && existing.state != "closed") return existing
        if (existing != null) {
            // The page was in the back/forward cache and the context was closed by `pagehide`.
            // Its worklet took the queue with it, and mustn't report on the next one's.
            clockPosition.onClockReplaced(existing.currentTime)
            forgetQueue()
            // An attempt to start the old context may still be waiting, and its failure would count as the
            // new one's.
            initJob?.cancel()
            initJob = null
            workletPort?.onmessage = null
            audioContext = null
            workletNode = null
            workletPort = null
            pageHideInstalled = false
            initState.value = initState.value.reduce(AudioInitEvent.Reset)
        }
        return try {
            AudioContext().also { ctx ->
                audioContext = ctx
                installPageHide(ctx)
            }
        } catch (t: Throwable) {
            val message = "the AudioContext could not be created (${t.message ?: t})"
            failTerminal(message)
            null
        }
    }

    // ---- prewarm ----

    /**
     * Creates the context ahead of the first play, while the page is idle, but only once the
     * browser lets the page start audio: a context created before that starts suspended and Chrome
     * logs a console warning about it. Until then this waits for the first user activation. If
     * neither happens before the first play, [ensureContext] creates it in the gesture as before.
     */
    private fun schedulePrewarm() {
        if (mayStartAudio()) {
            whenIdle(::prewarm)
            return
        }
        val listener: (Event) -> Unit = {
            removeActivationListener()
            whenIdle(::prewarm)
        }
        activationListener = listener
        for (type in ACTIVATION_EVENTS) window.addEventListener(type, listener, ACTIVATION_LISTENER_CAPTURE)
    }

    private fun removeActivationListener() {
        val listener = activationListener ?: return
        activationListener = null
        for (type in ACTIVATION_EVENTS) window.removeEventListener(type, listener, ACTIVATION_LISTENER_CAPTURE)
    }

    private fun prewarm() {
        if (released || audioContext != null || !mayStartAudio()) return
        val ctx = try {
            AudioContext()
        } catch (t: Throwable) {
            // The first play creates it in its gesture, and reports a failure there.
            hatchet.w("WebAudioSpeaker: could not prewarm the AudioContext (${t.message ?: t}); creating it on play.")
            return
        }
        audioContext = ctx
        installPageHide(ctx)
        // Hold it until the first play: prepareForPlayback resumes it inside that gesture.
        if (ctx.state == "running") ctx.suspend().ignoreFailure("suspend", hatchet)
        hatchet.d("WebAudioSpeaker: AudioContext prewarmed (rate=${ctx.sampleRate}).")
    }

    /** Also when it reads "running": it does so too while a `suspend()` is under way, which this undoes. On one
     *  that does run it has no effect. */
    private fun resumeContext(ctx: AudioContext) {
        if (ctx.state != "closed") ctx.resume().ignoreFailure("resume", hatchet)
    }

    private fun installPageHide(ctx: AudioContext) {
        if (pageHideInstalled) return
        pageHideInstalled = true
        // Release the AudioContext + worklet when the page goes away. `pagehide` fires reliably on
        // tab close, navigation, and the bf-cache transition; `beforeunload` would block on user
        // prompts in some configurations. Without this, the AudioContext + worklet thread leaks
        // until garbage collection picks them up (often never, for a closing tab).
        window.addEventListener("pagehide", { _ -> closeContext(ctx) })
    }

    private fun closeContext(ctx: AudioContext) {
        ctx.close().ignoreFailure("close", hatchet)
    }

    private companion object {
        const val WORKLET_URL = "/wasm/chipbox-audio-worklet.js"

        /** Events that give the page user activation (the HTML spec's activation-triggering events). */
        val ACTIVATION_EVENTS = listOf("keydown", "mousedown", "pointerdown", "pointerup", "touchend")

        /** Capture phase, so a handler that stops propagation cannot hide the activation. */
        const val ACTIVATION_LISTENER_CAPTURE = true
        const val MILLIS_PER_SECOND = 1_000L

        /** One worklet init attempt (module fetch + node + resume). The retry gets its own budget; both
         *  fit in [OUTPUT_START_TIMEOUT_MS], the limit on the consume loop's wait. */
        const val INIT_TIMEOUT_MS = 4_000L

        /** How long a context may take to run again, and a full worklet queue may stay full, before the
         *  sink is considered stalled. A full queue must be given up on well below the director's stall
         *  guard, which would blame the track and skip it: the generator falls silent as soon as the
         *  speaker stops taking buffers, and only a wait for the context is reported to the director. */
        const val OUTPUT_WAIT_TIMEOUT_MS = STALL_TIMEOUT_MS - 2_000L

        // Target queue depth in OUTPUT (context-rate) frames — ~1 second at 48 kHz. Large enough
        // that the worklet has audio to play through significant main-thread stalls (e.g. Coil image
        // decode while scrolling a grid), small enough that the visual track-change lag stays
        // imperceptible (the consume loop's `awaitSinkCapacity` keeps `emitTrackChangeIfNeeded`
        // within this window of actual audio output).
        const val MAX_QUEUE_DEPTH_FRAMES = 48_000L
    }
}

/** Wait until it runs, or never will. Polls: a promise from `resume()` can be rejected although the context
 *  goes on running later, after an interruption. */
private suspend fun AudioContext.awaitRunningOrClosed() {
    while (state != "running" && state != "closed") delay(CONTEXT_POLL_MS)
}

private const val CONTEXT_POLL_MS = 20L

// Web Audio API — minimum surface. Kotlin/JS stdlib's bindings don't cover audioWorklet/suspend.

private external class AudioContext {
    val destination: AudioDestinationNode
    val audioWorklet: AudioWorklet

    /** "suspended", "running", "interrupted" or "closed". */
    val state: String
    val currentTime: Double
    val sampleRate: Double
    fun resume(): Promise<Unit>
    fun suspend(): Promise<Unit>
    fun close(): Promise<Unit>
}

private external class AudioDestinationNode

private external class AudioWorklet {
    fun addModule(moduleUrl: String): Promise<Unit>
}

private external class AudioWorkletNode(context: AudioContext, name: String, options: dynamic) {
    val port: MessagePort
    fun connect(destination: AudioDestinationNode)
    fun disconnect()
}

private suspend fun <T> Promise<T>.await(label: String): T = suspendCancellableCoroutine { cont ->
    val _ = then(
        { value ->
            cont.resume(value)
            undefined
        },
        { err ->
            cont.resumeWithException(RuntimeException("$label failed: $err"))
            undefined
        },
    )
}

/** Fire-and-forget promise whose rejection is logged instead of becoming an unhandled rejection. */
private fun Promise<*>.ignoreFailure(label: String, hatchet: Hatchet) {
    val _ = then(
        { undefined },
        { err ->
            hatchet.w("WebAudioSpeaker: $label was rejected: $err")
            undefined
        },
    )
}

/**
 * Whether the browser lets this page start audio now: Firefox answers through its autoplay policy
 * API; elsewhere, the page has had a user activation (sticky activation, which Chrome and Safari
 * accept for an AudioContext). Unknown means no, so nothing is created early.
 */
private fun mayStartAudio(): Boolean {
    val navigator = window.navigator.asDynamic()
    if (jsTypeOf(navigator.getAutoplayPolicy) == "function") {
        return navigator.getAutoplayPolicy("audiocontext") == "allowed"
    }
    val activation = navigator.userActivation
    return activation != null && activation.hasBeenActive == true
}

/** Runs [block] when the page is idle (or after a bounded wait); a timer where idle callbacks don't exist. */
private fun whenIdle(block: () -> Unit) {
    val target = window.asDynamic()
    if (jsTypeOf(target.requestIdleCallback) == "function") {
        val options: dynamic = js("({})")
        options.timeout = PREWARM_IDLE_TIMEOUT
        target.requestIdleCallback({ _: dynamic -> block() }, options)
    } else {
        setTimeoutOnEventLoop(0, block)
    }
}

/** How long an idle callback may wait before it runs anyway, in ms. */
private const val PREWARM_IDLE_TIMEOUT = 2_000
