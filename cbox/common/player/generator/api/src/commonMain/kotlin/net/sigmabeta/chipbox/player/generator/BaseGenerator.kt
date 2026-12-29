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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.yield
import kotlin.concurrent.Volatile
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ProducerBufferManager
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.common.NO_AUDIO_ERROR_MESSAGE
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import net.sigmabeta.chipbox.player.common.SilenceDecision
import net.sigmabeta.chipbox.player.common.SilenceTracker
import net.sigmabeta.chipbox.player.common.firstAudibleFrame
import net.sigmabeta.chipbox.player.common.framesToMillis
import net.sigmabeta.chipbox.player.common.isBufferSilent
import net.sigmabeta.chipbox.repository.Repository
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
 * The generation loop runs as a single coroutine on [dispatcher] (the graph passes `SageDispatchers.disk`:
 * the blocking-I/O pool on JVM/Android, the default pool in the browser).
 * [play], [pause], [stop], and [seek] manipulate that job; calls from any thread are safe but
 * non-atomic with respect to each other.
 *
 * ### Track transitions
 * [startTrack] queues the next track id on a 1-slot channel and starts the loop if it isn't
 * running. The loop drains the channel between buffers, so a queued track takes effect at the
 * next buffer boundary rather than mid-buffer. When a track ends naturally, the loop emits
 * [GeneratorEvent.TrackChange] and blocks on the channel until the director sends the next id.
 *
 * ### Positions
 * The silence a track opens with isn't played, so position 0 is its first sound, after a start, a restart
 * and a seek alike. A [PcmTrackSource] counts from the start of the silence instead, and so do the lengths
 * of tracks: [silentStart] is what is between the two.
 */
