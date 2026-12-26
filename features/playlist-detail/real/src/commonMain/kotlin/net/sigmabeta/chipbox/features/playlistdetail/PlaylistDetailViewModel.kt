package net.sigmabeta.chipbox.features.playlistdetail

import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListViewModel
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.playlists.PlaylistsRepository
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.appcomm.hasContent
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.telemetry.Telemetry
import net.sigmabeta.sage.ui.StringProvider

// `playlistId` is the only route arg, taken as `@Assisted` and passed by the pushed Screen — see
// the GameDetailViewModel note for why Voyager + Metro wire it this way (no SavedStateHandle).
@AssistedInject
class PlaylistDetailViewModel(
    @Assisted private val playlistId: Long,
    private val repository: Repository,
    private val playlists: PlaylistsRepository,
    private val director: Director,
    private val telemetry: Telemetry,
    stringProvider: StringProvider,
    hatchet: Hatchet,
) : ChipboxListViewModel<PlaylistDetailState>(
    PlaylistDetailState(),
    stringProvider,
    hatchet,
) {

    /** Resolved track metadata keyed by id; an edit re-emits the membership but never refetches a
     *  track already shown. Declared before [init] so the hydration collector can use it. */
    private val trackCache = mutableMapOf<Long, Track>()

    /** The track being played. Its length can change meanwhile, and its row follows that. */
    private var playedTrack: Track? = null

    init {
        // A null playlist means it was deleted (or never existed) — surface the not-found state.
        viewModelScope.launch {
            playlists.playlist(playlistId).collect { playlist ->
                updateState {
                    if (playlist == null) {
                        it.copy(playlist = LCE.Uninitialized, notFound = true)
                    } else {
                        it.copy(playlist = LCE.Content(playlist), notFound = false)
                    }
                }
            }
        }

        // Hydrate the membership ids into full tracks via the library repository, preserving order.
        // Hydrated tracks are cached by id, so an edit (remove/reorder) re-emits the id list but only
        // newly-added ids hit the repository — the rest resolve from cache. Loading is shown only on
        // the first hydration; later edits swap in place with no loading flash.
        viewModelScope.launch {
            playlists.trackIds(playlistId).collect { ids ->
                if (state.value.tracks !is LCE.Content) {
                    updateState { it.copy(tracks = LCE.Loading(LOAD_OP)) }
                }
                for (id in ids) {
                    if (id in trackCache) continue
                    repository.getTrack(id, withGame = true, withArtists = true)
                        ?.let { trackCache[id] = it.withPlayedLength() }
                }
                // Only now that no read is left to wait for, so that a length which changed meanwhile counts.
                updateState { it.copy(tracks = LCE.Content(ids.mapNotNull(trackCache::get))) }
            }
        }

        // Highlight the row that's currently playing, and keep its length up to date.
        viewModelScope.launch {
            director.metadataState().collect { track ->
                playedTrack = track
                track?.let { trackCache[it.id] }?.let { trackCache[it.id] = it.withPlayedLength() }
                updateState { it.copy(playingTrackId = track?.id, tracks = it.tracks.withPlayedLength()) }
            }
        }
    }

    private fun Track.withPlayedLength(): Track =
        playedTrack?.takeIf { it.id == id }?.let { copy(trackLengthMs = it.trackLengthMs) } ?: this

    private fun LCE<List<Track>>.withPlayedLength(): LCE<List<Track>> =
        if (this is LCE.Content) LCE.Content(data.map { it.withPlayedLength() }) else this

    override fun handleAction(action: SageAction) {
        when (action) {
            PlaylistDetailAction.PlayAllClicked -> startSession(startingPosition = 0)

            PlaylistDetailAction.ShuffleClicked -> startSession(startingPosition = 0, shuffled = true)

            is PlaylistDetailAction.TrackClicked -> startSession(startingPosition = action.position)

            PlaylistDetailAction.EditClicked -> updateState { it.copy(isEditing = true) }

            // Leaving edit mode also closes any in-progress rename / delete prompt.
            PlaylistDetailAction.DoneClicked ->
                updateState { it.copy(isEditing = false, isRenaming = false, isConfirmingDelete = false) }

            // Open the inline rename field (swaps in for the Rename CTA); closes the delete prompt.
            PlaylistDetailAction.RenameClicked ->
                updateState { it.copy(isRenaming = true, isConfirmingDelete = false) }

            // Open the inline delete confirmation (swaps in for the Delete CTA); closes the rename field.
            PlaylistDetailAction.DeleteClicked ->
                updateState { it.copy(isConfirmingDelete = true, isRenaming = false) }

            is PlaylistDetailAction.TrackRemoved -> removeTrack(action.trackId)

            is SageAction.Reorder -> reorderTracks(action.fromIndex, action.toIndex)

            // The inline rename field confirmed: persist the new name and close it. (The action's
            // id is the rename row's sentinel; the playlist to rename is this screen's playlistId.)
            is SageAction.EditTextSubmitted -> renamePlaylist(action.text)

            is SageAction.EditTextCancelled -> updateState { it.copy(isRenaming = false) }

            // The inline delete confirmation confirmed / cancelled.
            is SageAction.ConfirmationConfirmed -> deletePlaylist()

            is SageAction.ConfirmationCancelled -> updateState { it.copy(isConfirmingDelete = false) }

            else -> Unit
        }
    }

    // A PLAYLIST session is resolved by the Director from the playlist id (contentId), like GAME; the
    // playlist name rides along as sourceName for the now-playing header. No tracks → nothing to play.
    private fun startSession(startingPosition: Int, shuffled: Boolean = false) {
        if (!state.value.tracks.hasContent()) return
        director.request(
            SessionRequest.Start(
                Session(
                    type = SessionType.PLAYLIST,
                    contentId = playlistId,
                    sourceName = (state.value.playlist as? LCE.Content)?.data?.name,
                    startingPosition = startingPosition,
                    shuffled = shuffled,
                ),
            ),
        )
    }

    private fun renamePlaylist(name: String) {
        updateState { it.copy(isRenaming = false) }
        viewModelScope.launch { playlists.renamePlaylist(playlistId, name) }
    }

    private fun deletePlaylist() {
        viewModelScope.launch {
            playlists.deletePlaylist(playlistId)
            emit(SageEvent.ShowSnackbar(stringProvider.getString(ChipboxStringId.PLAYLIST_DETAIL_DELETED), withDismissAction = true, source = "PlaylistDetail"))
            emit(SageEvent.NavigateBack(source = "PlaylistDetail"))
        }
    }

    private fun removeTrack(trackId: Long) {
        viewModelScope.launch {
            playlists.removeTrack(playlistId, trackId)
            telemetry.recordAction(ChipboxAction.PLAYLIST_TRACK_REMOVED)
        }
    }

    /**
     * Apply a completed drag. [fromIndex]/[toIndex] are positions in the rendered list, which in
     * edit mode is [PLAYLIST_EDIT_HEADER_ROWS] fixed CTA rows followed by the track rows — so shift
     * both into track space and clamp (a track dropped onto/above the CTAs lands at the ends).
     */
    private fun reorderTracks(fromIndex: Int, toIndex: Int) {
        val current = currentTrackIds() ?: return
        if (current.isEmpty()) return
        val from = (fromIndex - PLAYLIST_EDIT_HEADER_ROWS).coerceIn(0, current.lastIndex)
        val to = (toIndex - PLAYLIST_EDIT_HEADER_ROWS).coerceIn(0, current.lastIndex)
        if (from == to) return
        val reordered = current.toMutableList().apply { add(to, removeAt(from)) }
        viewModelScope.launch { playlists.setTrackOrder(playlistId, reordered) }
    }

    private fun currentTrackIds(): List<Long>? = (state.value.tracks as? LCE.Content)?.data?.map { it.id }

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    fun interface Factory : ManualViewModelAssistedFactory {
        fun create(@Assisted playlistId: Long): PlaylistDetailViewModel
    }

    private companion object {
        const val LOAD_OP = "playlist_detail.load"
    }
}
