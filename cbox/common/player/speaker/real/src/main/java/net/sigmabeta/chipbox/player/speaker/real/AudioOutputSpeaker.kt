package net.sigmabeta.chipbox.player.speaker.real

import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import net.sigmabeta.chipbox.player.resampler.Resampler
import net.sigmabeta.chipbox.player.resampler.ResamplerDebugInfo
import net.sigmabeta.chipbox.player.speaker.BaseSpeaker
import net.sigmabeta.sage.audio.output.AudioOutput
import net.sigmabeta.sage.audio.output.AudioOutputError
import net.sigmabeta.sage.audio.output.AudioRenderer
import net.sigmabeta.sage.audio.output.AudioStreamOptions
import net.sigmabeta.sage.logging.Hatchet

/** Builds the platform [AudioOutput] for one sample rate; the speaker owns its lifecycle. */
fun interface AudioOutputFactory {
    fun create(sampleRate: Int, options: AudioStreamOptions, renderer: AudioRenderer): AudioOutput
}

/**
 * A [BaseSpeaker] that plays through a SAGE [AudioOutput]: Oboe on Android ([RealSpeaker]), a
 * `SourceDataLine` on the desktop ([SourceDataLineSpeaker]).
 *
 * ### Push to pull
 * [BaseSpeaker]'s consume loop pushes one processed buffer at a time; a SAGE output pulls frames
 * from an [AudioRenderer] on its own thread. A [PcmRing] joins them: [onAudioReceived] copies the
 * buffer into the ring and waits for room while it is full, the same backpressure a blocking
 * `AudioTrack.write` or `SourceDataLine.write` gave, and the renderer drains it. The ring holds
 * interleaved stereo frames and the output is opened with [AudioStreamOptions.STEREO] channels, so
 * left and right stay where they were. If the ring stops draining for [writeStallTimeoutNanos]
 * (a device that went away and could not be reopened) the rest of the buffer is dropped rather than
 * wedging the consume loop. Until the output takes audio again, it is then not waited for: each buffer
 * gets only the time it lasts, so that the loop neither stalls nor races through the track, and
 * [hasAudioToPlay] is false. If it recovers, the audio due meanwhile has been skipped. If it still takes
 * nothing after another [writeStallTimeoutNanos], it has failed (see Errors), rather than swallow the
 * whole queue in silence. Time spent paused doesn't count.
 *
 * ### Sample rates
 * The [resampler] is fixed for the speaker's lifetime, resolved from the user's setting when the
 * graph builds it. A non-null [resampler] is in-app resampling: the output opens at the device rate
 * ([outputSampleRateHz]) and each buffer is converted to it. A null [resampler] is OS mode: the
 * output opens at the track's native rate and the platform resamples. An output's rate is fixed
 * when it is built, so in OS mode the speaker builds a new one whenever the input rate changes, once
 * the old one has played what it holds ([mustPlayOutBefore]). In-app resampling keeps the output.
 *
 * ### Starting
 * An output asks for a lot of audio at once when it starts, and until it has it all, it holds up the speaker, which
 * can't add any. So the buffers that wait are queued first, as many as [OutputFill] says that it takes, and only
 * then is the output told to play ([letPlay]). For that the ring may hold more than its [ringCapacityFrames]. An output
 * with large bursts takes most of it at once. One with small bursts leaves most of it as long as they aren't known: at
 * the first start, and the first after a stop or a disconnect. The ring is back to its usual size once that has
 * played. If too few buffers wait, more are
 * given a short time to come. [hasSinkStarted] keeps the consume loop from reporting that it plays before that.
 *
 * ### Transport
 * Pause and resume map to [AudioOutput.pause] / [AudioOutput.resume], which keep the queued audio. An output
 * plays on for a moment before a pause takes effect, and asks for that much again as soon as it is resumed. So
 * a resume waits likewise for the buffers that are there to be queued, but not for any other: without them the
 * output still has audio of its own to go on with. One that was flushed in the pause has none, and is resumed as
 * it is started.
 * An output whose device disconnects in a pause stays closed until then, and is reopened instead of resumed: a
 * stream that is opened plays at once. Nothing is started, reopened or resumed empty: a skip in a pause starts the
 * consume loop for a moment.
 * A seek ([flushSink]) empties the ring, flushes the output and resets the resampler. [teardown]
 * stops the output and drops what is queued, as the old sinks did.
 *
 * ### Playing out
 * An output has no way to say that it has played everything, so [hasAudioToPlay] works it out: the ring
 * is empty, and the output has since played as many frames as it renders ahead ([OutputLead]).
 *
 * ### Position
 * [readSinkPositionMs] snapshots `(framesPlayed, audio.frameIndex)` on every received buffer and
 * adds the frames the output has played since, so the position follows seeks and track changes.
 * `framesPlayed` is in output frames and the reference in input frames, so both are converted to
 * time; the result is right whether or not the speaker resamples. It stops at the end of that buffer,
 * since `framesPlayed` also counts the silence an output plays when there is nothing more.
 *
 * ### Silence
 * SAGE counts, and warns about, the frames a render returns too few. That is right when a buffer comes
 * late, but the ring is also empty after the end, while the speaker reports that it has run dry, and while
 * a seek moves the producer. [OutputSilence] keeps those out of the count, samples it as buffers arrive,
 * and logs it when it grows and when the output closes.
 *
 * ### Errors
 * A device disconnect reopens the output on the current device (an `AudioTrack` re-routed by
 * itself; Oboe needs a restart). An output that asks for more at once than the ring holds is reopened as it is
 * started, with that much queued first, or what has come within the short wait; any other at once. In a pause
 * that waits until playback goes on, so that a device that can't be opened is reported only then. Any
 * other failure, or a reopen that fails, emits a
 * [net.sigmabeta.chipbox.player.speaker.SpeakerEvent.Error] and the next buffer builds a fresh
 * output. So does an output that hangs without saying so (see Push to pull). An output that cannot
 * start emits "Audio output unavailable" and is retried on the next buffer.
 *
 * Threading: everything but the error listener runs on the consume coroutine (or, for [teardown]
 * and [flushSink], after it was cancel-joined). The listener runs on the output's render thread and
 * only touches the output under [outputLock]. It leaves the output to the consume side in a pause, and
 * when more has to be queued before it reopens.
 */
