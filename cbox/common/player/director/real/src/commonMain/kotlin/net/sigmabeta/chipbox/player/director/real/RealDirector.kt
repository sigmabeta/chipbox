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
import net.sigmabeta.chipbox.player.common.OUTPUT_START_TIMEOUT_MS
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

/** How long one track may take to be read from the library, or opened by the generator, before it
 *  counts as failed; and how long it waits for the source of the one before it to close. Far longer
 *  than a slow server or a sleeping network drive needs, since the only alternative to a wrong error
 *  here is waiting forever: the browser's HTTP client has no timeout of its own, and neither does a
 *  file read. */
private const val TRACK_LOAD_TIMEOUT_MS = 15_000L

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

    /** Visible to tests, which assert what it returns. */
    internal val reducer = PlaybackReducer(hatchet)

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
        /** The slots the generator has gone on to since the one being heard, in playing order. The last is
         *  the one it is on. The slot being heard is among them when it repeats. Empty while the
         *  generator is on the play that is heard. */
        val slotsAhead: List<Long> = emptyList(),
        /** Generator errors since the last successful audio emission; drives the give-up cutoff. */
        val consecutiveFailures: Int,
        /** The last render watermark (ms) reported for the current track, so a render that's still
         *  advancing (healthy uncached seek) can be told apart from a wedged one. Any change counts as
         *  progress. Not the highest: the watermark drops once, when the silence the track opens with
         *  has been found and is left out from then on. Held to the highest, a healthy render would look
         *  wedged until it had made up for that silence. [NOT_OPENED] until the generator reports
         *  anything of the track: it may still be reading its file. */
        val lastRenderProgressMs: Long,
        /** The generator was given the current track at the end of the one before, and hasn't reported it
         *  as loading: it is still closing that one's source. */
        val isClosingPrevious: Boolean = false,
        /** An offset (ms) to start the current track at, once there is a source to seek in and playback
         *  is wanted: the saved one of a restored session, a seek made while paused or loading, or where
         *  the track was when the browser blocked audio.
         *  Shown as the position meanwhile. Cleared when it's sought to or the track is left. */
        val pendingResumeMs: Long? = null,
        /** [pendingResumeMs] is only where the track was when the browser blocked audio, not a place the
         *  user chose, so picking the track again starts it over. */
        val isOffsetFromBlock: Boolean = false,
        /** The length, without the fade, that the track was shown with when [pendingResumeMs] was chosen, or
         *  [unheardFromMs] once it has been sought to. It tells an offset that is past the end only because the
         *  track got shorter ([Generator.seekOrRestart]). [Generator.REACHED_POSITION] for the saved position
         *  of a restored session, null when the track wasn't shown. */
        val offsetLengthMs: Long? = null,
        /** Play from [pendingResumeMs] as soon as the track has loaded. While it's false, an offset
         *  means "loaded, paused, waiting for the user to press play", and the track loads into
         *  PAUSED. */
        val resumeWhenLoaded: Boolean = false,
        /** Brought back from the last run and nothing of it heard since. A track that fails must not
         *  move it on, even once play was pressed: the user would lose the place they left off at
         *  without having heard a thing. */
        val restored: Boolean = false,
        /** The generator has the current track open: it has produced, or the speaker has played,
         *  some of it. Until then there is nothing to seek in, and a seek would be lost. */
        val sourceLoaded: Boolean = false,
        /** How far the track the user last asked for has got before its first Loading event. */
        val startStage: StartStage = StartStage.NONE,
        /** True while PAUSED only because audio focus was lost, so regaining it may resume. A pause
         *  the user asked for, before or during the focus loss, is never undone by focus. */
        val pausedForFocus: Boolean = false,
        /** The track being heard is fully rendered and the generator stopped: only what's buffered is
         *  left to play. Either it is the last one, or the next one failed ahead of it and is loaded
         *  again when it is reached. Lets a pause in that tail resume it, instead of waiting on a
         *  stopped generator. */
        val renderFinished: Boolean = false,
        /** Where the current track will be heard from (ms), until it is. Set when the speaker is cut
         *  over or sought: its play head, and its track changes, still belong to what it played
         *  before. Null when there was no audio to cut over from. */
        val unheardFromMs: Long? = null,
        /** The track whose details were last asked for, so that they aren't read again when it starts
         *  over. Null once playback is directed at a track, until that one loads, and when the read was
         *  given up on. */
        val shownTrackId: Long? = null,
        /** The track last shown, as it was shown. */
        val shownTrack: Track? = null,
        /** The length the speaker reported for the play being heard, without the fade. Null until it has, and
         *  again once another play starts, of the same track too. */
        val heardLengthMs: Long? = null,
        /** The speaker went on past the end of the track being heard, into one that was dropped by then. What
         *  it still plays is of neither that track nor the next. */
        val isPastAudible: Boolean = false,
        /** The speaker has run dry, and nothing was produced or played since. It says so only once, so a
         *  render that ends while this is true has no tail to wait for. */
        val isSpeakerDry: Boolean = false,
        /** The speaker waits for its output to start, and takes no buffers meanwhile. The generator falls
         *  silent once they are all full, which says nothing about the track. */
        val isSpeakerStarting: Boolean = false,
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
        lastRenderProgressMs = NOT_OPENED,
    )

    /** The I/O a reducer asks for. Reducers return these instead of performing them, so they stay
     *  pure and [apply] can run the sequence in order on the consumer. Visible to tests. */
    internal sealed interface Effect {
        data class StartTrack(val trackId: Long) : Effect
        data object StopGenerator : Effect
        data object StopSpeaker : Effect
        data object SpeakerPlay : Effect

        /** Let the speaker play nothing after [trackId], the track being heard. */
        data class PlayOutTrack(val trackId: Long) : Effect

        /** Let the speaker play nothing more: the track of [PlayOutTrack] was over already. */
        data object DiscardRest : Effect
        data class SwitchSpeaker(val trackId: Long) : Effect
        data class Seek(val positionMs: Long) : Effect
        data object ArmWatchdog : Effect
        data object CancelWatchdog : Effect
        data class EmitMetadata(val track: Track) : Effect
        data class PublishError(val error: PlaybackError, val trackId: Long?) : Effect

        /** Read [trackId]'s details to show them; [PlaybackReducer.reduceTrackRead] gets the answer. */
        data class ReadTrack(val trackId: Long) : Effect
    }

    /** The stall timer ([stallTimeoutMs]). Re-armed on every progress signal (audio produced, or the
     *  render watermark advancing); fires only if the generator goes silent for the whole window
     *  while audio is meant to be flowing. Disarmed while paused, stopped or idle; while ending
     *  it watches the speaker instead ([guardTail]). A re-arm
     *  only moves its deadline, so the per-buffer progress signals launch and cancel nothing. */
    private val stallWatchdog = StallWatchdog(
        scope = directorScope,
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

    // Counts the seeks in the open track. What played before one says nothing about its target, but the
    // rest the speaker reported before it (a track change, a failure) still holds.
    private var seeks = 0

    // The read of the track last asked to be shown, until its answer is handled, and its number. Replaced by
    // the next one, and dropped when playback is directed elsewhere.
    private var trackRead: Job? = null
    private var trackReads = 0

    // Counts the shuffle settings asked for, so that only the latest one is applied.
    private var shuffleChanges = 0

    private fun mintSlotIds(count: Int): List<Long> = List(count) { nextSlotId++ }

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

        /** From the speaker, with the [cutOver], [outputs] and [seeks] it was reported under. */
        data class Spk(val event: SpeakerEvent, val cut: Int, val output: Int, val seek: Int) : Input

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
                speaker.events().map { Input.Spk(it, cutOver, outputs, seeks) },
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
            is Input.Gen -> reducer.reduce(model, input.event)

            is Input.Spk -> reducer.reduce(model, input.event)

            is Input.TrackRead -> {
                trackRead = null
                reducer.reduceTrackRead(model, input.track)
            }
        }
        update(nextModel to effects)
        traceTransition(input, before, model.playback.state, effects)
    }

    private suspend fun update(reduced: Pair<Model, List<Effect>>) {
        val (next, effects) = reduced
        commit(next)
        apply(effects)
        if (model.playback.state == PlayerState.ENDING) guardTail()
        showEndedTrack()
    }

    /** Once the session has ended, nothing is heard any more that would bring up the title of its track:
     *  read it now, unless it is on screen or on its way there. */
    private fun showEndedTrack() {
        val trackId = audibleTrackId(model)
        if (!model.hasEnded() || trackId == null || trackId == model.shownTrackId) return
        model = model.copy(shownTrackId = trackId)
        readTrack(trackId)
    }

    /** Whether playback was directed elsewhere since this was reported, so that it is about a track
     *  or session that is no longer the current one. */
    private fun Input.isOvertaken(): Boolean = when (this) {
        is Input.Gen -> render == null || render != liveRender

        // A failed output is the next track's too, unless that gets a fresh one; see [isFromOldOutput].
        is Input.Spk ->
            output != outputs ||
                (cut != cutOver && event !is SpeakerEvent.Error) ||
                (seek != seeks && event is SpeakerEvent.Playing)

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
        is Effect.PlayOutTrack -> "PlayOutTrack($trackId)"
        Effect.DiscardRest -> "DiscardRest"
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
                is Effect.PlayOutTrack -> speaker.playOutTrack(effect.trackId)
                Effect.DiscardRest -> speaker.discardRest()
                is Effect.Seek -> seekLoaded(effect.positionMs)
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
            // It closes the source of the track before first, which may take as long as opening one.
            armStallWatchdog()
        }
    }

    /** Drop whatever is under way for the track or session being left, and whatever it still reports. */
    private fun leaveBehind() {
        cutOver++
        starting?.cancel()
        // What was being read won't be shown.
        if (trackRead != null) model = model.copy(shownTrackId = null)
        trackRead?.cancel()
        trackRead = null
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
     * Send the generator to the model's current track once the source it has open is closed, after cutting
     * the speaker over to it if [switchSpeaker]. The model must already be on that track. Until then the user can
     * still pause it, stop it, edit the queue around it or pick another; only the last one picked loads.
     * A source that doesn't close in time fails the track: opening it anyway could load it into the
     * emulator that is still being torn down. Play waits for the source again.
     */
    private fun handOver(switchSpeaker: Boolean) {
        leaveBehind()
        liveRender = null
        starting = directorScope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (withTimeoutOrNull(TRACK_LOAD_TIMEOUT_MS) { stopping?.join() ?: Unit } == null) {
                pipeline.withLock { update(reducer.reduceSourceStuck(model)) }
                return@launch
            }
            // Let what the old render reported up to its end arrive first, and be tagged as its own.
            yield()
            pipeline.withLock {
                val trackId = currentTrackId(model) ?: return@withLock
                // The speaker first: it throws away all that is queued, which is only the old track's as
                // long as nothing renders.
                if (switchSpeaker) switchSpeaker(trackId)
                liveRender = ++renders
                generator.startTrack(trackId)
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
        playOutAudible()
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

    /** Before leaving the track being heard: until the speaker is cut over or stopped, let it play on, but not
     *  into a track rendered ahead. That may be the one gone to, which starts over. */
    private fun playOutAudible() {
        if (model.slotsAhead.isNotEmpty()) audibleTrackId(model)?.let(speaker::playOutTrack)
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

        val startingPosition = session.startingPositionOf(firstTrackId, setlist)
        commit(
            model.copy(
                session = session,
                setlist = setlist,
                setlistSlotIds = mintSlotIds(setlist.size),
                consecutiveFailures = 0,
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

    /** Where in [setlist] to start [trackId]. A caller that names both a track and a position means the
     *  track: its list may have been read before the library changed, or be ordered differently. */
    private fun Session.startingPositionOf(trackId: Long, setlist: List<Long>): Int =
        startingPosition?.takeIf { setlist.getOrNull(it) == trackId } ?: setlist.indexOf(trackId)

    /** End a [start] that found nothing to play in an error. The outgoing session stays loaded, so
     *  play restarts its track. The error names no track: the outgoing one didn't cause it. */
    private suspend fun failStart(session: Session, stopSpeaker: Boolean) {
        val error = PlaybackError(
            PlaybackErrorReason.NO_TRACK_TO_PLAY,
            "No track to play for ${session.type} ${session.contentId}.",
        )
        hatchet.e("Error: ${error.detail}")
        commit(model.backToAudible().failed(error))
        publishError(error, trackId = null)
        if (stopSpeaker) stopSpeaker()
        showEndedTrack()
    }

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
        val startingPosition = firstTrackId?.let { session.startingPositionOf(it, setlist) } ?: -1
        if (startingPosition < 0) {
            hatchet.w("restore: could not resolve a track to restore; ignoring.")
            return
        }

        // Record the saved offset so the track loads into PAUSED (see [PlaybackReducer]) and
        // the first play() seeks there.
        commit(
            model.copy(
                session = session,
                setlist = setlist,
                setlistSlotIds = mintSlotIds(setlist.size),
                consecutiveFailures = 0,
            )
                .cutTo(startingPosition)
                .copy(
                    pendingResumeMs = positionMs.coerceAtLeast(0L),
                    offsetLengthMs = Generator.REACHED_POSITION,
                    restored = true,
                )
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
                // play gestures mean the same thing for it (the restart also clears the stale error). It
                // goes on from an offset only when there is one: the track failed before it could be played
                // from there, or the browser blocked audio partway through.
                isTornDown && !isStarting -> restartCurrentTrack(model.pendingResumeMs)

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
        val resumed = model.copy(pausedForFocus = false)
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
                seekOrReload(resumeMs)
                armStallWatchdog()
            }

            // Only the tail is left. The generator is stopped, so no progress is expected from it,
            // exactly as when ENDING was first reached.
            model.renderFinished -> {
                speaker.play()
                commit(resumed.inState(PlayerState.ENDING))
                guardTail()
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

    /** Seek to [positionMs] in the track being heard, which the generator has open. It may have ended
     *  already, without the director having got to that: then it is loaded again, and its end is dropped
     *  as the old render's. */
    private suspend fun seekOrReload(positionMs: Long) {
        if (!seekToOffset(positionMs)) reloadAudibleTrack(positionMs)
    }

    /** Seek to [positionMs] in a track that was only just loaded for that. If it is so short that it has
     *  ended by now, loading it again would end the same way, and only what the speaker has is dropped. */
    private suspend fun seekLoaded(positionMs: Long) {
        val _ = seekSpeaker {
            val _ = seekGenerator(positionMs)
            true
        }
    }

    /** Seek to [offsetMs], or to where the generator goes on from instead when the track is over there
     *  ([Generator.seekOrRestart], [Model.offsetLengthMs]). False when the track was already found to be over;
     *  the speaker has stopped then, and what was queued for it is gone. */
    private suspend fun seekToOffset(offsetMs: Long): Boolean = seekSpeaker { seekGenerator(offsetMs) }

    /** The generator's part of [seekToOffset]. */
    private suspend fun seekGenerator(offsetMs: Long): Boolean {
        val startMs = generator.seekOrRestart(offsetMs, model.offsetLengthMs) ?: return false
        if (startMs != offsetMs) {
            hatchet.i("The track is over before ${offsetMs}ms; going on from ${startMs}ms.")
            commit(model.copy(unheardFromMs = startMs))
        }
        return true
    }

    /** Drop what was produced so far, let [moveGenerator] make its seek while the speaker takes nothing, and
     *  start the consume loop. In this order: the generator may render from the target at once, and a speaker
     *  that is emptied only after that loses the start of it. */
    private suspend fun seekSpeaker(moveGenerator: suspend () -> Boolean): Boolean {
        // Let what it has reported so far arrive first, and be tagged as from before the seek. The speaker
        // does the same for the buffer it is still writing, which it reports before its loop ends.
        yield()
        return speaker.seek(moveGenerator).also { if (it) seeks++ }
    }

    /**
     * Reload and restart the track the session ended on, from [offset], or from the beginning when that
     * is null. Unlike a paused resume there's nothing to un-pause — after a setlist completes or a
     * fatal error the generator and speaker have been torn down — so the track has to be queued
     * afresh, which re-spins both the generation and consume loops (and walks the state back through
     * BUFFERING -> PLAYING via the usual Loading/Emitting reducers). The state stays STOPPED/ERROR
     * until the restarted track's first Loading lands. No-op if there's no session to restart.
     */
    private fun restartCurrentTrack(offset: Long?) {
        val position = model.audiblePosition()
        if (position == null || currentTrackId(model) == null) {
            hatchet.w("play() after STOPPED/ERROR but no current track to restart.")
            return
        }
        commit(
            model.cutTo(position).copy(
                consecutiveFailures = 0,
                unheardFromMs = 0L,
                // A restart supersedes the error that ended the previous attempt: clear it up front
                // so the mini-player warning goes away as soon as the user taps play.
                playback = model.playback.copy(error = null),
                // This is the play that an offset waits for.
                pendingResumeMs = offset,
                isOffsetFromBlock = model.isOffsetFromBlock,
                offsetLengthMs = model.offsetLengthMs,
                resumeWhenLoaded = offset != null,
                restored = model.restored,
            ),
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
        if (isGuarded) stallWatchdog.arm(stallTimeoutMs()) else stallWatchdog.disarm()
    }

    /** Watch the tail of the last track, from each thing the speaker reports: it says only once that it has
     *  run dry, and may have said so before the generator reported the buffer it had just played. As long as
     *  a track may take to open, which is longer than any sink waits before it reports a failure. */
    private fun guardTail() = stallWatchdog.arm(TRACK_LOAD_TIMEOUT_MS)

    /** How long the generator may go without progress. Reading and opening a track's file can take a
     *  slow drive or server a while, and nothing is reported meanwhile. While the speaker's output starts
     *  it is the speaker that is waited for: it reports a failure itself, well before this is over. */
    private fun stallTimeoutMs(): Long = when {
        model.isSpeakerStarting -> OUTPUT_START_TIMEOUT_MS + STALL_TIMEOUT_MS
        model.isOpened() -> STALL_TIMEOUT_MS
        else -> TRACK_LOAD_TIMEOUT_MS
    }

    private suspend fun reportStall() {
        if (model.isSpeakerStarting) {
            val error = SpeakerEvent.Error("Audio output couldn't start: the speaker reported nothing more.")
            internalInputs.emit(Input.Spk(error, cutOver, outputs, seeks))
            return
        }
        if (model.playback.state == PlayerState.ENDING) {
            hatchet.w("The speaker reported nothing more of the last track; taking it as played out.")
            val dry = SpeakerEvent.Buffering(speaker.currentPositionMs())
            internalInputs.emit(Input.Spk(dry, cutOver, outputs, seeks))
            return
        }
        val timeoutMs = stallTimeoutMs()
        hatchet.w(
            "Generator made no progress for $timeoutMs ms; " +
                "treating the current track as stalled."
        )
        val stall = GeneratorEvent.Error(
            "Playback stalled: no audio for ${timeoutMs / MILLIS_PER_SECOND} seconds.",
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
        // Losing focus doesn't turn a pause the user asked for, or a restored session that waits for
        // play, into one that focus can undo.
        val pausedForFocus = forFocus && (!model.isHeld() || model.pausedForFocus)
        // Paused audio is meant to be silent, so it isn't a stall; armStallWatchdog() won't re-arm
        // while paused. (The generator keeps running until its buffers back up, so it isn't stopped
        // here.)
        // A track skipped to is shown once it is heard, which may now be a while.
        val unshownTrackId = audibleTrackId(model)
            .takeIf { model.startStage == StartStage.NONE && model.shownTrackId == null }
        commit(
            model.copy(
                pausedForFocus = pausedForFocus,
                shownTrackId = unshownTrackId ?: model.shownTrackId,
                // The speaker stops waiting too, and says so again if it has to when it goes on.
                isSpeakerStarting = false,
            ).inState(PlayerState.PAUSED),
        )
        cancelStallWatchdog()
        unshownTrackId?.let(::readTrack)
        speaker.pause()
    }

    private fun stop() = inTurn {
        cancelStallWatchdog()
        leaveBehind()
        stopSpeaker()
        commit(
            model.backToAudible().copy(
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
        showEndedTrack()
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

            model.isGeneratorPastAudible() -> {
                commit(model.copy(offsetLengthMs = model.shownLengthMs()))
                reloadAudibleTrack(offset)
            }

            // Seeking while paused must not resume playback, and before the track has loaded, or when
            // it failed to, there is nothing to seek in. Keep the target for when there is, or for the
            // next play().
            state == PlayerState.PAUSED || (isLoading && !model.sourceLoaded) || model.failedBeforeOffset() ->
                commit(
                    model.copy(
                        pendingResumeMs = offset,
                        isOffsetFromBlock = false,
                        offsetLengthMs = model.shownLengthMs(),
                        resumeWhenLoaded = !model.isHeld(),
                    ),
                )

            // Nothing is open to seek in, and play starts the track over. Say so even if that is no change:
            // whoever asked may be showing the target already.
            !isLoading -> commit(model.copy(unheardFromMs = 0L))

            else -> {
                commit(model.soughtTo(offset).copy(offsetLengthMs = model.shownLengthMs()))
                seekOrReload(offset)
            }
        }
    }

    /** Load the track being heard again, to continue it from [positionMs], which was chosen at
     *  [Model.offsetLengthMs]. A paused session stays
     *  paused; otherwise the speaker is silent until the track can be played from there. */
    private suspend fun reloadAudibleTrack(positionMs: Long) {
        val position = model.audiblePosition() ?: return
        val isPaused = model.playback.state == PlayerState.PAUSED
        cancelStallWatchdog()
        if (!isPaused) speaker.pause()
        commit(
            model.cutTo(position)
                .copy(
                    pendingResumeMs = positionMs,
                    offsetLengthMs = model.offsetLengthMs,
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
            if (sessionToMoveIn() == null) return@inTurn
            // The same gate the UI is showing (skipForwardAllowed): count from the track being heard,
            // not the one the generator rendered ahead. At the end of the setlist there's nowhere to go
            // unless repeat-all is on, in which case we wrap to the top.
            val nextPosition = model.nextAudiblePosition() ?: return@inTurn
            hatchet.i("skipForward: advancing to position $nextPosition (state=${model.playback.state}).")
            switchToTrack(nextPosition)
        }
    }

    private fun skipBack() {
        inTurn {
            if (sessionToMoveIn() == null || model.setlist == null) return@inTurn
            val withinTrackPosition = model.playback.position
            val setlistPosition = model.audiblePosition() ?: 0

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
     * speaker over, discarding the outgoing track's queued audio. Until the old source has closed that audio
     * plays on ([playOutAudible]).
     *
     * A paused session stays paused on the new track, and so does a restored one still on its way to
     * PAUSED, unless [play] says the jump was itself a request to play.
     */
    private fun switchToTrack(position: Int, play: Boolean = false) {
        cancelStallWatchdog()
        val state = model.playback.state
        val isPaused = state == PlayerState.PAUSED || (model.startStage == StartStage.LOADING && model.isHeld())
        val nextState = when {
            // The old track's tail is gone, so its running dry must not end the session.
            state == PlayerState.ENDING -> PlayerState.BUFFERING

            isPaused -> if (play) PlayerState.BUFFERING else PlayerState.PAUSED

            else -> state
        }
        playOutAudible()
        commit(
            model.cutTo(position)
                .copy(
                    // The user moved on: what fails from here on is a new failure, to be reported.
                    consecutiveFailures = 0,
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
            if (sessionToMoveIn() == null) return@inTurn
            val setlist = model.setlist ?: return@inTurn
            if (position !in setlist.indices) return@inTurn
            if (position == model.audiblePosition()) {
                // Tapping the already-playing track is a no-op rather than a disruptive restart. When
                // nothing plays, it plays that track, as play does, but not from where the browser blocked it.
                val isEnded = !model.playback.state.hasActiveAudio() && model.startStage == StartStage.NONE
                if (isEnded) restartCurrentTrack(model.pendingResumeMs.takeUnless { model.isOffsetFromBlock })
                return@inTurn
            }
            hatchet.i("playPosition: jumping to position $position (state=${model.playback.state}).")
            switchToTrack(position, play = true)
        }
    }

    /**
     * Take over [changed], which is the model with another queue or repeat mode. The track being heard plays
     * on. What was rendered ahead of it stays if it is what follows now too; otherwise it is dropped, so that
     * the queue goes on as it is shown.
     */
    private suspend fun changeQueue(changed: Model) {
        val realigned = changed.realigned(model.tracksAhead())
        val offset = model.pendingResumeMs
        when {
            realigned != null -> commit(realigned)

            // Another session is on its way, and what was rendered of this one was given up for it.
            model.startStage != StartStage.NONE -> commit(changed.backToAudible())

            // The track starts over, to be played from an offset once it has loaded. That is no less wanted
            // now, but what was loading is dropped, so load it for the offset alone. While paused, play does.
            offset != null && !model.isHeld() -> {
                commit(changed.backToAudible())
                reloadAudibleTrack(offset)
            }

            else -> update(reducer.reduceAheadDropped(changed))
        }
    }

    private fun reorder(fromIndex: Int, toIndex: Int) {
        inTurn {
            val session = model.session ?: return@inTurn
            val setlist = model.setlist ?: return@inTurn
            val slotIds = model.setlistSlotIds ?: return@inTurn
            if (fromIndex !in setlist.indices || toIndex !in setlist.indices) return@inTurn
            if (fromIndex == toIndex) return@inTurn

            // Same move semantics as ReorderableScreen's local mirror: remove then insert at target.
            // The slot ids move in lockstep so each slot keeps its identity across the reorder, and
            // the playing one stays active wherever it lands.
            val newSetlist = setlist.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
            val newSlotIds = slotIds.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
            changeQueue(
                model.copy(
                    setlist = newSetlist,
                    setlistSlotIds = newSlotIds,
                    session = session.copy(modified = true),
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
            if (index == model.audiblePosition()) return@inTurn

            val newSetlist = setlist.toMutableList().apply { removeAt(index) }
            val newSlotIds = slotIds.toMutableList().apply { removeAt(index) }
            changeQueue(
                model.copy(
                    setlist = newSetlist,
                    setlistSlotIds = newSlotIds,
                    session = session.copy(modified = true),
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
                    replaceQueue(trackIds.arranged(changed, keep = audibleTrackId(model)), shuffled)
                }
            }
        }
    }

    /** Swap the queue for [setlist] under the track that is playing, which it contains. */
    private suspend fun replaceQueue(setlist: List<Long>, shuffled: Boolean) {
        if (setlist.isEmpty()) {
            hatchet.w("setShuffled: nothing to play that way; keeping the queue as it is.")
            return
        }
        val position = setlist.indexOf(audibleTrackId(model)).coerceAtLeast(0)

        // Shuffle re-resolves the whole queue, so these are genuinely new slots. Audio isn't
        // interrupted, so re-anchor the audible slot onto the still-playing track's new slot.
        val newSlotIds = mintSlotIds(setlist.size)
        changeQueue(
            model.copy(
                setlist = setlist,
                setlistSlotIds = newSlotIds,
                audibleSlotId = newSlotIds[position],
                session = model.session?.copy(shuffled = shuffled, currentPosition = position),
            )
        )
    }

    private fun setRepeatMode(mode: RepeatMode) {
        inTurn {
            val session = model.session ?: return@inTurn
            if (session.repeatMode == mode) return@inTurn

            // Repeat is consulted lazily on the next track change, so this neither touches the
            // setlist nor interrupts the current track. The immediate effects are on skip-forward
            // (repeat-all makes "next" available even on the last track, since it wraps) and on a
            // track that was rendered ahead under the old mode.
            changeQueue(model.copy(session = session.copy(repeatMode = mode)))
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
                // Counterpart to a focus-loss pause. A pause the user asked for stays.
                model.playback.state == PlayerState.PAUSED -> if (model.pausedForFocus) resume()

                // Restart the consume loop if anything stopped it (no-op if it's already running).
                model.playback.state.hasActiveAudio() -> speaker.play()
            }
        }
    }

    private fun setVolume(scale: Double) {
        speaker.setVolume(scale)
    }

    /** These tracks in [session]'s play order. [keep] is the track being heard, or to start with: a shuffled list
     *  keeps it whatever its length, and a list it has since left (an unfavorited track) does too. */
    private fun List<Long>.arranged(session: Session, keep: Long?): List<Long> {
        val missing = keep?.takeIf { isNotEmpty() && it !in this }
        return (this + listOfNotNull(missing)).let { if (session.shuffled) it.shuffled() else it }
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
        withTimeoutOrNull(TRACK_LOAD_TIMEOUT_MS) {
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
}
