package net.sigmabeta.chipbox.player.speaker

import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.common.OUTPUT_START_TIMEOUT_MS
import net.sigmabeta.chipbox.player.common.VolumeProcessor
import net.sigmabeta.chipbox.player.resampler.ResamplerDebugInfo
import net.sigmabeta.chipbox.player.common.framesToMillis
import net.sigmabeta.sage.logging.Hatchet

/**
 * Production base class for [Speaker]. Owns the consume loop, the [VolumeProcessor] applied to
 * every buffer, the normalisation gain bookkeeping, and the buffer recycling. Subclasses only
 * implement [onAudioReceived] (where to write each buffer) and [teardown] (release the sink);
 * sinks include SAGE's Oboe output on Android
 * ([net.sigmabeta.chipbox.player.speaker.real.RealSpeaker]), a WAV file
 * ([net.sigmabeta.chipbox.player.speaker.file.FileSpeaker]), or stdout
 * ([net.sigmabeta.chipbox.player.speaker.text.TextSpeaker]).
 *
 * The interface itself is in [Speaker] — tests can implement that directly to avoid dragging a
 * [ConsumerBufferManager] into their fixtures.
 *
 * ### Threading
 * The consume loop runs as a single coroutine on [dispatcher]. The loop never terminates on its
 * own; it's stopped via [stop], which cancels the coroutine and tears down the sink.
 *
 * ### Buffer recycling
 * Each consumed [AudioBuffer]'s `data` array is returned to the buffer manager via
 * [ConsumerBufferManager.recycleShortArray] so the producer can reuse it. Subclasses must
 * finish reading from `audio.data` before [onAudioReceived] returns — the array becomes
 * available to the producer immediately afterward.
 */
