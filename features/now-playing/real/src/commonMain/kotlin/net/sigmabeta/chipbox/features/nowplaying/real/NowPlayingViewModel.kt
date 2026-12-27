package net.sigmabeta.chipbox.features.nowplaying.real

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.common.ui.freeform.api.ChipboxFreeformViewModel
import net.sigmabeta.chipbox.favorites.FavoritesRepository
import net.sigmabeta.chipbox.features.artistdetail.ArtistDetail
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.chipbox.features.gamesforplatform.GamesForPlatform
import net.sigmabeta.chipbox.features.playlists.Playlists
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.director.PlayerErrorEvent
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.director.SetlistEntry
import net.sigmabeta.chipbox.player.director.playbackErrorStringId
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.chipbox.telemetry.ChipboxDetailName
import net.sigmabeta.chipbox.telemetry.FavoriteKind
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.coroutines.SageDispatchers
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.telemetry.Telemetry
import net.sigmabeta.sage.telemetry.TelemetryDetail
import net.sigmabeta.sage.ui.StringProvider

/** How many recent errors the now-playing error log keeps visible at once. */
private const val MAX_VISIBLE_ERRORS = 3

/** How long after the most recent error the whole error log clears itself. */
private const val ERROR_AUTO_CLEAR_MS = 10_000L

/** How long the context menu stays open without interaction before auto-returning to NONE. */
private const val CONTEXT_MENU_TIMEOUT_MS = 5_000L

/** Max length of the game/title affixes prefixed to an error message before they're ellipsized. */
private const val ERROR_AFFIX_MAX_LENGTH = 10

/** Cap [this] at [ERROR_AFFIX_MAX_LENGTH] characters, appending an ellipsis when truncated. */
private fun String.ellipsize(): String =
    if (length > ERROR_AFFIX_MAX_LENGTH) take(ERROR_AFFIX_MAX_LENGTH) + "…" else this