abstract class BaseGenerator(
    private val repository: Repository,
    protected val contentSourceRegistry: ContentSourceRegistry,
    private val bufferManager: ProducerBufferManager,
    protected val hatchet: Hatchet,
    dispatcher: CoroutineDispatcher
) : Generator {
    private val generatorScope = CoroutineScope(SupervisorJob() + dispatcher)

    // Never cancelled: a close that has started must finish, whoever was waiting for it.
    private val closeScope = CoroutineScope(SupervisorJob() + dispatcher)

    override fun release() {
        generatorScope.cancel()
    }

    // @Volatile: written by transport calls (play/pause/stop, on the director's thread) and read
    // back by a concurrent loop self-teardown, so the null-on-teardown must be visible across
    // threads. Atomicity of the check-then-launch in play() is provided by the director
    // serializing its generator calls plus always stop()-ing before relaunching in recovery.
    @Volatile
    private var ongoingGenerationJob: Job? = null

    /** Position in the current track, in frames from its first sound. */
    private var framesPlayed: Int = 0

    private var nextTrackIdChannel = Channel<Long>(1)

    private var currentTrack: Track? = null

    private var currentSource: PcmTrackSource? = null

    /** Held to seek, and by the loop to take note of what it read or that the track is over: a seek comes
     *  either before that, which it then undoes, or after it. Never held while rendering or waiting. */
    private val seekLock = Mutex()

    /** Counts the seeks, so that the loop can tell whether one landed while it was reading, and the buffers
     *  whether one came after them ([AudioBuffer.seek]). */
    private var seeks = 0

    /** The current track was found to be over, and the loop waits for the next one. */
    private var hasEnded = false

    /** The close of the last source that was let go of; see [closeSource]. */
    @Volatile
    private var closing: Job? = null

    private var sampleRate: Int? = null

    private var lastSilenceState: Boolean? = null

    private var lastSilenceTrackId: Long? = null

    /** How many frames of silence the current track opens with, or null until its first sound is found.
     *  Until then the source is read from its beginning, also after a seek. */
    private var silentStart: Long? = null

    /** A seek made before [silentStart] was known, to be made again once it is. */
    private var seekToRepeat: SeekTarget? = null

    /** The shared silence rule over the current track's leading silence, created on its first
     *  buffer. Measures that silence, and drives the "no audio within the first N seconds" abort. */
    private var leadingSilence: SilenceTracker? = null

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

    // One stop at a time. A second caller must not return while the first is still closing the source:
    // it would go on to load the next track into the emulator that is being torn down, and the first
    // stop would then clear the new loop's job.
    private val stopping = Mutex()

    override suspend fun stop() = stopping.withLock {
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
     * What was rendered before is not played any more, also when it is only sent after this call; the
     * caller (typically [net.sigmabeta.chipbox.player.director.Director]) is responsible for
     * keeping the speaker from playing meanwhile, and for flushing what it already took.
     * False when the track was already found to be over ([findEnd]).
     */
    override suspend fun seek(positionMs: Long): Boolean = seekOrRestart(positionMs, chosenLengthMs = null) != null

    override suspend fun seekOrRestart(positionMs: Long, chosenLengthMs: Long?): Long? = seekLock.withLock {
        // First: no buffer can be rendered at the target before this is done.
        bufferManager.discardBefore(++seeks)
        val source = currentSource ?: return positionMs
        val rate = sampleRate ?: return positionMs
        val startMs = moveTo(source, rate, positionMs, chosenLengthMs)
        if (silentStart == null) {
            // Where the target is can't be told yet: look for the first sound, and make the seek then.
            seekToRepeat = SeekTarget(startMs, chosenLengthMs)
            leadingSilence = null
            source.seek(0L)
        }
        hatchet.d("Seek to ${positionMs}ms (from ${startMs}ms, ended=$hasEnded).")
        return startMs.takeUnless { hasEnded }
    }

    /**
     * Move the cursor of [source] to [positionMs], and return the position that playback goes on from. That is
     * another one when the source is over there, though the place was before the end when it was chosen, in a
     * track of [chosenLengthMs]:
     * - 0 when the source plays less than that by now.
     * - Earlier by the silence at the start when only that puts it past the end. The length on screen includes
     *   the silence, so there is a stretch before its end with no sound left. What is played instead is as
     *   long as what the screen shows to be left.
     */
    private suspend fun moveTo(source: PcmTrackSource, rate: Int, positionMs: Long, chosenLengthMs: Long?): Long {
        val silent = silentStart ?: 0L
        val target = (positionMs * rate / MILLIS_PER_SECOND).coerceAtLeast(0L)
        source.seek(silent + target)
        // Asked only now: with its cursor there, the source can't become shorter than that any more.
        val lengthMs = (source.playLengthMs ?: currentTrack?.trackLengthMs)
            .takeIf { source.isOver && !hasEnded }
        val start = when {
            lengthMs == null -> target
            chosenLengthMs != null && positionMs < chosenLengthMs && lengthMs < chosenLengthMs -> 0L
            positionMs < lengthMs -> (target - silent).coerceAtLeast(0L)
            else -> target
        }
        if (start != target) source.seek(silent + start)
        framesPlayed = start.toInt()
        return if (start == target) positionMs else start.framesToMillis(rate)
    }

    /** Whether the current track is over. Once it is, no [seek] can bring it back. */
    private suspend fun findEnd(): Boolean = seekLock.withLock {
        (currentSource?.isOver == true).also { hasEnded = it }
    }

    private suspend fun loop() {
        try {
            var error: String?
            var nextTrackId: Long? = nextTrackIdChannel.receive()

            while (true) {
                // When track is over, block waiting for the next one.
                if (nextTrackId == null && findEnd()) {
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

                val generatedAudio = bufferManager.getNextEmptyBuffer()
                val rendered = renderBuffer(source, generatedAudio, rate)
                if (rendered is RenderResult.Failed) {
                    error = rendered.error
                    break
                }
                val (bufferStartFrame, framesGenerated, seek) = rendered as RenderResult.Frames

                source.getDiagnostics()?.let {
                    hatchet.w("Source diagnostics: $it")
                    updateDebug { info -> info.copy(sourceDiagnostics = it) }
                }

                logSilenceTransition(generatedAudio, framesGenerated)

                error = source.getLastError()
                if (error != null) {
                    break
                }

                val track = currentTrack!!
                // The source takes on another length only while its cursor is before the fade it had so
                // far. If the cursor is past the length that was found, this play gets a later one: the
                // end of the loop it is in, or the cursor itself when the song is over. So what was sent
                // with the old length ends before both fades, except what a seek back has left in the
                // queue, which that seek drains.
                val lengthMs = source.playLengthMs ?: track.trackLengthMs

                if (bufferStartFrame == 0) {
                    hatchet.d(
                        "Sending first buffer for track ${track.id} (${track.title}, " +
                            "frames=$framesGenerated, rate=$rate)."
                    )
                }

                bufferManager.sendAudioBuffer(
                    AudioBuffer(
                        trackId = track.id,
                        sampleRate = rate,
                        frameIndex = bufferStartFrame.toLong(),
                        data = generatedAudio,
                        // The length includes the silence at the start, which positions leave out.
                        fadeStartMs = lengthMs - (silentStart ?: 0L).framesToMillis(rate),
                        fadeLengthMs = track.fadeLengthMs,
                        trackLengthMs = lengthMs,
                        // A seek that landed since this was rendered makes it stale.
                        seek = seek,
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
                    producedMs = (bufferStartFrame + framesGenerated).framesToMillis(rate).toLong(),
                    trackId = track.id,
                    // Snapshot the source's cache watermark each cycle so the now-playing screen
                    // can render a cached-portion overlay. Live caching sources publish how much
                    // is on disk; cached-file sources return totalFrames (already complete).
                    cachedMs = cachedMs(source),
                )
                updateDebug {
                    it.copy(
                        producedMs = emittingEvent.producedMs,
                        framesPlayed = framesPlayed,
                        lastEvent = emittingEvent,
                    )
                }
                eventSink.emit(emittingEvent)

                yield()
            }

            // Every way out of the loop above sets `error` first, so it is never null here.
            val failure = checkNotNull(error) { "Generator loop ended without an error." }
            val errorEvent = GeneratorEvent.Error(failure, failureReason(failure))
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

    /**
     * Render the next buffer of [source] into [buffer]. When a seek lands meanwhile, what was read is from
     * before it, or from both sides, and finding nothing says nothing about the target: it is read again
     * from there. The source's cursor has to be set again for that, since the read moves it as well.
     * A seek that landed before the first sound was found is made then.
     */
    private suspend fun renderBuffer(source: PcmTrackSource, buffer: ShortArray, rate: Int): RenderResult {
        while (true) {
            val seeksBefore = seekLock.withLock { seeks }
            val read = readBuffer(source, buffer, rate)
            seekLock.withLock {
                if (seeks == seeksBefore) {
                    takeNote(source, read, rate)?.let { return it }
                } else {
                    source.seek(silentStart?.plus(framesPlayed) ?: 0L)
                    leadingSilence = null
                }
            }
            // All of it is played, also when the source has nothing left at the target.
            buffer.fill(0)
        }
    }

    /** Count what was [read] as played, unless that is a failure. Null when it isn't what is to be played: it
     *  only told where the first sound is, and the source's cursor is now where a seek before that wanted it. */
    private suspend fun takeNote(source: PcmTrackSource, read: ReadResult, rate: Int): RenderResult? {
        if (read is ReadResult.Frames && read.silentStart != null) {
            silentStart = read.silentStart
            if (read.silentStart > 0) {
                hatchet.i("Track ${currentTrack?.title}: trimmed ${read.silentStart} frame(s) of leading silence.")
            }
            seekToRepeat?.let {
                seekToRepeat = null
                // With the checks again: the track can have got shorter since.
                val _ = moveTo(source, rate, it.positionMs, it.chosenLengthMs)
                return null
            }
        }
        return when {
            read is ReadResult.Aborted -> RenderResult.Failed(read.error)

            read is ReadResult.Frames && (read.count > 0 || source.isOver) ->
                RenderResult.Frames(framesPlayed, read.count, seeks).also { framesPlayed += read.count }

            else -> RenderResult.Failed(source.getLastError() ?: "Source returned 0 frames.")
        }
    }

    /**
     * Fill [buffer] from [source], without the run of silence many tracks open with, so that playback (and
     * the fade timeline) begins at the music. That reuses [buffer] rather than borrowing another, since the
     * producer side has no way to return a buffer to the pool.
     */
    private suspend fun readBuffer(source: PcmTrackSource, buffer: ShortArray, rate: Int): ReadResult {
        val frames = fillBuffer(source, buffer)
        return if (silentStart == null) {
            trimLeadingSilence(source, buffer, frames, rate)
        } else {
            ReadResult.Frames(frames)
        }
    }

    private suspend fun loadNextTrack(trackId: Long?): String? {
        if (trackId == null) {
            return null
        }

        // Before Loading: until the last source has closed, this track isn't what is being waited for.
        closeSource()
        framesPlayed = 0

        hatchet.i("loadNextTrack($trackId): emitting Loading.")
        val loadingEvent = GeneratorEvent.Loading(trackId)
        updateDebug { it.copy(lastEvent = loadingEvent, currentTrackId = trackId) }
        eventSink.emit(loadingEvent)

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
        hasEnded = false
        silentStart = null
        seekToRepeat = null
        leadingSilence = null
        val pcmSource = pcmSourceFactory.open(newTrack, bytes)
        currentSource = pcmSource

        sampleRate = pcmSource.sampleRate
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
        closeSource()
        currentTrack = null
        ongoingGenerationJob = null
        framesPlayed = 0
        lastSilenceState = null
        lastSilenceTrackId = null
        silentStart = null
        seekToRepeat = null
        leadingSilence = null
        updateDebug {
            GeneratorDebugInfo(
                looping = false,
                lastEvent = it.lastEvent,
                lastError = it.lastError,
            )
        }
    }

    /**
     * Close the source that is open, if any, and return once no source is still closing.
     *
     * The emulator is a process-wide singleton, which close() tears down after joining the render-ahead
     * writer. A next track that loads before that is done races the native teardown: a use-after-free
     * that crashed the PSF core (SIGSEGV in r3000_setreg) on skip. So the close is a job of its own. A
     * caller that is cancelled stops waiting at once, but doesn't cut the close short, and whoever comes
     * next still waits for it. Usually bounded by one in-flight buffer decode.
     */
    private suspend fun closeSource() {
        val source = currentSource
        if (source != null) {
            currentSource = null
            closing = closeScope.launch {
                try {
                    source.close()
                } catch (t: Throwable) {
                    hatchet.w("Error closing PCM source: ${t.message}")
                }
            }
        }
        closing?.join()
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

    /** A position to seek to, and the length its track was shown with; see [seekOrRestart]. */
    private data class SeekTarget(val positionMs: Long, val chosenLengthMs: Long?)

    /** Outcome of [renderBuffer]. */
    private sealed interface RenderResult {
        /** [count] frames, the first of which is frame [start] of the track. None at its end. [seek] is the
         *  number of the last seek before them. */
        data class Frames(val start: Int, val count: Int, val seek: Int) : RenderResult

        data class Failed(val error: String) : RenderResult
    }

    /** Outcome of [readBuffer]. */
    private sealed interface ReadResult {
        /** [count] frames at the front of the buffer, none at the end of the source or after an error.
         *  [silentStart] is how many frames of silence were found, and left out, before them; null when that
         *  was known already. */
        data class Frames(val count: Int, val silentStart: Long? = null) : ReadResult

        /** The track stayed silent past the timeout: abort with [error]. */
        data class Aborted(val error: String) : ReadResult
    }

    /**
     * Drop the leading silence at the very start of a track. Called only until the first
     * audible frame is found ([silentStart]). Whole-silent buffers are read over in place —
     * the producer side can't return a buffer to the pool, so re-borrowing would shrink it.
     * Once any audible frame appears, the audible tail is shifted to the front of [buffer] and
     * the freed space refilled so the buffer stays a full, contiguous block (the pipeline
     * always plays the whole array). A source that ends in that silence keeps its last buffer.
     *
     * Aborts via [ReadResult.Aborted] when the shared [SilenceTracker] rule finds no audio
     * within its timeout. Only the leading half of the rule lives here: the cache writer already
     * cut every played track at its trailing silent run, and on a cached file this re-check is
     * a no-op because the writer only keeps a leading run shorter than the timeout.
     */
    private suspend fun trimLeadingSilence(
        source: PcmTrackSource,
        buffer: ShortArray,
        initialFrames: Int,
        sampleRate: Int,
    ): ReadResult {
        val tracker = leadingSilence ?: SilenceTracker(sampleRate).also { leadingSilence = it }
        var frames = initialFrames
        var result: ReadResult? = null
        while (result == null) {
            val silentBefore = tracker.pendingSilentFrames
            val decision = tracker.onBuffer(buffer, frames)
            val firstAudible = firstAudibleFrame(buffer, frames)
            when {
                // The silent run (whole buffers plus this one's silent prefix) reached the timeout.
                decision is SilenceDecision.NoAudio -> result = ReadResult.Aborted(NO_AUDIO_ERROR_MESSAGE)

                // Nothing was read, or this is the first sound, or there is none.
                frames <= 0 || firstAudible == 0 || (firstAudible < 0 && source.isOver) ->
                    result = ReadResult.Frames(frames, silentBefore)

                firstAudible > 0 -> {
                    val keptShorts = (frames - firstAudible) * SHORTS_PER_FRAME
                    val audibleStart = firstAudible * SHORTS_PER_FRAME
                    buffer.copyInto(buffer, 0, audibleStart, audibleStart + keptShorts)
                    // Refill the freed tail *completely* so we neither drop music nor leave a
                    // gap of pool zeros / stale samples for the consumer to play. fillBuffer
                    // zero-fills its own tail if the source ends mid-refill.
                    val gap = ShortArray(buffer.size - keptShorts)
                    val refilled = fillBuffer(source, gap)
                    gap.copyInto(buffer, keptShorts)
                    result = ReadResult.Frames((frames - firstAudible) + refilled, silentBefore + firstAudible)
                }

                else -> {
                    // Whole buffer silent, still under the timeout.
                    yield()
                    frames = readWaitingForRender(source, buffer)
                }
            }
        }
        return result
    }

    /** How much of [source] is cached, from the first sound on as positions are. Until that is found, all of it. */
    private fun cachedMs(source: PcmTrackSource): Long =
        (source.cachedFrames - (silentStart ?: 0L)).coerceAtLeast(0L).framesToMillis(source.sampleRate)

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
            // Asked before the read as well: the writer runs on another thread, and what it adds right after
            // a read that found nothing makes this false.
            val wasAwaiting = source.awaitingRender
            val frames = source.readFrames(buffer).coerceAtLeast(0)
            if (frames > 0) return frames
            val isFinal = source.isOver || source.getLastError() != null
            if (isFinal || !(wasAwaiting || source.awaitingRender)) return 0
            eventSink.emit(GeneratorEvent.Rendering(cachedMs(source)))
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

    /** The user-facing reason for a loop failure. The silence rule's verdict arrives as the shared
     *  [NO_AUDIO_ERROR_MESSAGE] whether this generator or a caching source applied it; anything
     *  else is the track failing to load or render. */
    private fun failureReason(failure: String): PlaybackErrorReason =
        if (failure == NO_AUDIO_ERROR_MESSAGE) PlaybackErrorReason.NO_AUDIO else PlaybackErrorReason.TRACK_FAILED

    companion object {
        private const val MILLIS_PER_SECOND = 1_000L

        /** How often to re-check a render-ahead source (and emit a [GeneratorEvent.Rendering]
         *  heartbeat) while it's still rendering toward the read cursor. Purely a poll cadence —
         *  the wake latency once frames are ready, well within the buffer manager's headroom — not
         *  a failure deadline; the director decides when a render wait has stalled. */
        private const val RENDER_POLL_MS = 100L
    }
}