abstract class BaseSpeaker(
        private val bufferManager: ConsumerBufferManager,
        protected val hatchet: Hatchet,
        dispatcher: CoroutineDispatcher,
        private val timeSource: TimeSource = TimeSource.Monotonic,
) : Speaker {
    private val speakerScope = CoroutineScope(SupervisorJob() + dispatcher)

    override fun release() {
        speakerScope.cancel()
    }

    private var ongoingPlaybackJob: Job? = null

    /**
     * Volume adjustments applied to every consumed buffer: the end-of-track fade-out plus any
     * persistent modifications (OS ducking, master volume, …). Shared for this speaker's
     * lifetime; mutated from the director/audio-focus side via the pass-through methods below.
     */
    private val volumeProcessor = VolumeProcessor(hatchet)

    /** Duck output to 50% while [ducked] (transient OS audio-focus loss), restoring it after. */
    override fun setDucked(ducked: Boolean) = volumeProcessor.setDucked(ducked)

    /** Set an arbitrary master output volume ([scale] = 1.0 unchanged, 1.5 = +50%, 0.0 silent).
     *  Independent of the fade-out and of ducking. */
    override fun setVolume(scale: Double) = volumeProcessor.setMasterVolume(scale)

    /** Enable/disable loudness normalization for subsequently-applied buffers. */
    override fun setNormalizationEnabled(enabled: Boolean) =
        volumeProcessor.setNormalizationEnabled(enabled)

    /** Enable/disable the start-of-track fade-in. Takes effect at the next track start. */
    override fun setFadeInEnabled(enabled: Boolean) =
        volumeProcessor.setFadeInEnabled(enabled)

    /** Register an arbitrary, independently-keyed volume modification. No UI yet — API only. */
    override fun setVolumeModification(key: String, scale: Double) =
        volumeProcessor.setModification(key, scale)

    /** Remove a previously registered [setVolumeModification]. */
    override fun clearVolumeModification(key: String) = volumeProcessor.clearModification(key)

    /**
     * Track id of the most recently consumed [AudioBuffer]. Hoisted out of the playback loop so
     * it survives [seek]'s cancel-and-restart cycle — without this the post-seek loop would
     * treat the first buffer as an initial track and suppress its [SpeakerEvent.TrackChange],
     * causing the now-playing UI to miss skip-forward/back updates. Reset only on full teardown.
     */
    private var playingTrackId: Long? = null

    /**
     * Whether a [seek] came before the track of a [switchTo] was reached, or before anything was played,
     * so that the first track played is still to be announced. That needn't be the one the seek was in: a
     * seek past its end goes on with the next.
     */
    private var isAnnouncementOwed = false

    /**
     * Set by [switchTo] for the duration of a forced track change (skip / error-skip / a
     * resumed session jumping tracks). While non-null the consume loop discards — and recycles —
     * every dequeued buffer whose `trackId` doesn't match, until the target track's first buffer
     * arrives. That's what makes a skip robust against a stale buffer from the *outgoing* track
     * leaking past the director's drain: the speaker never writes an old-track buffer to a sink
     * that's mid-rate-swap, which is what used to wedge `SourceDataLine.write()` and strand the
     * director waiting for audio that never came. Cleared the instant the target is reached. Only touched on the
     * consume coroutine and in [switchTo] (which has cancel-joined that coroutine first), so a
     * plain var is safe.
     */
    private var pendingTargetTrackId: Long? = null

    /** Nothing was played since the last [switchTo] or [seek]. Touched like [pendingTargetTrackId]. */
    private var isFirstAfterDrain = false

    /**
     * A buffer already taken from the queue that waits for the sink to play out what comes before it
     * ([playOutBefore]). Kept here so that a pause meanwhile doesn't lose it: the loop goes on with it.
     * Touched like [pendingTargetTrackId].
     */
    private var heldBuffer: AudioBuffer? = null

    /** The last buffer the sink took, to be reported once it plays. The position is still missing. Touched like
     *  [pendingTargetTrackId]. */
    private var unreportedPlaying: SpeakerEvent.Playing? = null

    /**
     * Set by [playOutTrack]: the track after which nothing more is played. Written on the director's side
     * and read on the consume coroutine, hence `@Volatile`. Cleared only with that coroutine cancel-joined.
     */
    @Volatile
    private var lastTrackId: Long? = null

    /** The consume loop has reached the end of [lastTrackId], or was told so by [discardRest]. Both only ever
     *  set it; it is cleared along with [lastTrackId]. */
    @Volatile
    private var isPlayedOut = false

    /**
     * (LUFS, dBTP) pair the [volumeProcessor]'s normalization is currently configured for. The
     * generator stamps live BS.1770 figures on every buffer — for a render-ahead source they
     * climb over the first 400 ms then settle — so the gain is re-derived whenever either
     * changes. `NaN` LUFS is the "nothing applied yet" sentinel (a real LUFS is always finite
     * and `<= 0`); reset on full teardown.
     */
    private var appliedNormalizationLufs: Double = Double.NaN
    private var appliedNormalizationTruePeakDbtp: Double = Double.NaN

    private val eventSink = MutableSharedFlow<SpeakerEvent>(
        replay = 0,
        onBufferOverflow = BufferOverflow.SUSPEND,
        extraBufferCapacity = 10
    )

    override fun events(): SharedFlow<SpeakerEvent> = eventSink.asSharedFlow()

    private val debugInfoMutable = MutableStateFlow(SpeakerDebugInfo())

    /** Observational diagnostics for the debug PlaybackStatus screen. */
    override fun debugInfo(): StateFlow<SpeakerDebugInfo> = debugInfoMutable.asStateFlow()

    private fun updateDebug(block: (SpeakerDebugInfo) -> SpeakerDebugInfo) {
        // The output's render thread publishes too, when it reports an error or reopens the output.
        debugInfoMutable.update(block)
    }

    /**
     * Publish the platform sink's in-app resampler state for the debug PlaybackStatus screen.
     * The resampler lives in the platform subclass (Android/desktop `AudioOutputSpeaker`, web `AudioWorklet`), so
     * those sinks call this when they (re)build it on a rate/mode change and pass null on teardown.
     * Sinks that never resample leave it untouched (it stays null).
     */
    protected fun updateResamplerDebug(info: ResamplerDebugInfo?) {
        updateDebug { it.copy(resampler = info) }
    }

    /** Publish what the sink's audio output counted, for the debug PlaybackStatus screen. */
    protected fun updateSilenceDebug(info: OutputSilenceInfo) {
        updateDebug { it.copy(outputSilence = info) }
    }

    /**
     * Last play-head position sampled on the consume coroutine, in ms within the current track.
     * Published by [refreshPositionMs] so [currentPositionMs] — which the director calls from its
     * own coroutine — never reaches into the sink off-thread. The live read ([readSinkPositionMs])
     * only ever runs on the consume coroutine, which also owns sink open/teardown, so it can touch
     * the sink without synchronisation. `@Volatile` for cross-thread visibility; reset on [stop].
     */
    @Volatile
    private var lastKnownPositionMs: Long = 0L

    /**
     * Milliseconds played within the currently-loaded track. Returns the position last sampled on
     * the consume coroutine; safe to call from any thread and never touches the sink. Returns 0
     * for sinks that don't track a play head (e.g. test/file sinks).
     */
    final override fun currentPositionMs(): Long = lastKnownPositionMs

    /**
     * Read the sink's live play-head position, in ms within the current track. Called ONLY on the
     * consume coroutine (which also owns the sink's lifecycle), so subclasses may touch the sink
     * directly without synchronisation. Default 0 for sinks with no play head (test/file sinks).
     */
    protected open fun readSinkPositionMs(): Long = 0L

    /** Sample the live sink position on the consume coroutine and publish it for [currentPositionMs]. */
    private fun refreshPositionMs(): Long {
        val position = readSinkPositionMs()
        lastKnownPositionMs = position
        return position
    }

    override fun play() {
        startPlayback()
    }

    override suspend fun pause() {
        ongoingPlaybackJob?.cancelAndJoin()
        ongoingPlaybackJob = null

        onPaused()
    }

    override suspend fun stop() {
        ongoingPlaybackJob?.cancelAndJoin()
        ongoingPlaybackJob = null
        playingTrackId = null
        isAnnouncementOwed = false
        pendingTargetTrackId = null
        forgetLastTrack()
        appliedNormalizationLufs = Double.NaN
        appliedNormalizationTruePeakDbtp = Double.NaN
        lastKnownPositionMs = 0L
        unreportedPlaying = null
        discardHeldBuffer()

        teardown()
    }

    protected open fun onPaused() = Unit

    protected open fun onResumed() = Unit

    /** The consume loop has ended, on its coroutine: for a pause, a stop, a skip or a seek. The sink gets no
     *  more audio until [onResumed], which can take as long as the producer needs to seek. */
    protected open fun onConsumeLoopEnded() = Unit

    /** The consume loop has ended for a skip or a seek, and the producer is about to move, which can take long.
     *  [flushSink] follows once it has. Also called in a pause, which goes on until [onResumed]. */
    protected open fun onSeeking() = Unit

    /** [SpeakerEvent.Buffering] is about to be reported, on the consume coroutine: the sink has played what
     *  it holds, or was given up on. */
    protected open fun onRanDry() = Unit

    /** A buffer that comes after the end of the track of a [playOutTrack] was discarded, on the consume
     *  coroutine: the sink has all it gets of that track. Called for each. */
    protected open fun onDiscardedAfterLastTrack() = Unit

    /** Called on the speaker coroutine for each buffer pulled from the queue. Must complete
     *  synchronously — `audio.data` is recycled as soon as this returns. */
    abstract fun onAudioReceived(audio: AudioBuffer)

    /**
     * Suspend until the underlying sink has room for more audio. The consume loop calls this
     * after [onAudioReceived] so the next iteration's `emitTrackChangeIfNeeded` / `Playing`
     * events stay aligned with actual playback. Default no-op for sinks whose `onAudioReceived`
     * already provides natural backpressure (e.g. `AudioOutputSpeaker` waits for room in its queue).
     */
    protected open suspend fun awaitSinkCapacity() = Unit

    /**
     * Whether the sink still has some of the audio it was given to play. The consume loop asks when no
     * buffer is queued, and reports [SpeakerEvent.Buffering] only once this is false: the director stops
     * the sink on it at the end of the setlist, which discards the rest. It is asked every few
     * milliseconds on the consume coroutine, and believed for [PLAY_OUT_TIMEOUT] at most. It must be false
     * while a write has given up on the sink, which has been waited for long enough then.
     *
     * Default `false` for sinks that hold nothing (test/file sinks).
     */
    protected open fun hasAudioToPlay(): Boolean = false

    /**
     * Whether the sink has been told to play, at first or since a pause. It may collect some audio first, and until
     * then no [SpeakerEvent.Playing] is reported. [hasAudioToPlay] is asked meanwhile when no buffer is queued, and
     * must see to it that the sink starts, or be false. Default `true`.
     */
    protected open fun hasSinkStarted(): Boolean = true

    /** Whether the sink has to play what it holds before it can be given audio at [sampleRate], because it
     *  must be reopened for it. Asked like [hasAudioToPlay]. Default `false`. */
    protected open fun mustPlayOutBefore(sampleRate: Int): Boolean = false

    /** Release any sink-specific resources (audio track, file handle, etc). Called from
     *  [stop] after the consume loop is cancelled. */
    abstract fun teardown()

    /**
     * Whether the sink can accept audio right now, and play it. Asked at the top of every consume-loop
     * iteration, and while the sink plays out what it holds; when it is false the loop reports
     * [SpeakerEvent.Starting] and calls [awaitSinkReady].
     *
     * Default `true` for device sinks, which are ready as soon as they open.
     */
    protected open fun isSinkReady(): Boolean = true

    /**
     * Suspend until the sink can accept audio, for [OUTPUT_START_TIMEOUT_MS] at most. Called while
     * [isSinkReady] is false, before a buffer is dequeued, so a sink that is still initializing (the browser's
     * `AudioWorklet`) neither drops the first real music frames nor drains the whole track at CPU
     * speed. Return `false` when the sink can never become ready (terminal initialization failure);
     * the loop then exits and the director handles the error event the sink already emitted. After `true` the
     * loop asks [isSinkReady] again, so a sink that started over meanwhile is waited for anew.
     */
    protected open suspend fun awaitSinkReady(): Boolean = true

    /** Discard any audio buffered inside the sink itself (e.g. an audio output's queued frames)
     *  so a seek isn't preceded by stale frames already on the way to the speaker. Subclasses
     *  that don't buffer downstream audio (test/debug sinks) should leave this as a no-op. */
    open fun flushSink() = Unit

    /**
     * Cancel the consume loop, drain queued buffers, let [moveProducer] make the seek, flush the sink, and
     * restart consumption. The queue has to be drained before the move: the producer may have queued audio from
     * the target by the time that returns. What it still sends from before the move, the buffer manager
     * discards ([net.sigmabeta.chipbox.player.buffer.ProducerBufferManager.discardBefore]). No
     * buffer is filtered out here: the generator is past the outgoing track of any [switchTo] by now.
     */
    override suspend fun seek(moveProducer: suspend () -> Boolean): Boolean =
        drainAndRestart(targetTrackId = null, label = "seek", moveProducer)

    /**
     * Like [seek], but for a forced *track* change (skip, error-skip, resumed session jumping
     * tracks): the consume loop discards every buffer that isn't [trackId] until that track's
     * first buffer arrives, then announces the change. Lets the director cut over immediately
     * without racing the generator's track load / sample-rate swap — a straggler buffer from the
     * outgoing track is dropped rather than written to a sink that's about to change rate.
     */
    override suspend fun switchTo(trackId: Long) {
        val _ = drainAndRestart(targetTrackId = trackId, label = "switchTo($trackId)")
    }

    override fun playOutTrack(trackId: Long) {
        hatchet.i("playOutTrack($trackId): discarding what comes after it.")
        lastTrackId = trackId
    }

    override fun discardRest() {
        if (lastTrackId == null) return
        hatchet.i("discardRest: the last track is over.")
        isPlayedOut = true
    }

    private fun forgetLastTrack() {
        lastTrackId = null
        isPlayedOut = false
    }

    /** Whether [next] comes after the end of [lastTrackId]: it is of another track, or starts the same one
     *  over. The first buffer after a [switchTo] or [seek] is taken for the track's own, also when it starts
     *  at frame 0: that is what a seek back to the start gives. After a seek past the end it may be the
     *  next play's instead, which the director can tell ([discardRest]). */
    private fun isAfterLastTrack(next: AudioBuffer): Boolean {
        val last = lastTrackId ?: return false
        val startsOver = next.frameIndex == 0L && playingTrackId == last && !isFirstAfterDrain
        if (next.trackId != last || startsOver) isPlayedOut = true
        return isPlayedOut
    }

    /** False, with the consume loop stopped, when [moveProducer] is. */
    private suspend fun drainAndRestart(
        targetTrackId: Long?,
        label: String,
        moveProducer: suspend () -> Boolean = { true },
    ): Boolean {
        hatchet.i("$label: cancelling consume loop.")
        ongoingPlaybackJob?.cancelAndJoin()
        ongoingPlaybackJob = null
        onSeeking()
        // Let the caller get what the old loop reported up to its end, before the new one reports anything:
        // the director tells the two apart by whether this has returned.
        yield()
        hatchet.i("$label: consume loop cancelled, draining buffers.")
        unreportedPlaying = null
        discardHeldBuffer()
        bufferManager.drain()
        if (!moveProducer()) {
            hatchet.i("$label: the producer didn't move; leaving the consume loop stopped.")
            return false
        }
        hatchet.i("$label: drained, flushing sink.")
        flushSink()
        // A switch announces its own track; a seek leaves what a switch before it didn't get to.
        isAnnouncementOwed = targetTrackId == null &&
            (isAnnouncementOwed || pendingTargetTrackId != null || playingTrackId == null)
        pendingTargetTrackId = targetTrackId
        isFirstAfterDrain = true
        forgetLastTrack()
        hatchet.i("$label: sink flushed, restarting consume loop (playingTrackId=$playingTrackId).")
        startPlayback()
        hatchet.i("$label: startPlayback returned.")
        return true
    }

    protected fun emitError(error: String) = emitError(error, SpeakerErrorCause.Failed)

    private fun emitError(error: String, cause: SpeakerErrorCause) {
        val errorEvent = SpeakerEvent.Error(error, cause)
        updateDebug { it.copy(lastEvent = errorEvent, lastError = error) }
        eventSink.tryEmit(errorEvent)
    }

    /** Report that the platform keeps the sink from playing until the user asks again
     *  ([SpeakerErrorCause.Blocked]). Only where [readSinkPositionMs] may be called: on the
     *  consume coroutine, or on the only thread there is. */
    protected fun emitBlocked(error: String) = emitError(error, SpeakerErrorCause.Blocked(refreshPositionMs()))

    /** Double equality that treats NaN-as-NaN as the same value (so an unmeasured buffer
     *  doesn't bounce the gain between calls), matching the contract of [Double.compareTo]. */
    private fun sameDouble(a: Double, b: Double): Boolean = a.compareTo(b) == 0

    private fun startPlayback() {
        if (ongoingPlaybackJob != null) {
            hatchet.w("startPlayback called but consume loop already running.")
            return
        }
        ongoingPlaybackJob = speakerScope.launch { runConsumeLoop() }
    }

    private suspend fun runConsumeLoop() {
        hatchet.i("Consume loop entering (playingTrackId=$playingTrackId).")
        updateDebug { it.copy(consumeLoopRunning = true) }
        try {
            onResumed()

            while (true) {
                val audioBuffer = nextBufferForReadySink() ?: return
                if (!isToBePlayed(audioBuffer)) continue

                if (pendingTargetTrackId != null) {
                    // Reached the track we were told to switch to. Stop filtering and announce
                    // the change unconditionally so the now-playing metadata refreshes even if the
                    // id coincides with the outgoing one (e.g. the same track twice in a setlist).
                    pendingTargetTrackId = null
                    announceTrackChange(audioBuffer.trackId)
                } else if (isAnnouncementOwed) {
                    isAnnouncementOwed = false
                    announceTrackChange(audioBuffer.trackId)
                } else {
                    emitTrackChangeIfNeeded(audioBuffer)
                }

                if (!sameDouble(audioBuffer.loudnessLufs, appliedNormalizationLufs) ||
                    !sameDouble(audioBuffer.truePeakDbtp, appliedNormalizationTruePeakDbtp)
                ) {
                    volumeProcessor.setNormalization(
                        audioBuffer.loudnessLufs,
                        audioBuffer.truePeakDbtp,
                    )
                    appliedNormalizationLufs = audioBuffer.loudnessLufs
                    appliedNormalizationTruePeakDbtp = audioBuffer.truePeakDbtp
                }

                volumeProcessor.process(
                    audioBuffer.data,
                    audioBuffer.sampleRate,
                    audioBuffer.frameIndex.toInt().framesToMillis(audioBuffer.sampleRate),
                    audioBuffer.fadeStartMs.toDouble(),
                    audioBuffer.fadeLengthMs.toDouble(),
                )
                updateDebug { it.copy(volume = volumeProcessor.debugSnapshot()) }

                onAudioReceived(audioBuffer)
                bufferManager.recycleShortArray(audioBuffer.data)

                unreportedPlaying = SpeakerEvent.Playing(
                    positionMs = 0L,
                    trackId = audioBuffer.trackId,
                    trackLengthMs = audioBuffer.trackLengthMs,
                )
                reportPlaying()

                // Throttle the loop to actual playback rate. Sinks whose `onAudioReceived` already
                // blocks (e.g. AudioOutputSpeaker's queue write) leave this as a no-op; sinks with an
                // unbounded downstream queue (WebAudioSpeaker → AudioWorklet via postMessage)
                // override it to suspend until the queue drains below a threshold. Without this,
                // `emitTrackChangeIfNeeded` fires when we *pull* the next track's first buffer,
                // which on JS is many seconds before the audio for it actually plays.
                awaitSinkCapacity()
            }
        } finally {
            hatchet.i("Consume loop exiting (playingTrackId=$playingTrackId).")
            updateDebug { it.copy(consumeLoopRunning = false) }
            onConsumeLoopEnded()
        }
    }

    /** Report the last buffer the sink took, once. Only when the sink has started: if it couldn't, it has
     *  reported its error, and nothing was heard. */
    private suspend fun reportPlaying() {
        val position = refreshPositionMs()
        val playingEvent = unreportedPlaying?.takeIf { hasSinkStarted() }?.copy(positionMs = position) ?: return
        unreportedPlaying = null
        updateDebug {
            it.copy(lastEvent = playingEvent, positionMs = playingEvent.positionMs)
        }
        eventSink.emit(playingEvent)
    }

    /** Report that the sink has to be waited for, and do so. False when it can't become ready. */
    private suspend fun awaitSinkStart(): Boolean {
        hatchet.d("Consume: the sink isn't ready, emitting Starting and awaiting.")
        updateDebug { it.copy(lastEvent = SpeakerEvent.Starting) }
        eventSink.emit(SpeakerEvent.Starting)
        return awaitSinkReady()
    }

    /** Whether [next] is to be played, once the sink can take it. Otherwise it was discarded: it comes before
     *  the track of a [switchTo], or after that of a [playOutTrack]. */
    private suspend fun isToBePlayed(next: AudioBuffer): Boolean {
        val target = pendingTargetTrackId
        val isBeforeTarget = target != null && next.trackId != target
        if (!isBeforeTarget) {
            playOutBefore(next)
            // Asked only after that wait, which can be long enough for the queue to change.
            if (!isAfterLastTrack(next)) {
                isFirstAfterDrain = false
                return true
            }
            onDiscardedAfterLastTrack()
            reportPlaying()
        }
        hatchet.d("Discarding buffer (track=${next.trackId}, awaiting target $target, last to play $lastTrackId).")
        bufferManager.recycleShortArray(next.data)
        return false
    }

    /**
     * Return the next buffer once the sink is ready for it, or null when it can't become ready. A sink that
     * stops being ready with audio left to play is waited for too, and then has as long as ever to play it.
     */
    private suspend fun nextBufferForReadySink(): AudioBuffer? {
        var buffer: AudioBuffer? = null
        while (buffer == null) {
            yield()
            // Wait for an asynchronously-initialized sink before dequeuing anything: the
            // producer's backpressure then holds the opening frames instead of dropping them,
            // and a failed sink stops the loop rather than racing through the track.
            if (isSinkReady()) {
                buffer = takeHeldBuffer() ?: bufferManager.checkForNextAudioBuffer() ?: nextBufferBeforeDry()
                if (buffer == null && (isSinkReady() || !hasAudioToPlay())) buffer = awaitBufferDry()
            } else if (!awaitSinkStart()) {
                break
            }
        }
        return buffer
    }

    /** Emit [SpeakerEvent.Buffering] (an underrun, or the end), as the sink has run dry, and suspend until the
     *  next buffer arrives. */
    private suspend fun awaitBufferDry(): AudioBuffer {
        hatchet.d("Consume: no buffer ready and the sink is dry, emitting Buffering and awaiting.")
        onRanDry()
        val bufferingEvent = SpeakerEvent.Buffering(refreshPositionMs())
        updateDebug {
            it.copy(
                lastEvent = bufferingEvent,
                positionMs = bufferingEvent.positionMs,
                underrunCount = it.underrunCount + 1,
            )
        }
        eventSink.emit(bufferingEvent)
        val awaited = bufferManager.waitForNextAudioBuffer()
        hatchet.d("Consume: awaited buffer arrived (trackId=${awaited.trackId}).")
        return awaited
    }

    /** The next buffer, if it comes while the sink is still playing what it holds; null once it isn't.
     *  Polls, since a wait for a buffer that is cut short can lose the one just handed over. */
    private suspend fun nextBufferBeforeDry(): AudioBuffer? {
        var buffer: AudioBuffer? = null
        pollWhile({ buffer == null && hasAudioToPlay() && isSinkReady() }) {
            buffer = bufferManager.checkForNextAudioBuffer()
        }
        return buffer
    }

    /** Wait until the sink has played what must be heard before it can take [next]. A pause meanwhile keeps
     *  [next] for when the loop goes on; a stop, a skip or a seek discards it. */
    private suspend fun playOutBefore(next: AudioBuffer) {
        if (!mustPlayOutBefore(next.sampleRate)) return
        hatchet.d("Consume: playing out the sink before audio at ${next.sampleRate} Hz.")
        heldBuffer = next
        pollWhile({ mustPlayOutBefore(next.sampleRate) })
        heldBuffer = null
    }

    /** Call [onPoll] every [PLAY_OUT_POLL] for as long as [condition] holds, up to [PLAY_OUT_TIMEOUT],
     *  keeping the position up to date. Suspends only before [onPoll]. */
    private suspend fun pollWhile(condition: () -> Boolean, onPoll: () -> Unit = {}) {
        val start = timeSource.markNow()
        while (condition()) {
            if (start.elapsedNow() >= PLAY_OUT_TIMEOUT) {
                hatchet.w("The sink didn't play out within $PLAY_OUT_TIMEOUT; going on without it.")
                return
            }
            delay(PLAY_OUT_POLL)
            reportPlaying()
            onPoll()
        }
    }

    private fun takeHeldBuffer(): AudioBuffer? = heldBuffer.also { heldBuffer = null }

    private suspend fun discardHeldBuffer() {
        takeHeldBuffer()?.let { bufferManager.recycleShortArray(it.data) }
    }

    /**
     * Emit [SpeakerEvent.TrackChange] when [audioBuffer] starts a different track than the one
     * being played, or the same one over: every track has one buffer that starts at frame 0. A seek back
     * to the start looks the same, and is reported too, since the next copy of a track that a seek went
     * past the end of can't be told from it here. The first buffer after a stop only seeds
     * [playingTrackId], unless a seek came before it.
     */
    private suspend fun emitTrackChangeIfNeeded(audioBuffer: AudioBuffer) {
        if (audioBuffer.trackId == playingTrackId && audioBuffer.frameIndex != 0L) return

        // New track starting: drop any in-progress gain ramp so this track's gain fades in
        // from unity rather than from the previous track's faded/ducked state.
        volumeProcessor.resetGain()

        if (playingTrackId != null) {
            hatchet.i("Emitting TrackChange: $playingTrackId -> ${audioBuffer.trackId}.")
            val trackChangeEvent = SpeakerEvent.TrackChange(audioBuffer.trackId)
            updateDebug {
                it.copy(
                    lastEvent = trackChangeEvent,
                    playingTrackId = audioBuffer.trackId,
                )
            }
            eventSink.emit(trackChangeEvent)
        } else {
            hatchet.d(
                "First buffer this run; setting playingTrackId=${audioBuffer.trackId} without emit."
            )
        }

        playingTrackId = audioBuffer.trackId
        updateDebug { it.copy(playingTrackId = audioBuffer.trackId) }
    }

    /**
     * Unconditionally emit [SpeakerEvent.TrackChange] for [trackId] at the end of a [switchTo].
     * Unlike [emitTrackChangeIfNeeded] this never suppresses the emit — the director uses it to
     * refresh the now-playing metadata, so a coincidental match with the previous [playingTrackId]
     * must still be announced. Resets the gain ramp so the new track fades in from unity.
     */
    private suspend fun announceTrackChange(trackId: Long) {
        volumeProcessor.resetGain()
        hatchet.i("Announcing switch TrackChange: $playingTrackId -> $trackId.")
        val trackChangeEvent = SpeakerEvent.TrackChange(trackId)
        updateDebug { it.copy(lastEvent = trackChangeEvent, playingTrackId = trackId) }
        eventSink.emit(trackChangeEvent)
        playingTrackId = trackId
    }

    private companion object {
        /** How often a sink that is playing out is asked whether it is done, and the queue whether it has
         *  more. A buffer that comes in time is in the sink well before it runs dry. */
        val PLAY_OUT_POLL = 5.milliseconds

        /**
         * How long a sink is given to play what it holds. The most that is: 4,096 frames in the speaker's
         * ring, 8,192 in SAGE's and two bursts of 4,096 in the device take 0.4 s at 48 kHz and 2.6 s at
         * 8 kHz, and the web queue holds about 1 s. A sink that takes longer has stopped, or counts wrong.
         *
         * The director blames the track when the generator makes no progress for 5 s, and this is not all
         * that counts towards that: a write that waits for a stuck sink comes on top, and so does closing the
         * sink. So a sink that gave up on a write must not ask for this wait too ([hasAudioToPlay]), and one
         * that can tell that it stands still should end it early.
         */
        val PLAY_OUT_TIMEOUT = 3.seconds
    }
}
