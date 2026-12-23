package net.sigmabeta.chipbox.player.director.real

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.PlaybackError
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.common.STALL_TIMEOUT_MS
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.ChipboxPlaybackState
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.director.PlayerErrorEvent
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.director.SetlistEntry
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.Speaker
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.chipbox.favorites.FavoritesRepository
import net.sigmabeta.chipbox.playlists.PlaylistsRepository
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.settings.ChipboxSettingsManager
import net.sigmabeta.sage.logging.Hatchet

private const val SKIP_BACK_THRESHOLD_MS = 3_000L

/** Consecutive generator errors (with no successful audio in between) before the director
 *  gives up and stops the session instead of skipping to yet another track. */
private const val MAX_CONSECUTIVE_FAILURES = 3

/** How long reading one track may take before it counts as failed. Far longer than a slow server
 *  needs for a single row, since the only alternative to a wrong error here is waiting forever: the
 *  browser's HTTP client has no timeout of its own. */
private const val TRACK_READ_TIMEOUT_MS = 15_000L

private const val MILLIS_PER_SECOND = 1_000L

/**
 * Production [Director] implementation.
 *
 * ### Model / reduce / effects
 * All playback state lives in a single immutable [Model] (the public [ChipboxPlaybackState] plus
 * the internal bookkeeping the state machine needs — session, setlist, failure streak, render
 * watermark). Generator and speaker events are merged into one stream and fed through pure
 * `reduce(model, event)` functions that return `(nextModel, effects)`: the next model and a list
 * of [Effect]s describing the I/O to perform (start/stop a track, switch the speaker, arm the
 * watchdog, emit metadata, …). [commit] publishes the new model; [apply] performs the effects in
 * order. Reducers issue no I/O and launch nothing themselves — which is what keeps track-advance
 * readable as data (`TrackChange` is "last → ENDING + stop, else → advance + start track") and
 * makes them unit-testable by asserting the returned effect list.
 *
 * Transport methods ([play], [pause], [seek], [skipForward], …) are imperative entry points: they
 * update the model and call the generator/speaker directly, since they're driven by the UI rather
 * than the event stream.
 *
 * Setlist resolution is driven by [Session.type]: each scope (`GAME`, `ARTIST`, `PLATFORM`,
 * `ALL_TRACKS`, `FAVORITES`, `PLAYLIST`) pulls its track ids from the matching repository;
 * `SETLIST` replays an explicit list and `SINGLE_TRACK` plays its one `contentId`.
 *
 * ### Pausing
 * Only the user's play, or regained focus after a focus-loss pause, leaves [PlayerState.PAUSED].
 * Reducers carry PAUSED through a track load, end or failure.
 *
 * ### Threading
 * [dispatcher] must be single-threaded: the graphs pass
 * `SageDispatchers.computation.limitedParallelism(1)`. That keeps plain reads and writes of [model]
 * safe, but not whole steps: seeking or stopping the speaker suspends. So everything that
 * changes the model or drives the pipeline holds [pipeline] for its whole duration ([inTurn]), and
 * requests take effect one after another, in the order they were made.
 *
 * Only closing the generator's source happens outside the lock, since a sleeping network drive or a
 * busy browser worker can take seconds over it, and a pause or stop must not wait for that. The model
 * moves to the new track at once; the generator starts it when the old source is closed ([handOver]).
 *
 * Reading the library can take arbitrarily long, so it never happens under the lock, nor in the one
 * coroutine that handles events: an unhandled event soon leaves the speaker waiting to report the
 * next, which is silence. A list is read by the request that needs it, and used only if [cutOver]
 * hasn't moved since. A track is read by a job of its own ([Effect.ReadTrack]), which reports back as
 * an event ([Input.TrackRead]); only the last one asked for counts.
 *
 * Tests inject a single-threaded test dispatcher, which models the same guarantee.
 *
 * @param stallClockMs the monotonic millisecond clock the stall watchdog measures its deadline on;
 *   it must share a time base with [dispatcher]'s `delay`, so a test with a test dispatcher passes
 *   its scheduler's `currentTime`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RealDirector(
    private val generator: Generator,
    private val speaker: Speaker,
    private val repository: Repository,
    playlistsRepository: PlaylistsRepository,
    favoritesRepository: FavoritesRepository,
    private val settingsManager: ChipboxSettingsManager,
    private val hatchet: Hatchet,
    dispatcher: CoroutineDispatcher,
    stallClockMs: () -> Long = StallWatchdog.monotonicClock(),
) : Director {
    private val directorScope = CoroutineScope(SupervisorJob() + dispatcher)

    private val setlistReader =
        SetlistReader(repository, playlistsRepository, favoritesRepository, settingsManager, hatchet)

    fun release() {
        directorScope.cancel()
    }

    /** The complete state of the playback machine. [playback] is the public, UI-facing slice; the
     *  rest is internal bookkeeping the reducers thread through so they stay pure. Visible to tests
     *  so reducers can be exercised directly by asserting the returned (model, effects). */
    internal data class Model(
        val playback: ChipboxPlaybackState,
        val session: Session?,
        val setlist: List<Long>?,
        /** Per-slot identities, parallel to [setlist] (same size/order). Minted when a setlist is
         *  built and carried through reorder/removal so a slot keeps its identity independent of its
         *  position — the only way to tell duplicate track ids apart. Null exactly when [setlist] is. */
        val setlistSlotIds: List<Long>? = null,
        /** Slot id of the track the *speaker* is currently playing — the audible position, which
         *  trails [Session.currentPosition] (the generator/producer cursor that renders ahead). Set
         *  when playback is directed at a track (start/skip), advanced on the speaker's track-change.
         *  Drives the UI's "now playing" highlight so it matches what you hear, not what's buffering. */
        val audibleSlotId: Long? = null,
        /** Generator errors since the last successful audio emission; drives the give-up cutoff. */
        val consecutiveFailures: Int,
        /** Highest render watermark (ms) seen for the current track, so a render that's still
         *  advancing (healthy uncached seek) can be told apart from a wedged one. */
        val lastRenderProgressMs: Long,
        /** An offset (ms) to start the current track at, once there is a source to seek in and playback
         *  is wanted: the saved one of a restored session, or a seek made while paused or loading.
         *  Shown as the position meanwhile. Cleared when it's sought to or the track is left. */
        val pendingResumeMs: Long? = null,
        /** Play from [pendingResumeMs] as soon as the track has loaded. While it's false, an offset
         *  means "loaded, paused, waiting for the user to press play", and the track loads into
         *  PAUSED. */
        val resumeWhenLoaded: Boolean = false,
        /** Brought back from the last run and not played since. A track that fails to load must not
         *  move it on: the user would lose the place they left off at without having heard a thing. */
        val restored: Boolean = false,
        /** The generator has the current track open: it has produced, or the speaker has played,
         *  some of it. Until then there is nothing to seek in, and a seek would be lost. */
        val sourceLoaded: Boolean = false,
        /** How far the track the user last asked for has got before its first Loading event. */
        val startStage: StartStage = StartStage.NONE,
        /** True while PAUSED only because audio focus was lost, so regaining it may resume. A pause
         *  the user asked for, before or during the focus loss, is never undone by focus. */
        val pausedForFocus: Boolean = false,
        /** The last track is fully rendered and the generator stopped: only what's buffered is left
         *  to play. Lets a pause in that tail resume it, instead of waiting on a stopped generator. */
        val renderFinished: Boolean = false,
        /** Where the current track will be heard from (ms), until it is. Set when the speaker is cut
         *  over or sought: its play head, and its track changes, still belong to what it played
         *  before. Null when there was no audio to cut over from. */
        val unheardFromMs: Long? = null,
    )

    /** See [Model.startStage]. */
    internal enum class StartStage {
        /** Nothing is being started. */
        NONE,

        /** A session was asked for; its list of tracks is being read. */
        RESOLVING,

        /** The generator was given the track; its Loading hasn't been handled yet. */
        LOADING,
    }

    private var model = Model(
        playback = ChipboxPlaybackState(
            state = PlayerState.IDLE,
            position = 0L,
            generatorProducedMs = 0L,
            playbackSpeed = 1.0f,
            skipForwardAllowed = false,
            error = null,
        ),
        session = null,
        setlist = null,
        consecutiveFailures = 0,
        lastRenderProgressMs = 0L,
    )

    /** The I/O a reducer asks for. Reducers return these instead of performing them, so they stay
     *  pure and [apply] can run the sequence in order on the consumer. Visible to tests. */
    internal sealed interface Effect {
        data class StartTrack(val trackId: Long) : Effect
        data object StopGenerator : Effect
        data object StopSpeaker : Effect
        data object SpeakerPlay : Effect
        data class SwitchSpeaker(val trackId: Long) : Effect
        data class Seek(val positionMs: Long) : Effect
        data object ArmWatchdog : Effect
        data object CancelWatchdog : Effect
        data class EmitMetadata(val track: Track) : Effect
        data class PublishError(val error: PlaybackError, val trackId: Long?) : Effect

        /** Read [trackId]'s details to show them; [reduceTrackRead] gets the answer. */
        data class ReadTrack(val trackId: Long) : Effect
    }

    private fun Model.with(vararg effects: Effect): Pair<Model, List<Effect>> = this to effects.asList()

    /** The [STALL_TIMEOUT_MS] timer. Re-armed on every progress signal (audio produced, or the
     *  render watermark advancing); fires only if the generator goes silent for the whole window
     *  while audio is meant to be flowing. Disarmed while paused, stopped, ending or idle. A re-arm
     *  only moves its deadline, so the per-buffer progress signals launch and cancel nothing. */
    private val stallWatchdog = StallWatchdog(
        scope = directorScope,
        timeoutMs = STALL_TIMEOUT_MS,
        nowMs = stallClockMs,
        onStall = ::reportStall,
    )

    // Monotonic source of [Model.setlistSlotIds] values. Only ever incremented, so a slot id is
    // unique for the director's lifetime and never reused — duplicate track ids get distinct slots.
    private var nextSlotId = 0L

    // Held for the whole of anything that changes the model or drives the generator or speaker, so none
    // of it can land in the middle of something else. Fair, so waiting requests keep their order. Start
    // a track only through [handOver], or on a generator that has just finished one: it queues a single
    // track, and waits for room for a second.
    private val pipeline = Mutex()

    // Counts the times playback was directed somewhere else (start, stop, restart, jump). Work that
    // began under an older value was overtaken and must not touch the pipeline any more.
    private var cutOver = 0

    // The generator closing the source it had open, and the track that starts once it has.
    private var stopping: Job? = null
    private var starting: Job? = null

    // The number of the render under way, which its events are tagged with. Null from when the generator
    // is told to stop, or a track is waiting to start, until it is started: what it reports meanwhile is
    // about a track being left. Tracks that follow on naturally are the same render.
    private var liveRender: Int? = 0
    private var renders = 0

    // Counts the times the speaker was cut over or stopped. What it reported before is about what it
    // played before.
    private var outputs = 0

    // The read of the track last asked to be shown, and its number. Replaced by the next one, and
    // dropped when playback is directed elsewhere.
    private var trackRead: Job? = null
    private var trackReads = 0

    // Counts the shuffle settings asked for, so that only the latest one is applied.
    private var shuffleChanges = 0

    private fun mintSlotIds(count: Int): List<Long> = List(count) { nextSlotId++ }

    // Zips the parallel setlist/slot-id lists into the public [SetlistEntry] view, marking the
    // audible slot active. Empty whenever there is no live setlist.
    private fun Model.setlistEntries(): List<SetlistEntry> {
        val ids = setlist ?: return emptyList()
        val slots = setlistSlotIds ?: return emptyList()
        return ids.mapIndexed { index, trackId ->
            SetlistEntry(
                slotId = slots[index],
                trackId = trackId,
                active = slots[index] == audibleSlotId,
            )
        }
    }

    // The audible slot after the speaker crosses into [reportedTrackId]. If the slot we already
    // consider audible plays that track (e.g. start/skip just set it, and the speaker is confirming),
    // keep it; otherwise advance to the next slot in play order whose track matches — searching
    // forward with wrap so repeat-all wraps (and duplicate track ids) resolve to the right copy.
    private fun Model.nextAudibleSlot(reportedTrackId: Long): Long? {
        val ids = setlist ?: return audibleSlotId
        val slots = setlistSlotIds ?: return audibleSlotId
        val currentIndex = audibleSlotId?.let { slots.indexOf(it) } ?: -1
        if (currentIndex >= 0 && ids[currentIndex] == reportedTrackId) return audibleSlotId
        val nextIndex = (1..ids.size)
            .map { (currentIndex + it).mod(ids.size) }
            .firstOrNull { ids[it] == reportedTrackId }
        return nextIndex?.let { slots[it] } ?: audibleSlotId
    }

    // replay = 1 so late subscribers (e.g. a screen opened mid-playback) immediately
    // receive the current track / state instead of waiting for the next change.
    private val metadataStateMutable = MutableSharedFlow<Track?>(replay = 1)

    private val playbackStateMutable = MutableSharedFlow<ChipboxPlaybackState>(replay = 1)

    // replay = 1 so a debug screen opened mid-playback receives the active session immediately.
    private val sessionStateMutable = MutableSharedFlow<Session?>(replay = 1)

    // replay = 1 so the setlist screen opened mid-playback receives the current queue immediately.
    private val setlistStateMutable = MutableSharedFlow<List<SetlistEntry>>(replay = 1)

    // No replay: the error log is for errors that happen while a screen is watching, not a
    // backlog replayed to late subscribers. DROP_OLDEST keeps a burst of rapid failures flowing.
    private val errorEventsMutable = MutableSharedFlow<PlayerErrorEvent>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    // What the director's own jobs have to report: the stall watchdog's synthetic generator Error, and
    // tracks that were read. They go through here rather than touching the model directly, so they join
    // the same single-consumer pipeline and can't race it.
    private val internalInputs = MutableSharedFlow<Input>(extraBufferCapacity = 4)

    /** An event to handle. */
    private sealed interface Input {
        /** From the generator, with the [liveRender] it was reported under. */
        data class Gen(val event: GeneratorEvent, val render: Int?) : Input

        /** From the speaker, with the [cutOver] and [outputs] it was reported under. */
        data class Spk(val event: SpeakerEvent, val cut: Int, val output: Int) : Input

        /** Read number [number] is done; [track] is null when it failed. */
        data class TrackRead(val track: Track?, val number: Int) : Input
    }

    init {
        // Seed each replay buffer so a subscriber that attaches before any playback has
        // happened gets a meaningful "nothing playing" emission instead of hanging on an
        // empty flow.
        metadataStateMutable.tryEmit(null)
        playbackStateMutable.tryEmit(model.playback)
        sessionStateMutable.tryEmit(null)
        setlistStateMutable.tryEmit(emptyList())

        // One consumer for both event sources (plus the watchdog's internal events), so events are
        // processed strictly one at a time and never interleave on the model. Two equal events in a row
        // are two occurrences, not a repeat to drop: a track loaded again after its first load failed
        // reports the same Loading. Each event is tagged as it arrives, so the queue behind the tagging
        // has no limit: with one, a full queue would leave events waiting to be tagged as something later.
        directorScope.launch {
            merge(
                generator.events().map { Input.Gen(it, liveRender) },
                speaker.events().map { Input.Spk(it, cutOver, outputs) },
                internalInputs,
            ).buffer(Channel.UNLIMITED).collect(::process)
        }

        // Bridge the two audio toggles from settings to the speaker's VolumeProcessor. The director
        // is the natural place for this: it already holds both the speaker and the settings manager,
        // so neither has to depend on the other. Each collector emits the persisted value on
        // subscription, configuring the speaker before playback starts, then on every change.
        directorScope.launch {
            settingsManager.getVolumeNormalizationEnabled().collect(speaker::setNormalizationEnabled)
        }
        directorScope.launch {
            settingsManager.getFadeInEnabled().collect(speaker::setFadeInEnabled)
        }
    }

    /** Run [block] once everything asked for before it is done, and before anything asked for after. */
    private fun inTurn(block: suspend () -> Unit) {
        directorScope.launch { pipeline.withLock { block() } }
    }

    private suspend fun process(input: Input) = pipeline.withLock {
        when {
            input is Input.Spk && input.event is SpeakerEvent.Error && input.isFromOldOutput() -> resetOutput()
            !input.isOvertaken() -> handle(input)
        }
    }

    private suspend fun handle(input: Input) {
        val before = model.playback.state
        val (nextModel, effects) = when (input) {
            is Input.Gen -> reduce(model, input.event)

            is Input.Spk -> reduce(model, input.event)

            is Input.TrackRead -> {
                trackRead = null
                reduceTrackRead(model, input.track)
            }
        }
        commit(nextModel)
        apply(effects)
        traceTransition(input, before, model.playback.state, effects)
    }

    /** Whether playback was directed elsewhere since this was reported, so that it is about a track
     *  or session that is no longer the current one. */
    private fun Input.isOvertaken(): Boolean = when (this) {
        is Input.Gen -> render == null || render != liveRender

        // A failed output is the next track's too, unless that gets a fresh one; see [isFromOldOutput].
        is Input.Spk -> output != outputs || (cut != cutOver && event !is SpeakerEvent.Error)

        is Input.TrackRead -> number != trackReads
    }

    /** Whether the speaker reported this before it was cut over, or is about to be: the track on its way
     *  isn't what it is about. */
    private fun Input.Spk.isFromOldOutput(): Boolean = output != outputs || starting?.isActive == true

    /** The output failed on a track that has since been left. Stopping it lets the next track open a
     *  fresh one, as play would after an error. */
    private suspend fun resetOutput() {
        hatchet.w("The audio output failed on the track before this one; resetting it.")
        stopSpeaker()
        val hasOutput = starting?.isActive != true && model.pendingResumeMs == null
        // The track is already being played through it, so it has to be cut over again.
        val trackId = currentTrackId(model)
        if (hasOutput && trackId != null && model.playback.state.hasActiveAudio()) switchSpeaker(trackId)
    }

    /**
     * One debug line per processed event: the event, the player-state transition, and the effects
     * the reducer decided to run — the director's orchestration view, to correlate against the
     * generator's and speaker's own logs. Skips the per-buffer heartbeats (an Emitting/Rendering
     * that neither moved the state nor issued anything beyond (re)arming the watchdog) so the trace
     * stays signal rather than spam.
     */
    private fun traceTransition(
        input: Input,
        before: PlayerState,
        after: PlayerState,
        effects: List<Effect>,
    ) {
        val onlyWatchdog = effects.all { it == Effect.ArmWatchdog || it == Effect.CancelWatchdog }
        if (before == after && onlyWatchdog) return
        val event = when (input) {
            is Input.Gen -> input.event
            is Input.Spk -> input.event
            is Input.TrackRead -> "TrackRead(${input.track?.id})"
        }
        hatchet.d("reduce($event): $before -> $after; effects=${effects.map { it.label() }}")
    }

    /** Compact log label — keeps [Effect.EmitMetadata] from dumping a whole [Track] into the line. */
    private fun Effect.label(): String = when (this) {
        is Effect.StartTrack -> "StartTrack($trackId)"
        Effect.StopGenerator -> "StopGenerator"
        Effect.StopSpeaker -> "StopSpeaker"
        Effect.SpeakerPlay -> "SpeakerPlay"
        is Effect.SwitchSpeaker -> "SwitchSpeaker($trackId)"
        is Effect.Seek -> "Seek($positionMs)"
        Effect.ArmWatchdog -> "ArmWatchdog"
        Effect.CancelWatchdog -> "CancelWatchdog"
        is Effect.EmitMetadata -> "EmitMetadata(${track.id})"
        is Effect.PublishError -> "PublishError"
        is Effect.ReadTrack -> "ReadTrack($trackId)"
    }

    /** Publish [next] as the live model: stamp the speaker's position onto the playback slice (so
     *  pause/resume and track-change reports anchor the notification's progress bar to actual
     *  played audio), derive whether skip-forward has somewhere to go (so no change to the session or
     *  the setlist can leave the button behind), and re-emit the playback (and, when it changed, the
     *  session). */
    private fun commit(next: Model) {
        val sessionChanged = model.session != next.session
        // Re-publish the setlist when its order/membership changes OR when the audible slot moves,
        // since `active` (the audible slot) is part of the published view. Compare the cheap raw
        // inputs (often the same instance) rather than rebuilding entries on every commit.
        val setlistChanged = model.setlist != next.setlist ||
            model.setlistSlotIds != next.setlistSlotIds ||
            model.audibleSlotId != next.audibleSlotId
        // Until the speaker plays from an offset, or from the track it was cut over to, its play head
        // is somewhere else.
        val position = next.pendingResumeMs ?: next.unheardFromMs ?: speaker.currentPositionMs()
        val stampedPlayback = next.playback.copy(
            position = position,
            skipForwardAllowed = next.skipForwardAllowed(),
        )
        model = next.copy(playback = stampedPlayback)
        directorScope.launch { playbackStateMutable.emit(stampedPlayback) }
        if (sessionChanged) {
            directorScope.launch { sessionStateMutable.emit(next.session) }
        }
        if (setlistChanged) {
            val entries = next.setlistEntries()
            directorScope.launch { setlistStateMutable.emit(entries) }
        }
    }

    // PublishError is launched rather than awaited: attributing the error reads the track, which on
    // the web is a request that can hang, and neither the effects after it nor later events may wait
    // for that. EmitMetadata is launched as every other state is ([commit]): a slow subscriber must
    // not hold up the pipeline.
    private suspend fun apply(effects: List<Effect>) {
        effects.forEach { effect ->
            when (effect) {
                is Effect.StartTrack -> startTrack(effect.trackId, effects)
                is Effect.SwitchSpeaker -> Unit
                Effect.StopGenerator -> stopGenerator()
                Effect.StopSpeaker -> stopSpeaker()
                Effect.SpeakerPlay -> speaker.play()
                is Effect.Seek -> seekPipeline(effect.positionMs)
                Effect.ArmWatchdog -> armStallWatchdog()
                Effect.CancelWatchdog -> cancelStallWatchdog()
                is Effect.EmitMetadata -> directorScope.launch { metadataStateMutable.emit(effect.track) }
                is Effect.PublishError -> directorScope.launch { publishError(effect.error, effect.trackId) }
                is Effect.ReadTrack -> readTrack(effect.trackId)
            }
        }
    }

    /** Start the track a reducer asked for among [effects]. One that follows a stop has to wait for it,
     *  and takes the speaker with it. */
    private suspend fun startTrack(trackId: Long, effects: List<Effect>) {
        if (Effect.StopGenerator in effects) {
            handOver(switchSpeaker = effects.any { it is Effect.SwitchSpeaker })
        } else {
            generator.startTrack(trackId)
        }
    }

    /** Drop whatever is under way for the track or session being left, and whatever it still reports. */
    private fun leaveBehind() {
        cutOver++
        starting?.cancel()
        trackRead?.cancel()
        trackReads++
    }

    /** Tell the generator to stop, without waiting for it to close its source. */
    private fun stopGenerator() {
        starting?.cancel()
        liveRender = null
        // Nothing starts while an earlier stop is under way, so that one will do.
        if (stopping?.isActive == true) return
        stopping = directorScope.launch(start = CoroutineStart.UNDISPATCHED) { generator.stop() }
    }

    /**
     * Send the generator to the model's current track once the source it has open is closed, and then,
     * with [switchSpeaker], the speaker. The model must already be on that track. Until then the user can
     * still pause it, stop it, edit the queue around it or pick another; only the last one picked loads.
     */
    private fun handOver(switchSpeaker: Boolean) {
        leaveBehind()
        liveRender = null
        starting = directorScope.launch(start = CoroutineStart.UNDISPATCHED) {
            stopping?.join()
            // Let what the old render reported up to its end arrive first, and be tagged as its own.
            yield()
            pipeline.withLock {
                val trackId = currentTrackId(model) ?: return@withLock
                liveRender = ++renders
                generator.startTrack(trackId)
                if (switchSpeaker) switchSpeaker(trackId)
            }
        }
    }

    override fun request(request: SessionRequest) {
        when (request) {
            // Play-starting requests unlock the sink synchronously, inside the user's gesture
            // handler. Everything below hops onto directorScope and runs after this call returns;
            // Safari needs the AudioContext created/resumed before that (see
            // [Speaker.prepareForPlayback]). No-op for device sinks.
            is SessionRequest.Start -> {
                speaker.prepareForPlayback()
                start(request.session)
            }

            is SessionRequest.StartSetlist -> {
                speaker.prepareForPlayback()
                with(request) { start(setlist, startingPosition, sourceName, shuffled) }
            }

            SessionRequest.Play -> {
                speaker.prepareForPlayback()
                play()
            }

            is SessionRequest.PlayPosition -> {
                speaker.prepareForPlayback()
                playPosition(request.position)
            }

            is SessionRequest.Restore -> restore(request.session, request.positionMs)

            SessionRequest.Pause -> pause(forFocus = false)

            SessionRequest.Stop -> stop()

            is SessionRequest.Seek -> seek(request.positionMs)

            SessionRequest.SkipForward -> skipForward()

            SessionRequest.SkipBack -> skipBack()

            is SessionRequest.Reorder -> reorder(request.fromIndex, request.toIndex)

            is SessionRequest.RemoveTrack -> removeTrack(request.index)

            is SessionRequest.SetShuffled -> setShuffled(request.shuffled)

            is SessionRequest.SetRepeatMode -> setRepeatMode(request.mode)

            SessionRequest.PauseTemporarily -> pause(forFocus = true)

            SessionRequest.Duck -> duck()

            SessionRequest.ResumeFocus -> resumeFocus()

            is SessionRequest.SetVolume -> setVolume(request.scale)
        }
    }

    private fun start(session: Session) {
        directorScope.launch {
            var startedAs = 0
            var switchSpeaker = false
            pipeline.withLock {
                switchSpeaker = model.playback.state.hasActiveAudio()
                leaveCurrentSession()
                startedAs = cutOver
            }

            val trackIds = setlistReader.readTrackIds(session)

            pipeline.withLock {
                if (startedAs == cutOver) {
                    startFrom(session, trackIds.arranged(session, keep = session.startingTrackId), switchSpeaker)
                }
            }
        }
    }

    /** First half of [start]: leave what is playing for a session whose tracks are yet to be read. */
    private fun leaveCurrentSession() {
        // A fresh session must take over cleanly rather than queue behind whatever the
        // generator is currently doing. If we only queued the new track, a generator stuck
        // rendering a slow or silent track would hold it in its channel while the model (and
        // the stall watchdog) have already moved on — so the stuck track's eventual failure
        // gets misattributed to, and skips, the track the user just asked for. Unless this is a
        // cold start, abandon the in-flight render so the model and the generator stay in sync.
        val state = model.playback.state
        val isColdStart = state == PlayerState.IDLE && model.startStage == StartStage.NONE
        commit(
            model.copy(
                startStage = StartStage.RESOLVING,
                pausedForFocus = false,
                renderFinished = false,
                // Asking for a session is asking to play: leave the old one's PAUSED now, so a
                // pause that comes while the list is read is a new one, and holds.
                playback = model.playback.copy(
                    state = when (state) {
                        PlayerState.PAUSED, PlayerState.ENDING -> PlayerState.BUFFERING
                        else -> state
                    },
                    error = null,
                ),
            ),
        )
        cancelStallWatchdog()
        leaveBehind()
        if (!isColdStart) stopGenerator()
    }

    /** Second half of [start]: take over with [setlist], now that it's been read. [switchSpeaker] is
     *  whether the outgoing session's audio may still be queued. */
    private suspend fun startFrom(session: Session, setlist: List<Long>, switchSpeaker: Boolean) {
        val firstTrackId = when {
            // Nothing was found to play, or the list couldn't be read.
            setlist.isEmpty() -> null

            session.startingTrackId != null -> session.startingTrackId

            session.currentPosition != null -> setlist.getOrNull(session.currentPosition!!)

            session.startingPosition != null -> setlist.getOrNull(session.startingPosition!!)

            // SINGLE_TRACK is a self-contained "play this one track" session — contentId is
            // already the track id, no position hint needed from the caller. Default to
            // position 0 so the rest of the start flow has a valid index into the 1-item setlist.
            session.type == SessionType.SINGLE_TRACK -> session.contentId

            else -> null
        }
        if (firstTrackId == null) {
            failStart(session, stopSpeaker = switchSpeaker)
            return
        }

        // A caller that names both a track and a position means the track: its list may have been
        // read before the library changed, or be ordered differently.
        val startingPosition = session.startingPosition?.takeIf { setlist.getOrNull(it) == firstTrackId }
            ?: setlist.indexOf(firstTrackId)
        commit(
            model.copy(
                session = session,
                setlist = setlist,
                setlistSlotIds = mintSlotIds(setlist.size),
                consecutiveFailures = 0,
                startStage = StartStage.LOADING,
                // The audio output may have failed while the list was read; this is a fresh attempt.
                playback = model.playback.copy(error = null),
            ).cutTo(startingPosition),
        )
        // Cut the speaker over to the new track, discarding any audio still queued from
        // the outgoing session and restarting the consume loop on the new track.
        // Skipped on a cold start, where the consume loop isn't running and the buffer
        // manager isn't initialised until the generator's first setSampleRate lands.
        handOver(switchSpeaker)
    }

    /** End a [start] that found nothing to play in an error. The outgoing session stays loaded, so
     *  play restarts its track. The error names no track: the outgoing one didn't cause it. */
    private suspend fun failStart(session: Session, stopSpeaker: Boolean) {
        val error = PlaybackError(
            PlaybackErrorReason.NO_TRACK_TO_PLAY,
            "No track to play for ${session.type} ${session.contentId}.",
        )
        hatchet.e("Error: ${error.detail}")
        commit(model.failed(error))
        publishError(error, trackId = null)
        if (stopSpeaker) stopSpeaker()
    }

    /**
     * This model with playback directed at [position] in its setlist: that track is both what the
     * generator renders and what is heard next, so the audible slot moves with it immediately (no
     * waiting on a speaker track-change). A restore offset or a finished render belonged to the
     * track being left.
     */
    private fun Model.cutTo(position: Int): Model = copy(
        session = session?.copy(currentPosition = position),
        audibleSlotId = setlistSlotIds?.getOrNull(position),
        pendingResumeMs = null,
        resumeWhenLoaded = false,
        restored = false,
        sourceLoaded = false,
        renderFinished = false,
        unheardFromMs = 0L.takeIf { playback.state.hasActiveAudio() },
    )

    private suspend fun stopSpeaker() {
        speaker.stop()
        outputs++
    }

    /** Cut the speaker over to [trackId]. A switch restarts the consume loop, so a paused session has to
     *  pause it again. */
    private suspend fun switchSpeaker(trackId: Long) {
        // Let what it has reported so far arrive first, and be tagged as the old output's.
        yield()
        speaker.switchTo(trackId)
        outputs++
        if (model.playback.state == PlayerState.PAUSED) speaker.pause()
    }

    private fun restore(session: Session, positionMs: Long) {
        directorScope.launch {
            if (!canRestore()) {
                hatchet.i("restore: a session is already playing or loading; ignoring.")
                return@launch
            }
            val restoredAs = cutOver

            // A restored session carries its exact saved order in explicitSetlist (the persister
            // captured the live setlist). Replay it literally — no re-resolve, no re-shuffle — so
            // resume is faithful (incl. shuffled and user-modified setlists). Only a session with
            // no saved order (legacy snapshot / game/artist) falls back to resolving from contentId.
            val setlistForSession = session.explicitSetlist?.takeIf { it.isNotEmpty() }
                ?: setlistReader.readTrackIds(session).arranged(session, keep = session.startingTrackId)

            pipeline.withLock {
                if (restoredAs != cutOver || !canRestore()) {
                    hatchet.i("restore: overtaken by a newer request; ignoring.")
                } else {
                    restoreFrom(session, setlistForSession, positionMs)
                }
            }
        }
    }

    /** Second half of [restore]: load the saved track of [setlist], paused. */
    private fun restoreFrom(session: Session, setlist: List<Long>, positionMs: Long) {
        if (setlist.isEmpty()) {
            hatchet.w("restore: session resolved to an empty setlist; nothing to restore.")
            return
        }

        // Mirror start()'s starting-track resolution.
        val firstTrackId = when {
            session.startingTrackId != null -> session.startingTrackId
            session.currentPosition != null -> setlist.getOrNull(session.currentPosition!!)
            session.startingPosition != null -> setlist.getOrNull(session.startingPosition!!)
            session.type == SessionType.SINGLE_TRACK -> session.contentId
            else -> null
        }
        val startingPosition = setlist.indexOf(firstTrackId)
        if (firstTrackId == null || startingPosition < 0) {
            hatchet.w("restore: could not resolve a track to restore; ignoring.")
            return
        }

        // Record the saved offset so the track loads into PAUSED (see reduceGeneratorLoading) and
        // the first play() seeks there.
        commit(
            model.copy(
                session = session,
                setlist = setlist,
                setlistSlotIds = mintSlotIds(setlist.size),
                consecutiveFailures = 0,
                startStage = StartStage.LOADING,
            )
                .cutTo(startingPosition)
                .copy(pendingResumeMs = positionMs.coerceAtLeast(0L), restored = true)
                // Not STOPPED any more, where it was: that means there is nothing to come back to.
                .inState(PlayerState.IDLE),
        )
        handOver(switchSpeaker = false)
    }

    /** A restore brings the last session back when there is none. It never replaces one the user has
     *  since started, whether that was already playing when the restore arrived or was asked for
     *  while the restore's list was being read. */
    private fun canRestore(): Boolean {
        val state = model.playback.state
        return (state == PlayerState.IDLE || state == PlayerState.STOPPED) && model.startStage == StartStage.NONE
    }

    private fun PlayerState.hasActiveAudio(): Boolean = when (this) {
        PlayerState.PLAYING, PlayerState.BUFFERING, PlayerState.PAUSED, PlayerState.ENDING -> true
        PlayerState.IDLE, PlayerState.STOPPED, PlayerState.ERROR -> false
    }

    /** States where the generator is expected to be feeding audio, so a gap in its output is a
     *  fault worth a stall guard. PAUSED/STOPPED/ENDING/ERROR/IDLE expect silence, so the guard
     *  stays off there. */
    private fun PlayerState.expectsAudioFlow(): Boolean =
        this == PlayerState.PLAYING || this == PlayerState.BUFFERING

    private fun start(
        setlist: List<Long>,
        startingPosition: Int,
        sourceName: String?,
        shuffled: Boolean,
    ) {
        start(
            Session(
                type = SessionType.SETLIST,
                contentId = 0L,
                explicitSetlist = setlist,
                sourceName = sourceName,
                startingPosition = startingPosition,
                shuffled = shuffled,
            )
        )
    }

    private fun play() {
        inTurn {
            val state = model.playback.state
            val isTornDown = state == PlayerState.STOPPED || state == PlayerState.ERROR
            val isStarting = model.startStage != StartStage.NONE
            when {
                state == PlayerState.PAUSED -> resume()

                // A restored session still loading, on its way to PAUSED.
                isStarting && model.isHeld() -> resume()

                // A finished setlist ends in STOPPED with the generator loop and speaker sink both
                // torn down, but the session/setlist still point at the last track the UI is
                // showing. There's nothing queued for a bare generator.play() to pick up — its loop
                // would just block on an empty channel forever — so re-issue the current track from
                // the top, matching the user's expectation that play restarts the track on screen.
                // A fatal error tears the loops down exactly the same way, and the Home/Now Playing
                // play gestures mean the same thing for it (the restart also clears the stale error).
                isTornDown && !isStarting -> restartCurrentTrack()

                // The track on its way starts the generator itself, and only a tail being played out
                // needs none. Starting one here could race the outgoing track's teardown and leave two
                // loops running.
                model.startStage == StartStage.RESOLVING || liveRender == null -> Unit

                else -> generator.play()
            }
        }
    }

    /** Leave PAUSED: on the user's play, or on focus coming back after a focus-loss pause. */
    private suspend fun resume() {
        val resumeMs = model.pendingResumeMs
        val resumed = model.copy(pausedForFocus = false, restored = false)
        when {
            // Rendering ahead while paused took the generator past the track the offset is in.
            // Before asking whether anything has loaded: that would be about the later track.
            resumeMs != null && model.isGeneratorPastAudible() -> {
                commit(resumed.inState(PlayerState.BUFFERING))
                reloadAudibleTrack(resumeMs)
            }

            // The track hasn't loaded yet, so there's nothing to resume or to seek in: wait for it as
            // if never paused. Its first buffer starts the speaker, at the offset if there is one.
            model.startStage != StartStage.NONE || (resumeMs != null && !model.sourceLoaded) -> {
                commit(resumed.copy(resumeWhenLoaded = true).inState(PlayerState.BUFFERING))
                armStallWatchdog()
            }

            // First play of a restored session (or after a paused seek): jump to the offset before
            // any audio is heard, resuming and seeking in one step.
            resumeMs != null -> {
                commit(resumed.soughtTo(resumeMs).inState(PlayerState.PLAYING))
                seekPipeline(resumeMs)
                armStallWatchdog()
            }

            // Only the tail is left. The generator is stopped, so no progress is expected from it
            // and the stall guard stays off, exactly as when ENDING was first reached.
            model.renderFinished -> {
                speaker.play()
                commit(resumed.inState(PlayerState.ENDING))
            }

            else -> {
                speaker.play()
                commit(resumed.inState(PlayerState.PLAYING))
                // A generator that is stopping, on its way to the next track, starts with that track.
                if (liveRender != null) generator.play()
                // Audio should resume flowing, so guard for a stall again until it does.
                armStallWatchdog()
            }
        }
    }

    /** Whether the current track is to load, and stay, paused: the user paused it, or it was restored
     *  and hasn't been played yet. */
    private fun Model.isHeld(): Boolean =
        playback.state == PlayerState.PAUSED || (pendingResumeMs != null && !resumeWhenLoaded)

    /** Whether the track failed before it could be played from its offset; play tries again from there. */
    private fun Model.failedBeforeOffset(): Boolean = hasEndedInError() && pendingResumeMs != null

    /** Whether the generator no longer has the track being heard: it is rendering a later one ahead,
     *  or has finished the last. Seeking takes loading the track again. */
    private fun Model.isGeneratorPastAudible(): Boolean = playback.state.hasActiveAudio() &&
        startStage == StartStage.NONE &&
        (renderFinished || audibleSlotId != currentSlotId(this))

    /** This model with its pending offset, if any, used up by a seek to [positionMs]. */
    private fun Model.soughtTo(positionMs: Long): Model =
        copy(pendingResumeMs = null, resumeWhenLoaded = false, unheardFromMs = positionMs)

    /** Move the open source to [positionMs], then the speaker: that drains what was already produced
     *  and starts the consume loop. */
    private suspend fun seekPipeline(positionMs: Long) {
        generator.seek(positionMs)
        speaker.seek()
    }

    private fun Model.inState(state: PlayerState): Model = copy(playback = playback.copy(state = state))

    /**
     * Reload and restart the track at the current setlist position, from the beginning unless it failed
     * before it could be played from an offset. Unlike a
     * paused resume there's nothing to un-pause — after a setlist completes or a fatal error the
     * generator and speaker have been torn down — so the track has to be queued afresh, which
     * re-spins both the generation and consume loops (and walks the state back through
     * BUFFERING -> PLAYING via the usual Loading/Emitting reducers). The state stays STOPPED/ERROR
     * until the restarted track's first Loading lands. No-op if there's no session to restart.
     */
    private fun restartCurrentTrack() {
        if (currentTrackId(model) == null) {
            hatchet.w("play() after STOPPED/ERROR but no current track to restart.")
            return
        }
        commit(
            model.copy(
                consecutiveFailures = 0,
                startStage = StartStage.LOADING,
                renderFinished = false,
                sourceLoaded = false,
                unheardFromMs = 0L,
                // A restart supersedes the error that ended the previous attempt: clear it up front
                // so the mini-player warning goes away as soon as the user taps play.
                playback = model.playback.copy(error = null),
                restored = false,
                // An offset the failed load never got to still holds, and this is the play it waits for.
                resumeWhenLoaded = model.pendingResumeMs != null,
            )
        )
        // Usually stopped already; a restore still loading, or a failure still tearing down, isn't.
        stopGenerator()
        handOver(switchSpeaker = false)
    }

    /** (Re)start the stall timer. Called on every progress signal while audio should be flowing,
     *  so a healthy stream — or a render-ahead wait that keeps advancing — perpetually pushes the
     *  deadline out and never trips. When it fires it feeds a synthetic generator error into the
     *  consumer, so a stall is handled by the same skip-or-stop policy as any other bad track. */
    private fun armStallWatchdog() {
        // Only guard while audio is meant to be flowing. After a pause the generator keeps emitting
        // for a moment as it drains its render-ahead buffer; those Emittings must not re-arm the
        // watchdog, or it fires partway through an intentional pause and "recovers" by skipping to
        // the next track. While a track is being read, a server that slow may not have given the
        // generator its file yet either, which isn't a stall. Nor is a generator still closing the track
        // before.
        val isGuarded = model.playback.state.expectsAudioFlow() && trackRead?.isActive != true && liveRender != null
        if (isGuarded) stallWatchdog.arm() else stallWatchdog.disarm()
    }

    private suspend fun reportStall() {
        hatchet.w(
            "Generator made no progress for $STALL_TIMEOUT_MS ms; " +
                "treating the current track as stalled."
        )
        val stall = GeneratorEvent.Error(
            "Playback stalled: no audio for ${STALL_TIMEOUT_MS / MILLIS_PER_SECOND} seconds.",
            PlaybackErrorReason.STALLED,
        )
        internalInputs.emit(Input.Gen(stall, liveRender))
    }

    /** Stop guarding for a stall (paused / stopped / ending / errored — anywhere audio isn't
     *  expected to flow, so silence is normal rather than a fault). */
    private fun cancelStallWatchdog() = stallWatchdog.disarm()

    /**
     * Pause until the user plays, or, [forFocus], until audio focus comes back.
     *
     * With nothing playing and nothing on its way there is nothing to pause: PAUSED would promise a
     * loaded track, and the next play would wait on a stopped generator instead of restarting it.
     */
    private fun pause(forFocus: Boolean) = inTurn {
        val state = model.playback.state
        if (!state.hasActiveAudio() && model.startStage == StartStage.NONE) return@inTurn
        // Losing focus doesn't turn a pause the user asked for into one that focus can undo.
        val pausedForFocus = forFocus && (state != PlayerState.PAUSED || model.pausedForFocus)
        // Paused audio is meant to be silent, so it isn't a stall; armStallWatchdog() won't re-arm
        // while paused. (The generator keeps running until its buffers back up, so it isn't stopped
        // here.)
        commit(model.copy(pausedForFocus = pausedForFocus).inState(PlayerState.PAUSED))
        cancelStallWatchdog()
        speaker.pause()
    }

    private fun stop() = inTurn {
        cancelStallWatchdog()
        leaveBehind()
        stopSpeaker()
        commit(
            model.copy(
                startStage = StartStage.NONE,
                pausedForFocus = false,
                renderFinished = false,
                // Play after a stop starts the track from the top.
                pendingResumeMs = null,
                resumeWhenLoaded = false,
                restored = false,
            ).inState(PlayerState.STOPPED),
        )
        stopGenerator()
    }

    private fun seek(positionMs: Long) {
        inTurn { seekTo(positionMs) }
    }

    private suspend fun seekTo(positionMs: Long) {
        val state = model.playback.state
        val isLoading = model.startStage != StartStage.NONE || state.hasActiveAudio()
        val offset = positionMs.coerceAtLeast(0L)
        when {
            model.startStage == StartStage.RESOLVING -> Unit

            model.isGeneratorPastAudible() -> reloadAudibleTrack(offset)

            // Seeking while paused must not resume playback, and before the track has loaded, or when
            // it failed to, there is nothing to seek in. Keep the target for when there is, or for the
            // next play().
            state == PlayerState.PAUSED || (isLoading && !model.sourceLoaded) || model.failedBeforeOffset() ->
                commit(model.copy(pendingResumeMs = offset, resumeWhenLoaded = !model.isHeld()))

            else -> {
                commit(model.soughtTo(offset))
                seekPipeline(offset)
            }
        }
    }

    /** Load the track being heard again, to continue it from [positionMs]. A paused session stays
     *  paused; otherwise the speaker is silent until the track can be played from there. */
    private suspend fun reloadAudibleTrack(positionMs: Long) {
        val position = model.setlistSlotIds?.indexOf(model.audibleSlotId)?.takeIf { it >= 0 }
            ?: model.session?.currentPosition
            ?: return
        val isPaused = model.playback.state == PlayerState.PAUSED
        cancelStallWatchdog()
        if (!isPaused) speaker.pause()
        commit(
            model.cutTo(position)
                .copy(
                    startStage = StartStage.LOADING,
                    pendingResumeMs = positionMs,
                    resumeWhenLoaded = !isPaused,
                    restored = model.restored,
                )
                .inState(if (isPaused) PlayerState.PAUSED else PlayerState.BUFFERING),
        )
        stopGenerator()
        handOver(switchSpeaker = false)
    }

    /** The session a skip moves within: none while another one's list is being read, since the skip
     *  would start the outgoing session up again. */
    private fun sessionToMoveIn(): Session? = model.session.takeIf { model.startStage != StartStage.RESOLVING }

    private fun skipForward() {
        inTurn {
            val session = sessionToMoveIn() ?: return@inTurn
            val setlist = model.setlist ?: return@inTurn
            val atLast = isLast(session, setlist)
            // Honour the same gate the UI is showing (skipForwardAllowed): at the end of the
            // setlist there's nowhere to go unless repeat-all is on, in which case we wrap to the top.
            if (atLast && !wrapsAtEnd(session, setlist)) return@inTurn

            val nextPosition = if (atLast) 0 else (session.currentPosition ?: -1) + 1
            hatchet.i("skipForward: advancing to position $nextPosition (state=${model.playback.state}).")
            switchToTrack(nextPosition)
        }
    }

    private fun skipBack() {
        inTurn {
            val session = sessionToMoveIn() ?: return@inTurn
            val setlist = model.setlist ?: return@inTurn
            val withinTrackPosition = model.playback.position
            val setlistPosition = session.currentPosition ?: 0

            if (withinTrackPosition > SKIP_BACK_THRESHOLD_MS || setlistPosition <= 0) {
                // Restart of the current track — no track change, so a plain in-track seek.
                seekTo(0L)
                return@inTurn
            }

            switchToTrack(setlistPosition - 1)
        }
    }

    /**
     * Cleanly switch the generator and speaker onto the track at [position] in the setlist, for a
     * user-initiated jump. Like [start]'s handoff, it abandons any in-flight render first — so a generator
     * stuck on a slow/silent track can't hold the new track in its channel while the model moves on,
     * which would misattribute the stuck track's failure to the jumped-to track — then cuts the
     * speaker over, discarding the outgoing track's queued audio.
     *
     * A paused session stays paused on the new track, unless [play] says the jump was itself a
     * request to play.
     */
    private fun switchToTrack(position: Int, play: Boolean = false) {
        cancelStallWatchdog()
        val state = model.playback.state
        val nextState = when {
            // The old track's tail is gone, so its running dry must not end the session.
            state == PlayerState.ENDING -> PlayerState.BUFFERING

            play && state == PlayerState.PAUSED -> PlayerState.BUFFERING

            else -> state
        }
        commit(
            model.cutTo(position)
                .copy(
                    startStage = StartStage.LOADING,
                    pausedForFocus = model.pausedForFocus && nextState == PlayerState.PAUSED,
                    restored = model.restored && nextState == PlayerState.PAUSED,
                )
                .inState(nextState),
        )
        stopGenerator()
        handOver(switchSpeaker = true)
    }

    private fun playPosition(position: Int) {
        inTurn {
            val session = sessionToMoveIn() ?: return@inTurn
            val setlist = model.setlist ?: return@inTurn
            if (position !in setlist.indices) return@inTurn
            // Tapping the already-playing track is a no-op rather than a disruptive restart.
            if (position == session.currentPosition) return@inTurn
            hatchet.i("playPosition: jumping to position $position (state=${model.playback.state}).")
            switchToTrack(position, play = true)
        }
    }

    private fun reorder(fromIndex: Int, toIndex: Int) {
        inTurn {
            val session = model.session ?: return@inTurn
            val setlist = model.setlist ?: return@inTurn
            val slotIds = model.setlistSlotIds ?: return@inTurn
            if (fromIndex !in setlist.indices || toIndex !in setlist.indices) return@inTurn
            if (fromIndex == toIndex) return@inTurn

            // Remember the playing *slot* (not its track id — duplicates would be ambiguous) so we
            // can keep it active wherever it lands.
            val playingSlotId = session.currentPosition?.let(slotIds::getOrNull)

            // Same move semantics as ReorderableScreen's local mirror: remove then insert at target.
            // The slot ids move in lockstep so each slot keeps its identity across the reorder.
            val newSetlist = setlist.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
            val newSlotIds = slotIds.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
            val newPosition = playingSlotId
                ?.let { id -> newSlotIds.indexOf(id).takeIf { it >= 0 } }
                ?: session.currentPosition

            // Order-only change: the playing track is untouched, so no generator/speaker switch.
            commit(
                model.copy(
                    setlist = newSetlist,
                    setlistSlotIds = newSlotIds,
                    session = session.copy(currentPosition = newPosition, modified = true),
                )
            )
        }
    }

    private fun removeTrack(index: Int) {
        inTurn {
            val session = model.session ?: return@inTurn
            val setlist = model.setlist ?: return@inTurn
            val slotIds = model.setlistSlotIds ?: return@inTurn
            if (index !in setlist.indices) return@inTurn
            // The playing track isn't removable (the UI hides the affordance); guard defensively so
            // a stale request can't tear the active track out from under playback.
            if (index == session.currentPosition) return@inTurn

            // Keep the playing slot active by locating it again (by slot id) after the removal.
            val playingSlotId = session.currentPosition?.let(slotIds::getOrNull)
            val newSetlist = setlist.toMutableList().apply { removeAt(index) }
            val newSlotIds = slotIds.toMutableList().apply { removeAt(index) }
            val updatedSession = session.copy(
                currentPosition = playingSlotId
                    ?.let { id -> newSlotIds.indexOf(id).takeIf { it >= 0 } }
                    ?: session.currentPosition,
                modified = true,
            )

            // The playing track is untouched, so no generator/speaker switch.
            commit(
                model.copy(
                    setlist = newSetlist,
                    setlistSlotIds = newSlotIds,
                    session = updatedSession,
                )
            )
        }
    }

    private fun setShuffled(shuffled: Boolean) {
        directorScope.launch {
            val change = ++shuffleChanges
            val session = model.session ?: return@launch
            if (session.shuffled == shuffled) return@launch

            // Read as the session will be, so the short-track filter follows the new setting.
            val changed = session.copy(shuffled = shuffled)
            val trackIds = setlistReader.readTrackIds(changed)

            // Reading the list can take a while. A later toggle replaces this one, and a session
            // started meanwhile isn't the one it was for.
            pipeline.withLock {
                if (change == shuffleChanges && model.session?.id == session.id) {
                    replaceQueue(trackIds.arranged(changed, keep = currentTrackId(model)), shuffled)
                }
            }
        }
    }

    /** Swap the queue for [setlist] under the track that is playing, which it contains. */
    private fun replaceQueue(setlist: List<Long>, shuffled: Boolean) {
        if (setlist.isEmpty()) {
            hatchet.w("setShuffled: nothing to play that way; keeping the queue as it is.")
            return
        }
        val newPosition = setlist.indexOf(currentTrackId(model)).coerceAtLeast(0)
        // The generator may already be on the next track while the end of this one is still heard.
        val audiblePosition = setlist.indexOf(audibleTrackId(model)).takeIf { it >= 0 } ?: newPosition

        // Shuffle re-resolves the whole queue, so these are genuinely new slots. Audio isn't
        // interrupted, so re-anchor the audible slot onto the still-playing track's new slot.
        val newSlotIds = mintSlotIds(setlist.size)
        commit(
            model.copy(
                setlist = setlist,
                setlistSlotIds = newSlotIds,
                audibleSlotId = newSlotIds[audiblePosition],
                session = model.session?.copy(shuffled = shuffled, currentPosition = newPosition),
            )
        )
    }

    private fun setRepeatMode(mode: RepeatMode) {
        inTurn {
            val session = model.session ?: return@inTurn
            if (session.repeatMode == mode) return@inTurn

            // Repeat is consulted lazily on the next track change, so this neither touches the
            // setlist nor interrupts the current track. The one immediate effect is on skip-forward:
            // repeat-all makes "next" available even on the last track (it wraps).
            commit(model.copy(session = session.copy(repeatMode = mode)))
        }
    }

    override fun metadataState() = metadataStateMutable.asSharedFlow()

    override fun playbackState() = playbackStateMutable.asSharedFlow()

    override fun sessionState() = sessionStateMutable.asSharedFlow()

    override fun setlistState() = setlistStateMutable.asSharedFlow()

    override fun errorEvents() = errorEventsMutable.asSharedFlow()

    /**
     * 🦆 Drop the speaker's output to 50% but keep playing — the OS only asked us to get out
     * of the way of a transient sound, not to stop.
     */
    private fun duck() {
        speaker.setDucked(true)
    }

    private fun resumeFocus() {
        inTurn {
            // Undo a duck() (no-op if we weren't ducked).
            speaker.setDucked(false)
            when {
                // Restart the consume loop if anything stopped it (no-op if it's already running).
                model.playback.state != PlayerState.PAUSED -> speaker.play()

                // Counterpart to a focus-loss pause. A pause the user asked for stays.
                model.pausedForFocus -> resume()
            }
        }
    }

    private fun setVolume(scale: Double) {
        speaker.setVolume(scale)
    }

    private fun isLast(session: Session, setlist: List<Long>): Boolean {
        val nextTrackPosition = (session.currentPosition ?: -1) + 1
        return nextTrackPosition >= setlist.size
    }

    /** True when the end of the setlist loops back to the start rather than stopping — i.e.
     *  repeat-all over a non-empty setlist. (Repeat-one restarts the current track in place and
     *  never reaches the end, so it doesn't "wrap" in this sense.) */
    private fun wrapsAtEnd(session: Session, setlist: List<Long>): Boolean =
        session.repeatMode == RepeatMode.ALL && setlist.isNotEmpty()

    /** Whether "skip forward" has somewhere to go: another track ahead, or a wrap to the top when
     *  repeat-all is on. The UI's enabled state; [skipForward] applies the same gate. */
    private fun Model.skipForwardAllowed(): Boolean =
        session != null && setlist != null && (!isLast(session, setlist) || wrapsAtEnd(session, setlist))

    /** Slot the generator is on, from the live setlist position; see [Model.audibleSlotId] for the
     *  one being heard. */
    private fun currentSlotId(m: Model): Long? =
        m.session?.currentPosition?.let { m.setlistSlotIds?.getOrNull(it) }

    /** Track id the director currently considers active, from the live setlist position.
     *  Null until a session + setlist are established. */
    private fun currentTrackId(m: Model): Long? {
        val position = m.session?.currentPosition ?: return null
        return m.setlist?.getOrNull(position)
    }

    /** The track being heard, or the one that will be next; see [Model.audibleSlotId]. */
    private fun audibleTrackId(m: Model): Long? {
        val index = m.setlistSlotIds?.indexOf(m.audibleSlotId) ?: return null
        return m.setlist?.getOrNull(index)
    }

    /** These tracks in [session]'s play order. [keep] is the track the session is on: a shuffled list
     *  keeps it whatever its length, and a list it has since left (an unfavorited track) does too. */
    private fun List<Long>.arranged(session: Session, keep: Long?): List<Long> {
        val missing = keep?.takeIf { isNotEmpty() && it !in this }
        return (this + listOfNotNull(missing)).let { if (session.shuffled) it.shuffled() else it }
    }

    // ---- generator-event reducers ----

    internal fun reduce(m: Model, event: GeneratorEvent): Pair<Model, List<Effect>> = when {
        isStale(m, event) -> m.with()
        else -> reduceCurrent(m, event)
    }

    /** Whether [event] is left over from a render the user has already moved on from. */
    private fun isStale(m: Model, event: GeneratorEvent): Boolean = when {
        m.hasEndedInError() -> true

        // The generator was stopped when the new session was asked for. Whatever it had already
        // reported must not start the outgoing session's next track, nor arm the stall guard.
        m.startStage == StartStage.RESOLVING -> true

        // The end of the outgoing track must not advance the session that replaced it.
        event is GeneratorEvent.TrackChange -> m.startStage != StartStage.NONE

        event is GeneratorEvent.Loading -> currentTrackId(m).let { it != null && it != event.trackId }

        else -> false
    }

    /** The first fatal error ends the session, and nothing is on its way since. The generator and the
     *  director both read each track, so one network failure can be reported twice; the second must
     *  not add an error, nor move on to a track the user didn't ask for. */
    private fun Model.hasEndedInError(): Boolean =
        playback.state == PlayerState.ERROR && startStage == StartStage.NONE

    private fun reduceCurrent(m: Model, event: GeneratorEvent): Pair<Model, List<Effect>> = when (event) {
        is GeneratorEvent.Error -> if (m.restored) reduceRestoredError(m, event) else reduceGeneratorError(m, event)
        is GeneratorEvent.Loading -> reduceGeneratorLoading(m, event)
        is GeneratorEvent.Emitting -> reduceGeneratorEmitting(m, event)
        is GeneratorEvent.Rendering -> reduceGeneratorRendering(m, event)
        GeneratorEvent.TrackChange -> reduceTrackChange(m)
    }

    /**
     * The generator is waiting on the writer to render past the play cursor (e.g. an uncached
     * seek). Treat an advancing watermark as liveness: re-arm the stall watchdog whenever
     * [GeneratorEvent.Rendering.cachedMs] climbs, and leave it running (counting down) when it
     * doesn't — so a wedged render trips the guard but a slow-but-progressing one never does.
     * Also surface the growing cache to the now-playing UI.
     */
    private fun reduceGeneratorRendering(
        m: Model,
        event: GeneratorEvent.Rendering,
    ): Pair<Model, List<Effect>> {
        val withCache = m.copy(playback = m.playback.copy(cachedMs = event.cachedMs))
        return if (event.cachedMs > m.lastRenderProgressMs) {
            withCache.copy(lastRenderProgressMs = event.cachedMs).with(Effect.ArmWatchdog)
        } else {
            withCache.with()
        }
    }

    private fun reduceGeneratorLoading(
        m: Model,
        event: GeneratorEvent.Loading,
    ): Pair<Model, List<Effect>> {
        val session = m.session
        val setlist = m.setlist
        if (session == null || setlist == null) {
            val error = invalidSessionError(session)
            hatchet.e("Error: ${error.detail} Unable to determine if next track available.")
            return m.failed(error).with(Effect.CancelWatchdog, Effect.PublishError(error, currentTrackId(m)))
        }

        // A new track is loading: we now expect audio, so start guarding for a stall and reset the
        // render-progress mark this track will be measured against.
        val armed = m.copy(lastRenderProgressMs = 0L, startStage = StartStage.NONE)

        // Already mid-playback (audio flowing) or mid-buffer (starved), or paused with the previous
        // track still to be heard: a track change is in flight. Don't force a state — the speaker
        // decides PLAYING vs BUFFERING by whether audio keeps flowing, and the now-playing metadata
        // updates when the new track's first buffer plays (SpeakerEvent.TrackChange). Just reset the
        // high-water mark and cache progress.
        if (m.isLoadingAhead()) {
            hatchet.i(
                "handleGeneratorLoading(track=${event.trackId}): " +
                    "track change while ${m.playback.state}; awaiting audio."
            )
            return armed.copy(
                playback = m.playback.copy(
                    generatorProducedMs = 0L,
                    cachedMs = 0L,
                ),
            ).with(Effect.ArmWatchdog)
        }

        // Nothing playing yet (cold start / resumed from a stopped-ish state): get this track's
        // metadata on screen and wait for the first buffer.

        // A session paused before this track loaded stays PAUSED: the load isn't the user's play.
        // A restored session loads straight to PAUSED and must NOT arm the stall watchdog: no audio
        // is meant to flow until the user hits play, so the silence here is expected, not a fault.
        // Arming it let the watchdog "recover" a deliberately-paused restore by skipping to — and
        // starting — the next track. The generator keeps producing in the background to pre-fill the
        // resume buffer; the first play() consumes pendingResumeMs as a seek. Landing PAUSED here
        // (rather than waiting for the first Emitting) also means the restore doesn't depend on the
        // generator producing a buffer, which it can't when a surviving-process buffer pool is stale.
        if (m.isHeld()) {
            hatchet.i(
                "handleGeneratorLoading(track=${event.trackId}): " +
                    "${m.playback.state} -> PAUSED (awaiting play)."
            )
            return armed.copy(
                playback = m.playback.copy(
                    state = PlayerState.PAUSED,
                    generatorProducedMs = 0L,
                    cachedMs = 0L,
                ),
            ).with(Effect.ReadTrack(event.trackId))
        }

        hatchet.i(
            "handleGeneratorLoading(track=${event.trackId}): " +
                "${m.playback.state} -> BUFFERING (reading metadata)."
        )
        return armed.copy(
            playback = m.playback.copy(
                state = PlayerState.BUFFERING,
                generatorProducedMs = 0L,
                cachedMs = 0L,
            ),
        ).with(Effect.ArmWatchdog, Effect.ReadTrack(event.trackId))
    }

    /** Whether a track now loading is behind audio still being heard (or resumed), so that the
     *  speaker reaching it, not its load, is what changes the state and the metadata. */
    private fun Model.isLoadingAhead(): Boolean = when (playback.state) {
        PlayerState.PLAYING -> true
        PlayerState.BUFFERING -> startStage == StartStage.NONE
        PlayerState.PAUSED -> audibleSlotId != currentSlotId(this)
        else -> false
    }

    private fun reduceGeneratorEmitting(
        m: Model,
        event: GeneratorEvent.Emitting,
    ): Pair<Model, List<Effect>> {
        // Ignore a straggler buffer from a track we've already skipped past: applying it would
        // rewind generatorProducedMs and clear the failure streak against audio the user is no
        // longer hearing. currentTrackId is null only before a setlist exists, where there's
        // nothing to skip past, so fall through.
        val currentTrackId = currentTrackId(m)
        if (currentTrackId != null && event.trackId != currentTrackId) {
            return m.with()
        }

        val loaded = m.copy(
            sourceLoaded = true,
            consecutiveFailures = 0,
            lastRenderProgressMs = maxOf(m.lastRenderProgressMs, event.cachedMs),
            playback = m.playback.copy(
                generatorProducedMs = event.producedMs,
                cachedMs = event.cachedMs,
            ),
        )
        val offset = m.pendingResumeMs
        when {
            // The user is waiting to hear the track from this offset, and now it can be sought to.
            offset != null && !m.isHeld() ->
                return loaded.soughtTo(offset).with(Effect.Seek(offset), Effect.ArmWatchdog)

            // Fallback for a restore that's somehow still BUFFERING when its first buffer arrives
            // (reduceGeneratorLoading now lands a restore in PAUSED up front). Land in PAUSED without
            // starting the speaker, so launch stays silent; the first play() uses the offset. Once
            // PAUSED, later Emittings fall through to the normal watermark update below (their
            // ArmWatchdog no-ops while paused).
            offset != null && m.playback.state == PlayerState.BUFFERING ->
                return loaded.inState(PlayerState.PAUSED).with(Effect.CancelWatchdog)
        }

        // The current track is producing audio — the failure streak is broken and the stall guard
        // resets (playback progressed). Track the watermark so a later render wait is measured
        // against the furthest point already rendered. If we were buffering, kick the speaker.
        val effects = buildList {
            if (m.playback.state == PlayerState.BUFFERING) add(Effect.SpeakerPlay)
            add(Effect.ArmWatchdog)
        }
        return loaded to effects
    }

    /**
     * The generator's current track ended. The session's [Session.repeatMode] decides what comes
     * next:
     *  - [RepeatMode.ONE] re-queues the same track (position unchanged), looping it indefinitely.
     *  - otherwise, with a track still to come, advance the setlist position and start it (the
     *    speaker rides into the next track's buffers on its own — no forced switch).
     *  - at the end of the setlist, [RepeatMode.ALL] wraps back to position 0; [RepeatMode.OFF]
     *    transitions to [PlayerState.ENDING] and stops the generator while the speaker plays out
     *    what's buffered ([reduceSpeakerBuffering] completes the session once it drains). A paused
     *    session stays PAUSED instead, and [resume] takes it to ENDING.
     */
    private fun reduceTrackChange(m: Model): Pair<Model, List<Effect>> {
        val session = m.session
        val setlist = m.setlist
        if (session == null || setlist == null) {
            val error = invalidSessionError(session)
            hatchet.e("Error: ${error.detail}")
            return m.failed(error).with(Effect.PublishError(error, currentTrackId(m)))
        }

        // Repeat-one: restart the current track in place, leaving the setlist position untouched.
        if (session.repeatMode == RepeatMode.ONE) {
            val trackId = currentTrackId(m)
            if (trackId != null) {
                hatchet.d("Track ended; repeat-one is on — restarting the current track.")
                return m.copy(sourceLoaded = false).with(Effect.StartTrack(trackId))
            }
            // No resolvable current track to repeat — fall through to normal advance/end handling.
        }

        return if (isLast(session, setlist)) {
            if (wrapsAtEnd(session, setlist)) {
                hatchet.d("End of setlist; repeat-all is on — wrapping back to the first track.")
                m.copy(session = session.copy(currentPosition = 0), sourceLoaded = false)
                    .with(Effect.StartTrack(setlist[0]))
            } else {
                hatchet.d("Generator requested next track, but no more exist.")
                val isPaused = m.playback.state == PlayerState.PAUSED
                m.copy(renderFinished = true)
                    .inState(if (isPaused) PlayerState.PAUSED else PlayerState.ENDING)
                    .with(Effect.CancelWatchdog, Effect.StopGenerator)
            }
        } else {
            val nextPosition = (session.currentPosition ?: -1) + 1
            m.copy(session = session.copy(currentPosition = nextPosition), sourceLoaded = false)
                .with(Effect.StartTrack(setlist[nextPosition]))
        }
    }

    /**
     * A generator error is treated as a bad track, not a fatal session error: log it and skip to
     * the next track in the setlist (dropping the failed track's queued audio and switching the
     * speaker over promptly). The generator is stopped before the relaunch so its self-terminating
     * loop can't race startTrack into an "Already looping" no-op. The session ends in ERROR when
     * there's nothing left to try: no setlist to recover within, the failed track was the last one,
     * or [MAX_CONSECUTIVE_FAILURES] tracks failed in a row with no audio in between (the streak
     * resets in [reduceGeneratorEmitting]). ERROR rather than STOPPED is deliberate — a failure
     * must not look like an ordinary end-of-setlist.
     */
    private fun reduceGeneratorError(
        m: Model,
        event: GeneratorEvent.Error,
    ): Pair<Model, List<Effect>> {
        val session = m.session
        val setlist = m.setlist
        val failedTrackId = currentTrackId(m)
        val trackError = PlaybackError(event.reason, event.message)

        if (session == null || setlist == null) {
            hatchet.e("Error: ${event.message}")
            return m.failed(trackError).with(
                Effect.CancelWatchdog,
                Effect.PublishError(trackError, failedTrackId),
                Effect.StopSpeaker,
                Effect.StopGenerator,
            )
        }

        val failures = m.consecutiveFailures + 1
        val withFailure = m.copy(consecutiveFailures = failures)
        return when {
            failures >= MAX_CONSECUTIVE_FAILURES -> {
                val error = PlaybackError(
                    PlaybackErrorReason.TOO_MANY_FAILURES,
                    "Playback stopped after $MAX_CONSECUTIVE_FAILURES " +
                        "consecutive track failures. Last error: ${event.message}",
                )
                hatchet.e("Error: ${error.detail}")
                withFailure.failed(error).with(
                    Effect.CancelWatchdog,
                    Effect.PublishError(error, failedTrackId),
                    Effect.StopSpeaker,
                    Effect.StopGenerator,
                )
            }

            isLast(session, setlist) -> {
                // No track remains to skip to. This is a failed load, not an end-of-setlist:
                // STOPPED would render as a normal finish (play icon, no warning) and hide a
                // missing/broken emulator behind a silent stop. ERROR carries the message to the
                // mini-player warning icon and the app-level error surface.
                hatchet.e("Generator error on last track: ${event.message}. Ending session in ERROR.")
                withFailure.failed(trackError).with(
                    Effect.CancelWatchdog,
                    Effect.PublishError(trackError, failedTrackId),
                    Effect.StopSpeaker,
                    Effect.StopGenerator,
                )
            }

            else -> {
                hatchet.e(
                    "Generator error ($failures/$MAX_CONSECUTIVE_FAILURES): " +
                        "${event.message}. Skipping to the next track."
                )
                val nextPosition = (session.currentPosition ?: -1) + 1
                val nextTrackId = setlist[nextPosition]
                withFailure.cutTo(nextPosition).with(
                    Effect.CancelWatchdog,
                    Effect.PublishError(trackError, failedTrackId),
                    Effect.StopGenerator,
                    Effect.StartTrack(nextTrackId),
                    Effect.SwitchSpeaker(nextTrackId),
                )
            }
        }
    }

    /** A track of a restored session failed before the session was played (see [Model.restored]): end
     *  in ERROR on the track the user left off at, for play to try again from the same offset. */
    private fun reduceRestoredError(m: Model, event: GeneratorEvent.Error): Pair<Model, List<Effect>> {
        hatchet.e("Generator error before the restored session was played: ${event.message}.")
        val error = PlaybackError(event.reason, event.message)
        // The track that failed may be the one after, rendered ahead.
        val position = m.setlistSlotIds?.indexOf(m.audibleSlotId)?.takeIf { it >= 0 } ?: m.session?.currentPosition
        return m.copy(session = m.session?.copy(currentPosition = position)).failed(error).with(
            Effect.CancelWatchdog,
            Effect.PublishError(error, currentTrackId(m)),
            Effect.StopSpeaker,
            Effect.StopGenerator,
        )
    }

    // ---- speaker-event reducers ----

    internal fun reduce(m: Model, event: SpeakerEvent): Pair<Model, List<Effect>> = when {
        m.hasEndedInError() -> m.with()
        event is SpeakerEvent.Buffering -> reduceSpeakerBuffering(m)
        event is SpeakerEvent.Playing -> reduceSpeakerPlaying(m)
        event is SpeakerEvent.TrackChange && isStale(m, event) -> m.with()
        event is SpeakerEvent.TrackChange -> reduceSpeakerTrackChange(m, event.trackId)
        event is SpeakerEvent.Error -> reduceSpeakerError(m, event)
        else -> m.with()
    }

    /** Whether the speaker crossed into a track of the queue being left: it plays on while the next
     *  session's list is read, and until it is cut over to the track a jump went to. */
    private fun isStale(m: Model, event: SpeakerEvent.TrackChange): Boolean =
        m.startStage == StartStage.RESOLVING || (m.unheardFromMs != null && event.trackId != audibleTrackId(m))

    private fun reduceSpeakerBuffering(m: Model): Pair<Model, List<Effect>> = when (m.playback.state) {
        PlayerState.ENDING -> {
            // The tail of the final track has drained — the setlist is complete.
            hatchet.i("Setlist complete.")
            m.copy(playback = m.playback.copy(state = PlayerState.STOPPED))
                .with(Effect.CancelWatchdog, Effect.StopSpeaker, Effect.StopGenerator)
        }

        // Speaker ran dry — a mid-track underrun or the gap while a skipped-to track loads.
        // Either way audio has stopped, so surface it; recovers on the next SpeakerEvent.Playing.
        PlayerState.PLAYING -> {
            hatchet.w("Speaker starved -> BUFFERING.")
            m.copy(playback = m.playback.copy(state = PlayerState.BUFFERING)).with()
        }

        else -> m.with()
    }

    private fun reduceSpeakerPlaying(m: Model): Pair<Model, List<Effect>> = when {
        // The current track is being heard, so the play head is its own from here on. While it is
        // still loading, or paused, this is a straggler from the track before it.
        m.unheardFromMs != null && m.startStage == StartStage.NONE && m.playback.state != PlayerState.PAUSED ->
            reduceSpeakerPlaying(m.copy(unheardFromMs = null))

        // Audio is flowing again. Only BUFFERING needs flipping; ENDING rides out its tail, and
        // paused/stopped/idle/error have no consume loop so a Playing event there would be a
        // stray we deliberately ignore rather than resurrecting playback.
        m.playback.state == PlayerState.BUFFERING -> {
            hatchet.i("Buffering resolved -> PLAYING.")
            // The speaker had run dry, so what it plays now is what the generator just produced.
            m.copy(sourceLoaded = m.sourceLoaded || m.audibleSlotId == currentSlotId(m))
                .inState(PlayerState.PLAYING)
                .with()
        }

        else -> m.with()
    }

    /** The speaker crossing into a track is the audible-position signal: advance the audible slot
     *  (which drives the setlist's "now playing" highlight) to match what's actually audible now, and
     *  read the track to show. State follows the speaker's Playing/Buffering flow, not metadata: a
     *  TrackChange is always immediately followed by a Playing event that flips BUFFERING -> PLAYING. */
    private fun reduceSpeakerTrackChange(m: Model, newTrackId: Long): Pair<Model, List<Effect>> =
        m.copy(audibleSlotId = m.nextAudibleSlot(newTrackId)).with(Effect.ReadTrack(newTrackId))

    /** The answer to [Effect.ReadTrack]. A session that ended in an error meanwhile still shows which
     *  track it ended on, but doesn't fail twice. */
    internal fun reduceTrackRead(m: Model, track: Track?): Pair<Model, List<Effect>> = when {
        track != null -> {
            hatchet.i("updatePlayerMetadata(track=${track.id}, ${track.title}): emitting metadata.")
            // The stall guard was off for the read.
            m.with(Effect.EmitMetadata(track), Effect.ArmWatchdog)
        }

        m.hasEndedInError() -> m.with()

        else -> metadataLoadError(m)
    }

    private fun reduceSpeakerError(m: Model, event: SpeakerEvent.Error): Pair<Model, List<Effect>> {
        hatchet.e("Error: ${event.message}")
        val error = PlaybackError(PlaybackErrorReason.AUDIO_OUTPUT_FAILED, event.message)
        // A session whose list is still being read starts anyway, and tries the output again.
        val stage = m.startStage.takeIf { it == StartStage.RESOLVING } ?: StartStage.NONE
        return m.failed(error).copy(startStage = stage).with(
            Effect.CancelWatchdog,
            Effect.PublishError(error, currentTrackId(m)),
            Effect.StopSpeaker,
            Effect.StopGenerator,
        )
    }

    /** Read the track [id] in its own job, replacing a read that is still under way: the speaker or the
     *  user has moved on from that one. */
    private fun readTrack(id: Long) {
        trackRead?.cancel()
        val number = ++trackReads
        // Silence isn't held against the generator until the read is done; see armStallWatchdog.
        cancelStallWatchdog()
        trackRead = directorScope.launch { internalInputs.emit(Input.TrackRead(getTrack(id), number)) }
    }

    /** The track [id], or null when the library doesn't have it or can't be read in time. The web
     *  repository throws on a network failure, or never answers. The time limit is here rather than in
     *  the browser's HTTP client because it is the player that can't leave the last track's name on
     *  screen: other reads may take as long as they need. */
    private suspend fun getTrack(id: Long): Track? = try {
        withTimeoutOrNull(TRACK_READ_TIMEOUT_MS) {
            repository.getTrack(id, withArtists = true, withGame = true)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
        hatchet.w("Couldn't read track $id: $t")
        null
    }

    /**
     * Publish a non-fatal error to [errorEventsMutable], attaching the [Track] for [trackId] so
     * consumers can attribute the error to the right track even when the speaker hasn't caught up
     * yet. The repository lookup is best-effort: if it fails we still publish the error with a
     * null track rather than dropping the event.
     */
    private suspend fun publishError(error: PlaybackError, trackId: Long?) {
        val track = trackId?.let { getTrack(it) }
        errorEventsMutable.tryEmit(PlayerErrorEvent(error, track))
    }

    /** This model ended by a fatal [error]. Nothing is on its way or paused any more. */
    private fun Model.failed(error: PlaybackError): Model = copy(
        playback = playback.copy(state = PlayerState.ERROR, error = error),
        startStage = StartStage.NONE,
        pausedForFocus = false,
    )

    /** The error for a session or setlist that went missing mid-playback. */
    private fun invalidSessionError(session: Session?): PlaybackError = PlaybackError(
        PlaybackErrorReason.INVALID_SESSION,
        if (session == null) "Invalid session." else "Invalid setlist.",
    )

    /** Reduce a failed track-metadata fetch to an ERROR state, logging the message to the error
     *  stream. Stops both loops, as every fatal error does: a generator left rendering this track
     *  into a full buffer pool would never get to the next one the user picks. The error names no
     *  track: the one that couldn't be read can't be named, and trying again would only delay it. */
    private fun metadataLoadError(m: Model): Pair<Model, List<Effect>> {
        val error = PlaybackError(PlaybackErrorReason.METADATA_UNAVAILABLE, "Couldn't load track metadata.")
        return m.failed(error).with(
            Effect.CancelWatchdog,
            Effect.PublishError(error, trackId = null),
            Effect.StopSpeaker,
            Effect.StopGenerator,
        )
    }
}