open class AudioOutputSpeaker(
    bufferManager: ConsumerBufferManager,
    hatchet: Hatchet,
    private val resampler: Resampler?,
    private val outputSampleRateHz: Int,
    private val outputOptions: AudioStreamOptions,
    private val outputFactory: AudioOutputFactory,
    dispatcher: CoroutineDispatcher,
    private val ringCapacityFrames: Int = DEFAULT_RING_CAPACITY_FRAMES,
    maxStartFillFrames: Int = 0,
    private val writeStallTimeoutNanos: Long = DEFAULT_WRITE_STALL_TIMEOUT_NANOS,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) : BaseSpeaker(bufferManager, hatchet, dispatcher, timeSource) {

    init {
        require(outputOptions.channelCount == AudioStreamOptions.STEREO) {
            "The speaker plays interleaved stereo; the output must be STEREO, was ${outputOptions.channelCount}."
        }
    }

    private val fill = OutputFill(ringCapacityFrames, maxStartFillFrames, timeSource)

    private val ring = PcmRing(fill.capacityFrames, AudioStreamOptions.STEREO)

    private val lead = OutputLead()

    private val silence = OutputSilence(hatchet, timeSource, ::updateSilenceDebug)

    private val renderer = AudioRenderer { buffer, frames ->
        // Counted before the read, which wakes the writer, so that it measures these frames too.
        lead.onRender(frames)
        silence.render(ring, buffer, frames)
    }

    /**
     * Guards swapping [output], and pausing it, against the error listener's reopen. Only the listener holds
     * it across a call to the output: from another thread, that call may wait for the listener's own.
     */
    private val outputLock = Any()

    // Written on the consume coroutine (and teardown), read by the error listener on the render
    // thread; @Volatile so neither sees a stale reference.
    @Volatile
    private var output: AudioOutput? = null

    // Set by the error listener when the output failed for good; the consume coroutine then stops
    // writing to it and builds a fresh one on the next buffer.
    @Volatile
    private var outputFailed = false

    // Under outputLock: the output is paused, or about to be, and wasn't told to go on.
    private var isOutputPaused = false

    // The device disconnected, and the consume side is to reopen the output: once playback goes on if it is
    // paused, or else once enough audio is queued. Written under outputLock.
    @Volatile
    private var isReopenDue = false

    // Consume coroutine only from here down.
    private var outputStarted = false

    // Playback goes on, but the output wasn't told yet. A pause before it is takes this back.
    private var isResumeDue = false

    // The output was flushed in this pause, or in the last one if the resume is still due.
    private var wasFlushed = false

    // Native rate of the audio flowing in (the cache/emulator rate). Drives when to rebuild.
    private var currentInputRate: Int = 0

    // The output's open rate: the device rate when resampling, the native rate in OS mode.
    private var currentOutputRate: Int = 0

    private var resampleBuffer: ShortArray = ShortArray(0)

    private var lastLoggedTrackId: Long? = null

    private var referenceFramesPlayed: Long = 0L
    private var referenceTrackFrame: Long = 0L
    private var referenceFrames: Int = 0

    // Whether anything was queued since the output was last known to have nothing left to play.
    private var mayHoldAudio = false

    // The frames the output had rendered when a write gave up on it; null while it isn't given up on.
    private var gaveUpAt: Long? = null
    private var gaveUpNanos = 0L

    // What the output had played and rendered when a wait for it last saw either move, and when that was;
    // null while there is no such wait.
    private var lastProgress = 0L
    private var lastProgressMark: TimeMark? = null

    // What the output had played when the ring was first seen empty; null while it isn't.
    private var ringEmptyAt: Long? = null

    override fun onAudioReceived(audio: AudioBuffer) {
        if (output == null || outputFailed || outputRateFor(audio.sampleRate) != currentOutputRate) {
            openOutput(audio.sampleRate)
        } else if (audio.sampleRate != currentInputRate) {
            useInputRate(audio.sampleRate)
        }
        val activeOutput = output ?: return
        if (!isReadyForAudio()) return

        if (audio.trackId != lastLoggedTrackId) {
            hatchet.i(
                "onAudioReceived: first buffer for track ${audio.trackId} " +
                    "(prev=$lastLoggedTrackId, frameIndex=${audio.frameIndex}, rate=${audio.sampleRate}).",
            )
            lastLoggedTrackId = audio.trackId
        }

        silence.sample(activeOutput)
        referenceFramesPlayed = lead.measure(activeOutput)
        referenceTrackFrame = audio.frameIndex
        referenceFrames = audio.data.size / SHORTS_PER_FRAME
        mayHoldAudio = true
        ringEmptyAt = null
        lastProgressMark = null

        val converter = resampler
        if (converter == null || !isResampling()) {
            write(activeOutput, audio.data, audio.data.size / SHORTS_PER_FRAME)
        } else {
            val inputFrames = audio.data.size / SHORTS_PER_FRAME
            val neededShorts =
                converter.maxOutputFrames(inputFrames, currentInputRate, currentOutputRate) * SHORTS_PER_FRAME
            if (resampleBuffer.size < neededShorts) resampleBuffer = ShortArray(neededShorts)
            val outputFrames =
                converter.process(audio.data, inputFrames, currentInputRate, currentOutputRate, resampleBuffer)
            write(activeOutput, resampleBuffer, outputFrames)
        }
    }

    /** False, after reporting it, when the output has failed. */
    private fun isReadyForAudio(): Boolean {
        if (hasHung()) {
            outputFailed = true
            hatchet.e("Audio output hung; giving up on it.")
            emitError("Audio output failed: it stopped playing")
        }
        return !outputFailed
    }

    /** True when an in-app resampler is engaged — a kernel is set and the rates actually differ. */
    private fun isResampling(): Boolean = resampler != null && currentInputRate != currentOutputRate

    /** Build (not yet start) an output for [inputRate], replacing the current one. */
    private fun openOutput(inputRate: Int) {
        // One that failed may have done so with its device.
        if (outputFailed) teardown() else closeOutput()
        val outputRate = outputRateFor(inputRate)
        currentOutputRate = outputRate
        lead.restart(framesPlayed = 0L)

        val created = outputFactory.create(outputRate, outputOptions, renderer)
        created.setErrorListener { error -> onOutputError(created, error) }
        outputFailed = false
        outputStarted = false
        wasFlushed = false
        synchronized(outputLock) {
            output = created
            isOutputPaused = false
            isReopenDue = false
        }
        useInputRate(inputRate)
    }

    /** OS mode (null resampler) keeps the native rate and lets the platform resample; otherwise the
     *  output is open at the device rate and the speaker resamples in-app to it. */
    private fun outputRateFor(inputRate: Int): Int = if (resampler == null) inputRate else outputSampleRateHz

    /** Take audio at [inputRate] from here on, in the output that is open. */
    private fun useInputRate(inputRate: Int) {
        currentInputRate = inputRate
        // A new rate is a discontinuity: never carry resampler phase across it.
        resampler?.reset()

        hatchet.i(
            "Audio output setup: input $inputRate Hz -> output $currentOutputRate Hz " +
                "(resampling=${isResampling()}).",
        )
        updateResamplerDebug(
            ResamplerDebugInfo(
                mode = resampler?.let { it::class.simpleName } ?: "OS",
                active = isResampling(),
                inputRateHz = inputRate,
                outputRateHz = currentOutputRate,
            ),
        )
    }

    /**
     * Queue [frames] interleaved frames of [samples], waiting for room as the output drains. An output that
     * is yet to play is told to before the first wait, since only the output makes room, or once there is as much
     * as it will ask for.
     */
    private fun write(activeOutput: AudioOutput, samples: ShortArray, frames: Int) {
        var written = 0
        var lastProgressNanos = System.nanoTime()
        val timeoutNanos = if (isGivenUpOn()) {
            minOf(frames * NANOS_PER_SECOND / currentOutputRate, writeStallTimeoutNanos)
        } else {
            writeStallTimeoutNanos
        }
        var keepWriting = true
        while (keepWriting) {
            val isDue = isPlayDue()
            val fillFrames = if (isDue) framesToFill() else 0
            val copied = ring.offer(samples, written, frames - written, maxOf(fillFrames, ringCapacityFrames))
            written += copied
            if (copied > 0) {
                silence.audioQueued()
                lastProgressNanos = System.nanoTime()
            }
            val mustPlay = isDue && (written < frames || ring.bufferedFrames >= fillFrames)
            val isPlaying = !mustPlay || letPlay(activeOutput)
            // Opening a stream can take long, and says nothing about whether the output drains.
            if (mustPlay) lastProgressNanos = System.nanoTime()
            keepWriting = isPlaying &&
                written < frames &&
                canKeepWaiting(activeOutput, frames - written, lastProgressNanos + timeoutNanos)
            if (keepWriting) ring.awaitSpace(WAIT_SLICE_NANOS, ringCapacityFrames)
        }
    }

    /** Whether the output is yet to be told that it can play. */
    private fun isPlayDue(): Boolean = !outputStarted || isResumeDue || mustReopen()

    /** Whether the output closed while playback goes on. In a pause that waits for the resume. */
    private fun mustReopen(): Boolean = isReopenDue && !isOutputPaused

    /** How much to queue before the output is told to play. */
    private fun framesToFill(): Int = when {
        !outputStarted -> fill.framesToStart(currentOutputRate)
        wasFlushed || isReopenDue -> fill.framesToRefill(currentOutputRate)
        else -> fill.framesToResume(currentOutputRate)
    }

    /** Tell [activeOutput] to play, if it wasn't yet. False when it can't start, after reporting why. */
    private fun letPlay(activeOutput: AudioOutput): Boolean {
        fill.endWait()
        resumeOrReopenIfDue()
        return startIfNeeded(activeOutput)
    }

    /** Let the output play what there is, as nothing more comes for now. One that is empty is left alone while
     *  there is nothing queued for it either: it would play silence first. */
    private fun letPlayRest() {
        val activeOutput = output ?: return
        val hasAudio = ring.bufferedFrames > 0 || !isOutputEmpty()
        if (isPlayDue() && hasAudio) letPlay(activeOutput)
    }

    /** Whether the output holds nothing from before it is to play. */
    private fun isOutputEmpty(): Boolean = !outputStarted || wasFlushed || isReopenDue

    /** Whether an empty output has some audio queued, but may get more before it is told to play. */
    private fun isCollecting(): Boolean =
        output != null && isPlayDue() && isOutputEmpty() && ring.bufferedFrames > 0 && !fill.hasWaited()

    /**
     * Whether a write still waiting for room should keep waiting; false, after logging how many
     * frames it drops, when the output went away, stopped draining, or the thread was interrupted.
     */
    private fun canKeepWaiting(activeOutput: AudioOutput, remainingFrames: Int, deadlineNanos: Long): Boolean {
        val hasStalled = System.nanoTime() - deadlineNanos > 0
        val reason = when {
            activeOutput !== output || outputFailed -> "the output went away"
            hasStalled -> "the output stopped draining"
            Thread.currentThread().isInterrupted -> "the thread was interrupted"
            else -> null
        }
        reason?.let { hatchet.w("Dropping $remainingFrames frames mid-write: $it.") }
        if (hasStalled) giveUp()
        return reason == null
    }

    /** Stop waiting for the output until it takes audio again. */
    private fun giveUp() {
        if (isGivenUpOn()) return
        gaveUpAt = lead.renderedFrames
        gaveUpNanos = System.nanoTime()
    }

    /** Whether the output was given up on, and has taken no audio since. */
    private fun isGivenUpOn(): Boolean {
        if (gaveUpAt != lead.renderedFrames) gaveUpAt = null
        return gaveUpAt != null
    }

    /** Whether it has been given up on for so long that it won't recover. */
    private fun hasHung(): Boolean = isGivenUpOn() && System.nanoTime() - gaveUpNanos >= writeStallTimeoutNanos

    /** Start [activeOutput] if it hasn't been; false when it can't, after reporting why. */
    private fun startIfNeeded(activeOutput: AudioOutput): Boolean {
        if (outputStarted) return true
        return try {
            activeOutput.start()
            outputStarted = true
            val facts = activeOutput.streamFacts
            silence.opened(facts)
            fill.opened(activeOutput)
            hatchet.i("Audio output started at ${activeOutput.sampleRate} Hz: $facts.")
            true
        } catch (ex: IllegalStateException) {
            reportUnavailable(activeOutput, ex)
            teardown()
            false
        }
    }

    private fun reportUnavailable(unavailable: AudioOutput, ex: Throwable) {
        val reason = ex.cause?.message ?: ex.message
        hatchet.e("Audio output unavailable at ${unavailable.sampleRate} Hz: $reason")
        emitError("Audio output unavailable: $reason")
    }

    /** The output's render thread: reopen after a disconnect, or leave that to the consume side; otherwise report
     *  and mark it failed. */
    private fun onOutputError(failed: AudioOutput, error: AudioOutputError) {
        val recovery = synchronized(outputLock) {
            if (failed !== output) return
            if (error.kind == AudioOutputError.Kind.Disconnected) fill.forgetBurst()
            when {
                error.kind != AudioOutputError.Kind.Disconnected -> null
                isOutputPaused -> "the output reopens once playback goes on".also { isReopenDue = true }
                fill.needsMoreThanRing -> "the output reopens once enough is queued".also { isReopenDue = true }
                runCatching { reopen(failed) }.isSuccess -> "reopened the output on the current device"
                else -> null
            }
        }
        if (recovery != null) {
            hatchet.w("Audio device disconnected; $recovery.")
        } else {
            outputFailed = true
            hatchet.e("Audio output failed: $error")
            emitError("Audio output failed: ${error.message}")
        }
    }

    private fun reopen(failed: AudioOutput) {
        // The counts are gone once it is stopped, whether or not it starts again.
        silence.closed(failed.streamFacts)
        failed.stop()
        lead.restart(failed.framesPlayed)
        silence.interrupted()
        failed.start()
        silence.reopened(failed.streamFacts)
        fill.opened(failed)
    }

    override fun readSinkPositionMs(): Long {
        val activeOutput = output
        val inRate = currentInputRate
        val outRate = activeOutput?.sampleRate ?: 0
        if (activeOutput == null || inRate <= 0 || outRate <= 0) return 0L
        // referenceTrackFrame is in input (track-native) frames; framesPlayed advances in output
        // frames. Convert both to time so the position is right whether or not we're resampling.
        val elapsedOutFrames = (activeOutput.framesPlayed - referenceFramesPlayed).coerceAtLeast(0L)
        val position = referenceTrackFrame * MILLIS_PER_SECOND / inRate + elapsedOutFrames * MILLIS_PER_SECOND / outRate
        return minOf(position, (referenceTrackFrame + referenceFrames) * MILLIS_PER_SECOND / inRate)
    }

    override fun hasAudioToPlay(): Boolean {
        // Only asked while there is nothing the speaker could queue.
        silence.expect()
        val isCollecting = isCollecting()
        if (!isCollecting) letPlayRest()
        // Nothing is queued to reopen the output for, and what the closed stream held is lost. With audio queued, the
        // device disconnected only just now, or again: the next call collects, and reopens the output for the rest.
        if (!isCollecting && isReopenDue && ring.bufferedFrames == 0) mayHoldAudio = false
        return isCollecting || isPlayingOut()
    }

    private fun isPlayingOut(): Boolean {
        val activeOutput = output?.takeIf { outputStarted && !outputFailed }
        if (activeOutput == null || !mayHoldAudio || isGivenUpOn()) return false
        // Before the clock is read, so that what the output holds is counted from no earlier than this.
        val isRingEmpty = ring.bufferedFrames == 0
        val played = lead.measure(activeOutput)
        if (isStandingStill(played)) {
            hatchet.w("The audio output stands still; not waiting for it to play out.")
            giveUp()
        } else if (isRingEmpty) {
            val emptyAt = ringEmptyAt ?: played.also { ringEmptyAt = it }
            mayHoldAudio = played - emptyAt < lead.frames
        }
        return mayHoldAudio && !isGivenUpOn()
    }

    /** Whether the output, which has [played] frames, has neither played nor rendered any for a while. */
    private fun isStandingStill(played: Long): Boolean {
        // Neither ever goes down, so their sum changes when either does.
        val progress = played + lead.renderedFrames
        val mark = lastProgressMark
        if (mark == null || progress != lastProgress) {
            lastProgress = progress
            lastProgressMark = timeSource.markNow()
            return false
        }
        return mark.elapsedNow() >= STANDSTILL_TIMEOUT
    }

    override fun mustPlayOutBefore(sampleRate: Int): Boolean {
        val mustReopen = outputRateFor(sampleRate) != currentOutputRate
        // Not worth waiting for more: what comes next is for the next output.
        if (mustReopen) letPlayRest()
        return mustReopen && hasAudioToPlay()
    }

    /** Also false while a resume or a reopening is due, which may have to collect audio or fail. */
    override fun hasSinkStarted(): Boolean = !isPlayDue() && !outputFailed

    override fun onPaused() {
        isResumeDue = false
        fill.endWait()
        // Waits for a reopening under way, so that the pause reaches the new stream. A disconnect after this
        // leaves the output closed.
        synchronized(outputLock) { isOutputPaused = true }
        output?.let {
            it.pause()
            silence.sample(it, isForced = true)
        }
        // It is meant to stand still now, and gets its full time again once resumed.
        gaveUpAt = null
        lastProgressMark = null
    }

    override fun onResumed() {
        isResumeDue = synchronized(outputLock) { isOutputPaused }
    }

    /** So that what the device holds is heard while the producer moves, and not after it: no flush reaches that.
     *  What is only queued for an empty output is about to be dropped. */
    override fun onSeeking() {
        if (!isOutputEmpty()) letPlayRest()
    }

    /** The rest may be discarded for as long as the producer sends more, with the end of the track still to play. */
    override fun onDiscardedAfterLastTrack() = letPlayRest()

    /** Resume the output if playback goes on and it wasn't yet, or reopen it if its device disconnected. */
    private fun resumeOrReopenIfDue() {
        if (!isResumeDue && !mustReopen()) return
        isResumeDue = false
        wasFlushed = false
        val mustReopen = synchronized(outputLock) {
            isOutputPaused = false
            isReopenDue.also { isReopenDue = false }
        }
        output?.let { if (mustReopen) reopenFromConsumeSide(it) else it.resume() }
    }

    /** Without [outputLock]: the listener is done with the stream that closed, and may need it for the new one. */
    private fun reopenFromConsumeSide(closed: AudioOutput) {
        runCatching { reopen(closed) }
            .onSuccess { hatchet.i("Reopened the audio output on the current device.") }
            .onFailure { ex ->
                outputFailed = true
                reportUnavailable(closed, ex)
            }
    }

    override fun onConsumeLoopEnded() {
        silence.expect()
        silence.interrupted()
    }

    override fun onRanDry() = silence.ranDry()

    override fun flushSink() {
        val activeOutput = output ?: return
        hatchet.d("flushSink: clearing the queue and flushing the output.")
        ring.clear()
        mayHoldAudio = false
        silence.ranDry()
        lead.flush(activeOutput)
        fill.endWait()
        // One that plays fills up again at once, with silence.
        wasFlushed = synchronized(outputLock) { isOutputPaused }
        // Drop the resampler's phase + history so post-seek frames don't interpolate across the gap.
        resampler?.reset()
    }

    override fun teardown() {
        closeOutput()
        // The device can change unnoticed while no stream is open.
        fill.forgetBurst()
    }

    private fun closeOutput() {
        val current = synchronized(outputLock) {
            val previous = output
            output = null
            isOutputPaused = false
            isReopenDue = false
            previous
        } ?: return
        outputStarted = false
        isResumeDue = false
        fill.endWait()
        mayHoldAudio = false
        gaveUpAt = null
        referenceFramesPlayed = 0L
        referenceTrackFrame = 0L
        referenceFrames = 0
        updateResamplerDebug(null)

        hatchet.i("Tearing down the audio output.")
        current.setErrorListener(null)
        silence.closed(current.streamFacts)
        silence.ranDry()
        current.stop()
        ring.clear()
    }

    companion object {
        /** About 46 ms at 44.1 kHz: room to cover the consume loop's turnaround between buffers. */
        const val DEFAULT_RING_CAPACITY_FRAMES = 2_048

        /** How long a write waits for the output to drain before dropping the rest of a buffer, and how
         *  much longer the output then has to recover before it counts as failed. A device that is only
         *  being switched is back within the 4 s that makes, and little of the music is lost. */
        const val DEFAULT_WRITE_STALL_TIMEOUT_NANOS = 2_000_000_000L

        /**
         * How long an output that is playing out may stand still. The largest bursts, 4,096 frames, taken two
         * at a time are 1.02 s apart at 8 kHz. With the up to 2 s that stopping the output can take, a change of
         * rate stays well under the 5 s after which the director blames the track.
         */
        private val STANDSTILL_TIMEOUT = 1_200.milliseconds

        private const val WAIT_SLICE_NANOS = 5_000_000L
        private const val MILLIS_PER_SECOND = 1_000L
        private const val NANOS_PER_SECOND = 1_000_000_000L
    }
}
