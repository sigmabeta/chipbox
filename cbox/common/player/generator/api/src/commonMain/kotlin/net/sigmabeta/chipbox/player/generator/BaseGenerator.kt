package net.sigmabeta.chipbox.player.generator

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlin.concurrent.Volatile
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ProducerBufferManager
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.common.NO_AUDIO_ERROR_MESSAGE
import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import net.sigmabeta.chipbox.player.common.SilenceDecision
import net.sigmabeta.chipbox.player.common.SilenceTracker
import net.sigmabeta.chipbox.player.common.firstAudibleFrame
import net.sigmabeta.chipbox.player.common.framesToMillis
import net.sigmabeta.chipbox.player.common.isBufferSilent
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.utils.ioDispatcher
import net.sigmabeta.sage.logging.Hatchet

/**
 * Production base class for [Generator]. Owns the generation loop, channel, and buffer-manager
 * plumbing; subclasses only have to supply a [PcmTrackSource.Factory] that decides how each
 * track is decoded ([net.sigmabeta.chipbox.player.generator.real.RealGenerator] dispatches
 * across native emulators with a render-ahead cache;
 * [net.sigmabeta.chipbox.player.generator.fake.SynthGenerator] uses an in-process synth).
 *
 * The interface itself is in [Generator] — tests can implement that directly to avoid dragging
 * a [Repository] / [ContentSourceRegistry] / [ProducerBufferManager] into their fixtures.
 *
 * ### Threading
 * The generation loop runs as a single coroutine on [dispatcher] (default [Dispatchers.IO]).
 * [play], [pause], [stop], and [seek] manipulate that job; calls from any thread are safe but
 * non-atomic with respect to each other.
 *
 * ### Track transitions
 * [startTrack] queues the next track id on a 1-slot channel and starts the loop if it isn't
 * running. The loop drains the channel between buffers, so a queued track takes effect at the
 * next buffer boundary rather than mid-buffer. When a track ends naturally, the loop emits
 * [GeneratorEvent.TrackChange] and blocks on the channel until the director sends the next id.
 */