@OptIn(ExperimentalCoroutinesApi::class)
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class NowPlayingViewModel(
    private val director: Director,
    private val repository: Repository,
    private val favorites: FavoritesRepository,
    private val telemetry: Telemetry,
    private val stringProvider: StringProvider,
    hatchet: Hatchet,
    dispatchers: SageDispatchers,
) : ChipboxFreeformViewModel<NowPlayingState, NowPlayingModel>(
    NowPlayingState(),
    stringProvider,
    hatchet,
    dispatchers.computation,
) {
    /** Monotonic id source for error rows, so each is stably keyed and individually dismissable. */
    private var nextErrorId = 0L

    /** The pending "clear the whole log" job; restarted on each new error so the 10s window slides. */
    private var errorClearJob: Job? = null

    /**
     * The pending "auto-dismiss the context menu" job. (Re)started whenever the menu opens or the
     * user interacts with it, so [CONTEXT_MENU_TIMEOUT_MS] of inactivity returns to NONE; cancelled
     * when the menu closes or the screen leaves the foreground.
     */
    private var contextMenuTimerJob: Job? = null

    /** Resolved track metadata keyed by id; the queue re-emits on reorder but membership doesn't
     *  change, so a drag never refetches. */
    private val trackCache = mutableMapOf<Long, Track>()

    /** Latest queue, as row-id-stable entries — resolves a tapped/removed row id to the
     *  position [SessionRequest.PlayPosition] / [SessionRequest.RemoveTrack] expect, and is robust
     *  to any row that failed to resolve (it mirrors the full queue, not just the displayed rows). */
    private var setlistEntries: List<SetlistEntry> = emptyList()

    /** Stable UI row id for each director slot id from the latest queue emission. */
    private var directorSlotToRowId: Map<Long, Long> = emptyMap()

    /** Monotonic source of stable setlist row ids, so a reused row never collides with a new one. */
    private var nextSetlistRowId = 0L

    init {
        viewModelScope.launch {
            director.metadataState().collect { track ->
                // Gate on having metadata to show, not on playback state — a stopped/idle track
                // still has a title/artist worth rendering. Only a null track (no metadata at all)
                // means there's nothing to show, so leave the screen rather than render a dead
                // player. This is the pre-session seed the Director emits before anything plays;
                // the common cause is Android killing the app's process and later recreating this
                // screen against a brand-new, sessionless Director.
                if (track == null) {
                    emit(SageEvent.NavigateBack(source = "NowPlaying"))
                }
                updateState { it.copy(track = track) }
                if (track != null) showPlayedLength(track)
            }
        }
        viewModelScope.launch {
            director.errorEvents().collect { event ->
                addError(event)
            }
        }
        viewModelScope.launch {
            director.playbackState().limitPlaybackProgress().collect { playback ->
                updateState { it.copy(playback = playback) }
            }
        }
        viewModelScope.launch {
            director.sessionState().collect { session ->
                updateState { it.copy(session = session) }
            }
        }
        viewModelScope.launch {
            director.metadataState().flatMapLatest { track ->
                if (track == null) flowOf(false) else favorites.isTrackFavorite(track.id)
            }.collect { favorite ->
                updateState { it.copy(trackFavorite = favorite) }
            }
        }
        viewModelScope.launch {
            director.setlistState().collect { entries ->
                val stableEntries = stabilizeSetlistIds(entries)
                setlistEntries = stableEntries
                for (id in stableEntries.map { it.trackId }) {
                    if (id in trackCache) continue
                    repository.getTrack(id, withGame = true)
                        ?.let { trackCache[id] = it.withPlayedLength(state.value.track) }
                }
                // Only now that no read is left to wait for, so that a length which changed meanwhile counts.
                val resolved = stableEntries.mapNotNull { entry ->
                    trackCache[entry.trackId]?.let {
                        SetlistRowData(slotId = entry.slotId, active = entry.active, track = it)
                    }
                }
                updateState { it.copy(setlistSlots = resolved) }
            }
        }
    }

    override fun handleAction(action: SageAction) {
        when (action) {
            NowPlayingAction.PlayPauseClicked -> togglePlayPause()

            NowPlayingAction.SkipForwardClicked -> director.request(SessionRequest.SkipForward)

            NowPlayingAction.SkipBackClicked -> director.request(SessionRequest.SkipBack)

            // Fired from the CONTROLS menu row; toggling counts as an interaction, so bump the timer.
            NowPlayingAction.ShuffleClicked -> {
                director.request(SessionRequest.SetShuffled(state.value.session?.shuffled != true))
                bumpContextMenuTimer()
            }

            NowPlayingAction.RepeatClicked -> {
                val current = state.value.session?.repeatMode ?: RepeatMode.OFF
                director.request(SessionRequest.SetRepeatMode(current.next()))
                bumpContextMenuTimer()
            }

            // Toggling counts as an interaction, so keep the menu open by bumping the timer.
            NowPlayingAction.AddToFavoritesClicked -> {
                toggleTrackFavorite()
                bumpContextMenuTimer()
            }

            // Close the menu and hand the playing track to the playlist picker.
            NowPlayingAction.AddToPlaylistClicked -> {
                val trackId = state.value.track?.id
                closeContextMenu()
                if (trackId != null) emit(ChipboxEvent.NavigateTo(Playlists(listOf(trackId))))
            }

            // Hand the whole current setlist (queue order) to the playlist picker, suggesting a name
            // derived from what's playing (e.g. "From game …", "Search results for …").
            NowPlayingAction.AddSetlistToPlaylistClicked ->
                if (setlistEntries.isNotEmpty()) {
                    val trackIds = setlistEntries.map { it.trackId }
                    emit(ChipboxEvent.NavigateTo(Playlists(trackIds, suggestedSetlistName())))
                }

            NowPlayingAction.BackClicked -> emit(SageEvent.NavigateBack(source = "NowPlaying"))

            NowPlayingAction.PlayerSettingsClicked -> emit(
                // Placeholder until a real Player Settings destination screen exists.
                SageEvent.ShowSnackbar(
                    stringProvider.getString(
                        ChipboxStringId.NOW_PLAYING_SNACKBAR_PLAYER_SETTINGS_COMING_SOON
                    ),
                    withDismissAction = true,
                    source = "NowPlaying",
                )
            )

            is NowPlayingAction.SeekRequested -> director.request(SessionRequest.Seek(action.positionMs))

            is NowPlayingAction.DismissErrorClicked -> dismissError(action.id)

            NowPlayingAction.TrackInfoClicked -> showContextMenu(ContextMenuMode.LINKS)

            NowPlayingAction.MenuClicked -> showContextMenu(ContextMenuMode.CONTROLS)

            // Toggle the reorderable setlist in/out of the InfoContainer slot.
            NowPlayingAction.SetlistClicked -> toggleSetlist()

            is NowPlayingAction.SetlistTrackClicked -> {
                val position = setlistEntries.indexOfFirst { it.slotId == action.slotId }
                if (position >= 0) director.request(SessionRequest.PlayPosition(position))
            }

            is NowPlayingAction.SetlistTrackRemoved -> {
                val position = setlistEntries.indexOfFirst { it.slotId == action.slotId }
                // The active slot isn't removable (the UI hides the affordance); guard anyway.
                if (position >= 0 && !setlistEntries[position].active) {
                    director.request(SessionRequest.RemoveTrack(position))
                }
            }

            // Drop from the inline reorderable list; the director owns the canonical order.
            is SageAction.Reorder ->
                director.request(SessionRequest.Reorder(action.fromIndex, action.toIndex))

            NowPlayingAction.ContextMenuBackClicked -> closeContextMenu()

            NowPlayingAction.ContextMenuGameClicked -> {
                val gameId = state.value.track?.gameId
                closeContextMenu()
                if (gameId != null) emit(ChipboxEvent.NavigateTo(GameDetail(gameId)))
            }

            NowPlayingAction.ContextMenuPlatformClicked -> {
                val platform = state.value.track?.platform
                closeContextMenu()
                if (platform != null) emit(ChipboxEvent.NavigateTo(GamesForPlatform(platform)))
            }

            NowPlayingAction.ContextMenuArtistsClicked -> {
                val artists = state.value.track?.artists.orEmpty()
                when {
                    // A single artist links straight through; several open the ARTISTS picker.
                    artists.size == 1 -> {
                        closeContextMenu()
                        emit(ChipboxEvent.NavigateTo(ArtistDetail(artists.first().id)))
                    }

                    artists.size > 1 -> showContextMenu(ContextMenuMode.ARTISTS)

                    else -> Unit
                }
            }

            is NowPlayingAction.ContextMenuArtistClicked -> {
                closeContextMenu()
                emit(ChipboxEvent.NavigateTo(ArtistDetail(action.artistId)))
            }

            is NowPlayingAction.ContextMenuTagClicked -> showTag(action.kind)

            // Lifecycle, delivered from the Route. Foregrounding restarts the auto-dismiss window so
            // a menu left open across a background→foreground gets a fresh 5s; backgrounding cancels
            // the pending dismiss so it doesn't fire while the user can't see the screen.
            SageAction.Resume -> if (state.value.contextMenuMode != ContextMenuMode.NONE) bumpContextMenuTimer()

            SageAction.Pause -> contextMenuTimerJob?.cancel()
        }
    }

    /**
     * Map the director's queue slots onto stable UI row ids. Slot ids are kept across reorders,
     * removals and active-slot changes; when a shuffle re-mints every slot id, each new slot
     * inherits the row id of the same track from the previous queue. Keeping the keys stable stops
     * the reorderable list from tearing down and re-adding every row (whose item animation fades
     * the old rows out underneath the new ones).
     */
    private fun stabilizeSetlistIds(entries: List<SetlistEntry>): List<SetlistEntry> {
        val assigned = arrayOfNulls<Long>(entries.size)
        val used = mutableSetOf<Long>()
        entries.forEachIndexed { index, entry ->
            val retained = directorSlotToRowId[entry.slotId]
            if (retained != null && used.add(retained)) assigned[index] = retained
        }
        val unmatchedByTrack = setlistEntries
            .filter { it.slotId !in used }
            .groupBy { it.trackId }
            .mapValues { (_, rows) -> ArrayDeque(rows.map { it.slotId }) }
        entries.forEachIndexed { index, entry ->
            if (assigned[index] == null) {
                assigned[index] = unmatchedByTrack[entry.trackId]?.removeFirstOrNull() ?: nextSetlistRowId++
            }
        }
        directorSlotToRowId = entries.indices.associate { entries[it].slotId to assigned[it]!! }
        return entries.mapIndexed { index, entry -> entry.copy(slotId = assigned[index]!!) }
    }

    /** Give the rows of the [played] track its length, which can change while it plays. */
    private fun showPlayedLength(played: Track) {
        trackCache[played.id]?.let { trackCache[played.id] = it.withPlayedLength(played) }
        updateState { state ->
            state.copy(setlistSlots = state.setlistSlots.map { it.copy(track = it.track.withPlayedLength(played)) })
        }
    }

    private fun Track.withPlayedLength(played: Track?): Track =
        if (played?.id == id) copy(trackLengthMs = played.trackLengthMs) else this

    /** Switch the context menu to [mode] and (re)start the inactivity auto-dismiss window. Closes
     *  the setlist, which shares the InfoContainer slot. */
    private fun showContextMenu(mode: ContextMenuMode) {
        updateState { it.copy(contextMenuMode = mode, selectedTagKind = null, setlistVisible = false) }
        bumpContextMenuTimer()
    }

    /** Drill into the full text of one metadata [kind] (the TAG view). Unlike the other menus this
     *  is a reading surface — cancel the auto-dismiss so a long tag isn't yanked away mid-read; the
     *  back row returns to track info. */
    private fun showTag(kind: NowPlayingTagKind) {
        contextMenuTimerJob?.cancel()
        updateState {
            it.copy(contextMenuMode = ContextMenuMode.TAG, selectedTagKind = kind, setlistVisible = false)
        }
    }

    /** Toggle the reorderable setlist in place of the whole InfoContainer. No auto-dismiss —
     *  reordering takes time — and any open context menu is closed (they share the slot). */
    private fun toggleSetlist() {
        contextMenuTimerJob?.cancel()
        updateState { it.copy(setlistVisible = !it.setlistVisible, contextMenuMode = ContextMenuMode.NONE) }
    }

    /** Close the context menu (back to track info) and stop the pending auto-dismiss. */
    private fun closeContextMenu() {
        contextMenuTimerJob?.cancel()
        updateState { it.copy(contextMenuMode = ContextMenuMode.NONE, selectedTagKind = null) }
    }

    /** Restart the inactivity window so the menu auto-returns to NONE after [CONTEXT_MENU_TIMEOUT_MS]. */
    private fun bumpContextMenuTimer() {
        contextMenuTimerJob?.cancel()
        contextMenuTimerJob = viewModelScope.launch {
            delay(CONTEXT_MENU_TIMEOUT_MS)
            updateState { it.copy(contextMenuMode = ContextMenuMode.NONE) }
        }
    }

    /** Append a new error to the log (capped at [MAX_VISIBLE_ERRORS], newest last) and (re)start
     *  the sliding auto-clear window so the section disappears [ERROR_AUTO_CLEAR_MS] after the
     *  most recent error. Uses the [PlayerErrorEvent.track] the director resolved at emit time
     *  rather than the on-screen track — those can disagree when the speaker hasn't yet emitted
     *  a `TrackChange` for the failing track. */
    private fun addError(event: PlayerErrorEvent) {
        val track = event.track
        val gameName = track?.game?.title?.takeIf { it.isNotBlank() }?.ellipsize()
        val title = track?.title?.takeIf { it.isNotBlank() }?.ellipsize()
        val prefix = listOfNotNull(gameName, title)
            .joinToString(" - ")
            .let { if (it.isNotEmpty()) "$it: " else "" }
        val item = NowPlayingError(
            id = nextErrorId++,
            message = prefix + stringProvider.getString(playbackErrorStringId(event.error.reason)),
        )
        updateState { it.copy(errors = (it.errors + item).takeLast(MAX_VISIBLE_ERRORS)) }

        errorClearJob?.cancel()
        errorClearJob = viewModelScope.launch {
            delay(ERROR_AUTO_CLEAR_MS)
            updateState { it.copy(errors = emptyList()) }
        }
    }

    private fun dismissError(id: Long) {
        updateState { state -> state.copy(errors = state.errors.filterNot { it.id == id }) }
    }

    private fun toggleTrackFavorite() {
        val trackId = state.value.track?.id ?: return
        val makeFavorite = !state.value.trackFavorite
        viewModelScope.launch {
            favorites.setTrackFavorite(trackId, makeFavorite)
            telemetry.recordAction(
                ChipboxAction.FAVORITE_TOGGLED,
                TelemetryDetail.of(ChipboxDetailName.KIND, FavoriteKind.TRACK),
            )
        }
    }

    /**
     * A suggested New-Playlist name for the current setlist, by session type — the source's name
     * ("From game …"/"From artist …"/"From platform …"), the search query ("Search results for …",
     * or "Shuffled …" when shuffling), or "From favorites". Null when there's no meaningful source
     * (playlist/single-track/all-tracks), so the picker falls back to the generic default.
     */
    private fun suggestedSetlistName(): String? {
        val session = state.value.session ?: return null
        val track = state.value.track
        return when (session.type) {
            SessionType.GAME ->
                track?.game?.title?.let { stringProvider.getStringOneArg(ChipboxStringId.PLAYLISTS_NAME_FROM_GAME, it) }

            SessionType.ARTIST -> {
                val artists = track?.artists.orEmpty()
                val name = artists.firstOrNull { it.id == session.contentId }?.name ?: artists.firstOrNull()?.name
                name?.let { stringProvider.getStringOneArg(ChipboxStringId.PLAYLISTS_NAME_FROM_ARTIST, it) }
            }

            SessionType.PLATFORM ->
                Platform.entries.getOrNull(session.contentId.toInt())
                    ?.let { stringProvider.getString(it.stringId) }
                    ?.let { stringProvider.getStringOneArg(ChipboxStringId.PLAYLISTS_NAME_FROM_PLATFORM, it) }

            SessionType.SETLIST ->
                session.sourceName?.let { query ->
                    val nameId = if (session.shuffled) {
                        ChipboxStringId.PLAYLISTS_NAME_SEARCH_SHUFFLED
                    } else {
                        ChipboxStringId.PLAYLISTS_NAME_SEARCH
                    }
                    stringProvider.getStringOneArg(nameId, query)
                }

            SessionType.FAVORITES -> stringProvider.getString(ChipboxStringId.PLAYLISTS_NAME_FROM_FAVORITES)

            SessionType.PLAYLIST, SessionType.SINGLE_TRACK, SessionType.ALL_TRACKS -> null
        }
    }

    private fun togglePlayPause() {
        val playerState = state.value.playback?.state ?: PlayerState.IDLE
        if (playerState.isPlaying()) director.request(SessionRequest.Pause) else director.request(SessionRequest.Play)
    }

    private fun PlayerState.isPlaying(): Boolean = when (this) {
        PlayerState.PLAYING,
        PlayerState.BUFFERING,
        PlayerState.ENDING -> true

        PlayerState.PAUSED,
        PlayerState.ERROR,
        PlayerState.IDLE,
        PlayerState.STOPPED -> false
    }
}