abstract class BaseGenerator(
    private val repository: Repository,
    protected val contentSourceRegistry: ContentSourceRegistry,
    private val bufferManager: ProducerBufferManager,
    protected val hatchet: Hatchet,
    dispatcher: CoroutineDispatcher = ioDispatcher
) : Generator {
    private val generatorScope = CoroutineScope(SupervisorJob() + dispatcher)

    override fun release() {
        generatorScope.cancel()
    }

    // @Volatile: written by transport calls (play/pause/stop, on the director's thread) and read
    // back by a concurrent loop self-teardown, so the null-on-teardown must be visible across
    // threads. Atomicity of the check-then-launch in play() is provided by the director
    // serializing its generator calls plus always stop()-ing before relaunching in recovery.
    @Volatile
    private var ongoingGenerationJob: Job? = null

    private var framesPlayed: Int = 0

    private var nextTrackIdChannel = Channel<Long>(1)

    private var currentTrack: Track? = null

    private var currentSource: PcmTrackSource? = null

    private var sampleRate: Int? = null

    private var lastSilenceState: Boolean? = null

    private var lastSilenceTrackId: Long? = null

    /** Shared silence rule for the current track, created when the source's sample rate is known. */
    private var silenceTracker: SilenceTracker? = null

    /** True when the shared silence rule cut the current track at a trailing silent run. */
    private var endedBySilence: Boolean = false

    /** A pool buffer withheld from emission when a track aborts or ends on silence. Reused for
     *  the next read because the producer side has no way to return an array to the pool. */
    private var spareBuffer: ShortArray? = null

    private val eventSink = MutableSharedFlow<GeneratorEvent>(
        replay = 0,
        onBufferOverflow = BufferOverflow.SUSPEND,
        extraBufferCapacity = 10
    )

    /** Subclass-supplied factory that decides which [PcmTrackSource] backs each track. */
    protected abstract val pcmSourceFactory: PcmTrackSource.Factory

    override fun events(): SharedFlow<GeneratorEvent> = eventSink.asSharedFlow()

    private val debugInfoMutable = MutableStateFlow(GeneratorDebugInfo())

    /** Observational diagnostics for the debug PlaybackStatus screen. */
    override fun debugInfo(): StateFlow<GeneratorDebugInfo> = debugInfoMutable.asStateFlow()

    private fun updateDebug(block: (GeneratorDebugInfo) -> GeneratorDebugInfo) {
        debugInfoMutable.value = block(debugInfoMutable.value)
    }

    override suspend fun startTrack(trackId: Long) {
        hatchet.i("startTrack($trackId): queueing on nextTrackIdChannel.")
        nextTrackIdChannel.send(trackId)
        hatchet.d("startTrack($trackId): queued; calling play().")
        play()
    }

    override fun play() {
        if (ongoingGenerationJob == null) {
            updateDebug { it.copy(looping = true) }
            // A fresh loop with no source loaded is a cold start (app launch / after stop), NOT a
            // resume-after-pause — pause() cancels the loop but keeps currentSource, and a resume
            // re-enters here with it still set. The buffer manager is a process singleton, so after
            // the app is killed while the process survives its pool can be left drained at the same
            // rate; setSampleRate would then no-op and getNextEmptyBuffer would block forever. Reset
            // it on a cold start so the upcoming loadNextTrack rebuilds a full pool. (Track changes
            // keep the loop running, so they never reach this branch and never reset mid-playback.)
            val coldStart = currentSource == null
            ongoingGenerationJob = generatorScope.launch {
                if (coldStart) bufferManager.reset()
                loop()
            }
        } else {
            hatchet.d("Already looping.")
        }
    }

    override fun pause() {
        ongoingGenerationJob?.cancel()
        ongoingGenerationJob = null
    }

    override suspend fun stop() {
        ongoingGenerationJob?.cancelAndJoin()
        ongoingGenerationJob = null

        // Drop any track id queued but not yet consumed — e.g. a track requested while the loop was
        // stuck rendering the previous one. Otherwise the stale id wedges the 1-slot channel (the
        // next startTrack's send would block behind it) or gets picked up ahead of the real next
        // track when the loop restarts.
        while (nextTrackIdChannel.tryReceive().isSuccess) {
            // draining
        }

        teardownHelper()
    }

    /**
     * Reposition playback within the current track. Effective at the next buffer boundary.
     * The audio currently queued in the buffer manager is not flushed by this call — the
     * caller (typically [net.sigmabeta.chipbox.player.director.Director]) is responsible for
     * draining the queue and flushing the speaker so the seek isn't preceded by stale frames.
     */
    override suspend fun seek(positionMs: Long) {
        val source = currentSource ?: return
        val rate = sampleRate ?: return
        val targetFrame = (positionMs * rate / MILLIS_PER_SECOND).coerceAtLeast(0L)
        source.seek(targetFrame)
        framesPlayed = targetFrame.toInt()
        silenceTracker?.resetPendingSilence()
        hatchet.d("Seek to ${positionMs}ms (frame $targetFrame).")
    }

    private suspend fun loop() {
        try {
            var error: String?
            var nextTrackId: Long? = nextTrackIdChannel.receive()

            while (true) {
                // When track is over, block waiting for the next one.
                if (nextTrackId == null && (currentSource?.isOver == true || endedBySilence)) {
                    hatchet.d("Track ${currentTrack?.title} reached natural end.")
                    updateDebug { it.copy(lastEvent = GeneratorEvent.TrackChange) }
                    eventSink.emit(GeneratorEvent.TrackChange)
                    nextTrackId = nextTrackIdChannel.receive()
                } else {
                    // See if we have another one queued up, but don't block.
                    val result = nextTrackIdChannel.tryReceive()
                    if (result.isSuccess) {
                        nextTrackId = result.getOrThrow()
                    }
                }

                error = loadNextTrack(nextTrackId)
                nextTrackId = null

                if (error != null) {
                    break
                }

                val source = currentSource
                if (source == null || currentTrack == null) {
                    error = "No track loaded."
                    break
                }

                val rate = sampleRate
                if (rate == null) {
                    error = "Invalid sample rate."
                    break
                }

                val track = currentTrack!!
                val tracker = checkNotNull(silenceTracker) { "Silence tracker missing." }
                val generatedAudio = takeReadBuffer()
                var framesGenerated = fillBuffer(source, generatedAudio)
                var pendingSilentFrames = 0L
                var skipEmission = false

                // Trim the run of silence many tracks open with so playback (and the fade
                // timeline) begins at the music. Reuses `generatedAudio` rather than
                // re-borrowing, since the producer side has no way to return a buffer to
                // the pool.
                if (!tracker.audibleStarted) {
                    when (
                        val trim = trimLeadingSilence(
                            source,
                            generatedAudio,
                            framesGenerated,
                            tracker,
                        )
                    ) {
                        is TrimResult.Aborted -> {
                            spareBuffer = generatedAudio
                            error = trim.error
                            break
                        }

                        is TrimResult.Audible -> {
                            framesGenerated = trim.frames
                            if (trim.trimmedFrames > 0) {
                                hatchet.i(
                                    "Track ${track.title}: trimmed " +
                                        "${trim.trimmedFrames} frame(s) of leading silence."
                                )
                            }
                        }

                        is TrimResult.PassThrough -> framesGenerated = trim.frames
                    }
                } else {
                    // After audio has started, hold silent buffers until audible audio resumes
                    // or the shared silence rule ends the track at the start of the silent run.
                    while (true) {
                        if (framesGenerated <= 0) {
                            spareBuffer = generatedAudio
                            if (source.isOver) {
                                skipEmission = true
                            } else {
                                error = source.getLastError()
                                    ?: "Source returned $framesGenerated frames."
                            }
                            break
                        }
                        when (val decision = tracker.onBuffer(generatedAudio, framesGenerated)) {
                            is SilenceDecision.KeepPending -> {
                                yield()
                                framesGenerated = fillBuffer(source, generatedAudio)
                            }

                            is SilenceDecision.Audible -> {
                                pendingSilentFrames = decision.pendingSilentFrames
                                break
                            }

                            is SilenceDecision.Ended -> {
                                spareBuffer = generatedAudio
                                endedBySilence = true
                                skipEmission = true
                                break
                            }

                            is SilenceDecision.NoAudio -> {
                                spareBuffer = generatedAudio
                                error = NO_AUDIO_ERROR_MESSAGE
                                break
                            }
                        }
                    }
                }

                if (skipEmission) continue
                if (error != null) break

                if (framesGenerated <= 0 && !source.isOver) {
                    spareBuffer = generatedAudio
                    error = source.getLastError()
                        ?: "Source returned $framesGenerated frames."
                    break
                }

                source.getDiagnostics()?.let {
                    hatchet.w("Source diagnostics: $it")
                    updateDebug { info -> info.copy(sourceDiagnostics = it) }
                }

                error = source.getLastError()
                if (error != null) {
                    spareBuffer = generatedAudio
                    break
                }

                if (pendingSilentFrames > 0) {
                    emitPendingSilence(track, source, rate, pendingSilentFrames, generatedAudio.size)
                }
                emitBuffer(track, source, rate, generatedAudio, framesGenerated)

                yield()
            }

            // Every way out of the loop above sets `error` first, so it is never null here.
            val failure = checkNotNull(error) { "Generator loop ended without an error." }
            val errorEvent = GeneratorEvent.Error(failure)
            updateDebug { it.copy(lastEvent = errorEvent, lastError = failure) }
            eventSink.emit(errorEvent)

            teardownHelper()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // Surface *any* failure as a generator error — including Errors such as an
            // UnsatisfiedLinkError from a missing/unresolvable emulator native lib. An
            // Exception-only catch let those escape the loop coroutine silently, so the director
            // never heard an error and instead timed out with a generic "no audio for 5 seconds"
            // stall (and retried forever).
            val message = e.message ?: e::class.simpleName ?: "Unknown error"
            val errorEvent = GeneratorEvent.Error(message)
            updateDebug { it.copy(lastEvent = errorEvent, lastError = message) }
            eventSink.emit(errorEvent)
            teardownHelper()
        }
    }

    private suspend fun loadNextTrack(trackId: Long?): String? {
        if (trackId == null) {
            return null
        }

        hatchet.i("loadNextTrack($trackId): emitting Loading.")
        val loadingEvent = GeneratorEvent.Loading(trackId)
        updateDebug { it.copy(lastEvent = loadingEvent, currentTrackId = trackId) }
        eventSink.emit(loadingEvent)

        if (currentSource != null) {
            try {
                // Awaited: the emulator is a process-wide singleton, so the outgoing source's
                // teardown must finish before the next source loads it. close() already joins the
                // render-ahead writer and then tears the emulator down (see CachingPcmSource.close).
                currentSource?.close()
            } catch (t: Throwable) {
                hatchet.w("Error closing previous source: ${t.message}")
            }
            currentSource = null
            framesPlayed = 0
        }

        val newTrack = repository.getTrack(trackId) ?: return "Failed to load track."
        // Factories that synthesize audio from the track alone (the dev synth) don't need the
        // file bytes — skip the content-source lookup so they work for tracks with no backing file.
        val bytes = if (pcmSourceFactory.requiresContent) {
            val source = contentSourceRegistry.get(newTrack.source)
                ?: return "No content source registered for '${newTrack.source}'."
            source.openBytes(newTrack.path)
                ?: return "Failed to read bytes for ${newTrack.title}."
        } else {
            ByteArray(0)
        }

        currentTrack = newTrack
        val pcmSource = pcmSourceFactory.open(newTrack, bytes)
        currentSource = pcmSource

        sampleRate = pcmSource.sampleRate
        silenceTracker = SilenceTracker(pcmSource.sampleRate)
        endedBySilence = false
        updateDebug {
            it.copy(
                currentTrackId = newTrack.id,
                currentTrackTitle = newTrack.title,
                sampleRate = pcmSource.sampleRate,
                producedMs = 0L,
                framesPlayed = 0,
            )
        }
        hatchet.d("loadNextTrack($trackId): calling bufferManager.setSampleRate(${pcmSource.sampleRate}).")
        bufferManager.setSampleRate(pcmSource.sampleRate)
        hatchet.d("loadNextTrack($trackId): setSampleRate returned.")

        hatchet.d(
            "Track ${newTrack.title} fade plan: " +
                "trackLengthMs=${newTrack.trackLengthMs}, " +
                "fadeStartMs=${newTrack.trackLengthMs}, " +
                "fadeLengthMs=${newTrack.fadeLengthMs}."
        )

        return pcmSource.getLastError()
    }

    private suspend fun teardownHelper() {
        hatchet.d("Tearing down track ${currentTrack?.title}...")
        val source = currentSource
        currentSource = null
        if (source != null) {
            try {
                // Await close() rather than fire-and-forget on generatorScope. The emulator is a
                // process-wide singleton; close() tears it down (after joining the render-ahead
                // writer). stop() calls this before the director starts the next track, so if we
                // didn't wait, the outgoing track's native teardown (free) would race the incoming
                // track's load on another ioDispatcher worker — a use-after-free that crashed the
                // PSF core (SIGSEGV in r3000_setreg) on skip. Bounded by one in-flight buffer decode.
                source.close()
            } catch (t: Throwable) {
                hatchet.w("Error closing PCM source: ${t.message}")
            }
        }
        currentTrack = null
        ongoingGenerationJob = null
        framesPlayed = 0
        lastSilenceState = null
        lastSilenceTrackId = null
        silenceTracker = null
        endedBySilence = false
        spareBuffer = null
        updateDebug {
            GeneratorDebugInfo(
                looping = false,
                lastEvent = it.lastEvent,
                lastError = it.lastError,
            )
        }
    }

    private fun logSilenceTransition(buffer: ShortArray, framesGenerated: Int) {
        if (framesGenerated <= 0) return
        val track = currentTrack ?: return

        val silent = isBufferSilent(buffer, framesGenerated)
        val previousState = lastSilenceState
        val previousTrackId = lastSilenceTrackId
        if (track.id != previousTrackId) {
            val state = if (silent) "silent" else "audible"
            hatchet.d("Track ${track.title}: first buffer is $state.")
        } else if (silent != previousState) {
            hatchet.w(if (silent) "Audio went silent." else "Audio is audible again.")
        }
        lastSilenceState = silent
        lastSilenceTrackId = track.id
    }

    private suspend fun takeReadBuffer(): ShortArray {
        val spare = spareBuffer
        if (spare != null) {
            spareBuffer = null
            return spare
        }
        return bufferManager.getNextEmptyBuffer()
    }

    /**
     * Emit [pendingFrames] of zero-filled silence (a held mid-track gap shorter than the shared
     * timeout) before the audible buffer that followed it.
     */
    private suspend fun emitPendingSilence(
        track: Track,
        source: PcmTrackSource,
        sampleRate: Int,
        pendingFrames: Long,
        bufferShorts: Int,
    ) {
        val capacityFrames = (bufferShorts / SHORTS_PER_FRAME).coerceAtLeast(1)
        var remaining = pendingFrames
        while (remaining > 0) {
            val chunkFrames = minOf(remaining, capacityFrames.toLong()).toInt()
            val zeroBuffer = bufferManager.getNextEmptyBuffer()
            zeroBuffer.fill(0)
            emitBuffer(track, source, sampleRate, zeroBuffer, chunkFrames)
            remaining -= chunkFrames.toLong()
        }
    }

    private suspend fun emitBuffer(
        track: Track,
        source: PcmTrackSource,
        sampleRate: Int,
        data: ShortArray,
        framesGenerated: Int,
    ) {
        val bufferStartFrame = framesPlayed
        framesPlayed += framesGenerated
        logSilenceTransition(data, framesGenerated)

        if (bufferStartFrame == 0) {
            hatchet.d(
                "Sending first buffer for track ${track.id} (${track.title}, " +
                    "frames=$framesGenerated, rate=$sampleRate)."
            )
        }

        bufferManager.sendAudioBuffer(
            AudioBuffer(
                trackId = track.id,
                sampleRate = sampleRate,
                frameIndex = bufferStartFrame.toLong(),
                data = data,
                fadeStartMs = track.trackLengthMs,
                fadeLengthMs = track.fadeLengthMs,
                // Live, not snapshotted: a render-ahead source's writer races well past
                // the play head, so the BS.1770 figures are at/near final within the
                // first 400 ms. The speaker re-derives gain whenever they change.
                loudnessLufs = source.loudnessLufs,
                truePeakDbtp = source.truePeakDbtp,
            )
        )

        if (bufferStartFrame == 0) {
            hatchet.d("First buffer for track ${track.id} delivered to buffer manager.")
        }

        val emittingEvent = GeneratorEvent.Emitting(
            producedMs = framesPlayed.framesToMillis(sampleRate).toLong(),
            trackId = track.id,
            // Snapshot the source's cache watermark each cycle so the now-playing screen
            // can render a cached-portion overlay. Live caching sources publish how much
            // is on disk; cached-file sources return totalFrames (already complete).
            cachedMs = source.cachedFrames.framesToMillis(sampleRate),
        )
        updateDebug {
            it.copy(
                producedMs = emittingEvent.producedMs,
                framesPlayed = framesPlayed,
                lastEvent = emittingEvent,
            )
        }
        eventSink.emit(emittingEvent)
    }

    /**
     * Outcome of [trimLeadingSilence].
     */
    private sealed interface TrimResult {
        /** Audio found. [frames] valid frames sit at the front of the buffer; [trimmedFrames]
         *  leading silent frames were discarded. */
        data class Audible(val frames: Int, val trimmedFrames: Int) : TrimResult

        /** The track stayed silent past the timeout — abort with [error]. */
        data class Aborted(val error: String) : TrimResult

        /** The source ended (or errored) before producing audio. Hand [frames] back so the
         *  caller's normal end/error handling runs. */
        data class PassThrough(val frames: Int) : TrimResult
    }

    /**
     * Drop the leading silence at the very start of a track. Called only until the first
     * audible frame is found ([SilenceTracker.audibleStarted]). Whole-silent buffers are read
     * over in place — the producer side can't return a buffer to the pool, so re-borrowing
     * would shrink it. Once any audible frame appears, the audible tail is shifted to the front
     * of [buffer] and the freed space refilled so the buffer stays a full, contiguous block (the
     * pipeline always plays the whole array).
     *
     * Aborts via [TrimResult.Aborted] if [SilenceTracker] reports no audio within the shared
     * timeout.
     */
    private suspend fun trimLeadingSilence(
        source: PcmTrackSource,
        buffer: ShortArray,
        initialFrames: Int,
        tracker: SilenceTracker,
    ): TrimResult {
        var frames = initialFrames
        var result: TrimResult? = null
        while (result == null) {
            if (frames <= 0) {
                result = TrimResult.PassThrough(frames)
                continue
            }
            when (tracker.onBuffer(buffer, frames)) {
                is SilenceDecision.NoAudio -> result = TrimResult.Aborted(NO_AUDIO_ERROR_MESSAGE)

                // Ended is only produced after audio started, which this path is still waiting for.
                is SilenceDecision.Ended -> result = TrimResult.Aborted(NO_AUDIO_ERROR_MESSAGE)

                is SilenceDecision.KeepPending -> {
                    if (source.isOver) {
                        result = TrimResult.PassThrough(frames)
                    } else {
                        yield()
                        frames = fillBuffer(source, buffer)
                    }
                }

                is SilenceDecision.Audible -> {
                    val firstAudible = firstAudibleFrame(buffer, frames)
                    result = if (firstAudible <= 0) {
                        TrimResult.Audible(frames, 0)
                    } else {
                        val keptShorts = (frames - firstAudible) * SHORTS_PER_FRAME
                        val audibleStart = firstAudible * SHORTS_PER_FRAME
                        buffer.copyInto(buffer, 0, audibleStart, audibleStart + keptShorts)
                        // Refill the freed tail *completely* so we neither drop music nor leave
                        // a gap of pool zeros / stale samples for the consumer to play.
                        // fillBuffer zero-fills its own tail if the source ends mid-refill.
                        val gap = ShortArray(buffer.size - keptShorts)
                        val refilled = fillBuffer(source, gap)
                        gap.copyInto(buffer, keptShorts)
                        TrimResult.Audible((frames - firstAudible) + refilled, firstAudible)
                    }
                }
            }
        }
        return result
    }

    /**
     * Read at least one frame, transparently waiting out render-ahead starvation. A render-ahead
     * caching source returns 0 with [PcmTrackSource.awaitingRender] true while its writer hasn't
     * yet produced the frame under the cursor (e.g. right after a seek into an un-rendered
     * region). Rather than treat that as an error, emit a [GeneratorEvent.Rendering] heartbeat —
     * so the director can apply its own stall timeout against actual render progress — then poll
     * until frames arrive. Returns 0 only on a genuine end-of-track, a source error, or a
     * non-render 0 (from a source that never lags the cursor), which the caller surfaces as an
     * error. Cancellation while polling unwinds normally via [delay].
     */
    private suspend fun readWaitingForRender(source: PcmTrackSource, buffer: ShortArray): Int {
        while (true) {
            val frames = source.readFrames(buffer).coerceAtLeast(0)
            if (frames > 0) return frames
            if (source.isOver || source.getLastError() != null || !source.awaitingRender) {
                return 0
            }
            eventSink.emit(GeneratorEvent.Rendering(source.cachedFrames.framesToMillis(source.sampleRate)))
            delay(RENDER_POLL_MS)
        }
    }

    /**
     * Fill [buffer] to its full capacity, reading [source] repeatedly until it's full, the
     * track ends, or the source errors. Returns the number of frames actually produced.
     *
     * A single [PcmTrackSource.readFrames] is allowed to return a *short* count: a render-ahead
     * caching source hands back only what its writer has produced so far, which can be a
     * fraction of the buffer. The pipeline plays the whole fixed-size array (no per-buffer
     * frame count travels on [net.sigmabeta.chipbox.player.buffer.AudioBuffer]), so emitting a
     * partially-filled buffer plays its untouched tail — pool zeros or a recycled buffer's
     * stale audio — as a mid-stream gap/glitch. Every read goes through [readWaitingForRender]
     * so a short mid-buffer read from a still-rendering source is waited out (emitting
     * [GeneratorEvent.Rendering] heartbeats) rather than committed as a zero tail. Skipping the
     * wait on the top-up reads let a fast consumer outrunning the render-ahead writer bake a
     * silent gap into a first (cache-miss) play that a cached replay never had. Cached-file
     * sources already return full reads, so for them the first read fills the buffer and the
     * loop is a no-op.
     *
     * Only a genuine end-of-track (or error) ends the fill early; whatever tail is left unread
     * is zeroed so the final buffer can't replay stale samples.
     */
    private suspend fun fillBuffer(source: PcmTrackSource, buffer: ShortArray): Int {
        val capacityShorts = buffer.size
        var filledShorts = readWaitingForRender(source, buffer) * SHORTS_PER_FRAME
        while (filledShorts in 1 until capacityShorts) {
            val rest = ShortArray(capacityShorts - filledShorts)
            val read = readWaitingForRender(source, rest)
            if (read == 0) break
            rest.copyInto(buffer, filledShorts, 0, read * SHORTS_PER_FRAME)
            filledShorts += read * SHORTS_PER_FRAME
        }
        if (filledShorts in 1 until capacityShorts) {
            buffer.fill(0.toShort(), filledShorts, capacityShorts)
        }
        return filledShorts / SHORTS_PER_FRAME
    }

    companion object {
        private const val MILLIS_PER_SECOND = 1_000L

        /** How often to re-check a render-ahead source (and emit a [GeneratorEvent.Rendering]
         *  heartbeat) while it's still rendering toward the read cursor. Purely a poll cadence —
         *  the wake latency once frames are ready, well within the buffer manager's headroom — not
         *  a failure deadline; the director decides when a render wait has stalled. */
        private const val RENDER_POLL_MS = 100L
    }
}
