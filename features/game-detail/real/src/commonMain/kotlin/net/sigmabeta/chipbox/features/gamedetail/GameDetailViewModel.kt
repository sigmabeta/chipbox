package net.sigmabeta.chipbox.features.gamedetail

import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ManualViewModelAssistedFactoryKey
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.appcomm.ChipboxEvent.NavigateTo
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListViewModel
import net.sigmabeta.chipbox.favorites.FavoritesRepository
import net.sigmabeta.chipbox.features.artistdetail.ArtistDetail
import net.sigmabeta.chipbox.features.playlists.Playlists
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.chipbox.telemetry.ChipboxDetailName
import net.sigmabeta.chipbox.telemetry.FavoriteKind
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.telemetry.Telemetry
import net.sigmabeta.sage.telemetry.TelemetryDetail
import net.sigmabeta.sage.ui.StringProvider

// `gameId` is the only route arg; took it as `@Assisted` directly after the AndroidX-nav
// removal — `SavedStateHandle.toRoute<GameDetail>()` only existed because the typed route
// args travelled through the NavBackStackEntry's saved state. Voyager pushes typed Screen
// instances instead, so the Screen passes `gameId` to the [Factory] explicitly.
@AssistedInject
class GameDetailViewModel(
    @Assisted private val gameId: Long,
    private val repository: Repository,
    private val director: Director,
    private val favorites: FavoritesRepository,
    private val telemetry: Telemetry,
    stringProvider: StringProvider,
    hatchet: Hatchet,
) : ChipboxListViewModel<GameDetailState>(
    GameDetailState(),
    stringProvider,
    hatchet,
) {

    init {
        viewModelScope.launch {
            repository
                .getGame(gameId, withTracks = true, withArtists = true)
                .collect(::onGameData)
        }

        viewModelScope.launch {
            director.metadataState().collect { track ->
                updateState { it.copy(playingTrackId = track?.id) }
            }
        }

        viewModelScope.launch {
            favorites.isGameFavorite(gameId).collect { favorite ->
                updateState { it.copy(isFavorite = favorite) }
            }
        }
    }

    override fun handleAction(action: SageAction) {
        when (action) {
            GameDetailAction.PlayAllClicked -> startSession(startingPosition = 0)
            GameDetailAction.ShuffleAllClicked -> startSession(startingPosition = 0, shuffled = true)
            is GameDetailAction.TrackClicked -> startSession(startingPosition = action.position)
            is GameDetailAction.ArtistClicked -> emit(NavigateTo(ArtistDetail(action.id)))
            GameDetailAction.AddToFavoritesClicked -> toggleFavorite()
            GameDetailAction.AddToPlaylistClicked -> addToPlaylist()
            else -> Unit
        }
    }

    private fun addToPlaylist() {
        // Hand the playlist picker every track on this screen; no-op until the tracks have loaded.
        val trackIds = (state.value.tracks as? LCE.Content)?.data?.map { it.id }
        if (trackIds.isNullOrEmpty()) return
        // Suggest a name for a new playlist made from this game, e.g. "From game Street Fighter II".
        val title = (state.value.game as? LCE.Content)?.data?.title
        val suggestedName = title?.let {
            stringProvider.getStringOneArg(ChipboxStringId.PLAYLISTS_NAME_FROM_GAME, it)
        }
        emit(NavigateTo(Playlists(trackIds, suggestedName)))
    }

    private fun toggleFavorite() {
        viewModelScope.launch {
            favorites.setGameFavorite(gameId, !state.value.isFavorite)
            telemetry.recordAction(
                ChipboxAction.FAVORITE_TOGGLED,
                TelemetryDetail.of(ChipboxDetailName.KIND, FavoriteKind.GAME),
            )
        }
    }

    private fun startSession(startingPosition: Int, shuffled: Boolean = false) {
        val session = Session(
            type = SessionType.GAME,
            contentId = gameId,
            startingPosition = startingPosition,
            shuffled = shuffled,
        )
        director.request(SessionRequest.Start(session))
    }

    private fun onGameData(data: Data<net.sigmabeta.chipbox.models.Game?>) {
        when (data) {
            Data.Loading -> updateState {
                it.copy(
                    game = LCE.Loading(LOAD_OP),
                    tracks = LCE.Loading(LOAD_OP),
                    artists = LCE.Loading(LOAD_OP),
                    notFound = false,
                )
            }

            Data.Empty -> updateState {
                it.copy(
                    game = LCE.Uninitialized,
                    tracks = LCE.Uninitialized,
                    artists = LCE.Uninitialized,
                    notFound = true,
                )
            }

            is Data.Succeeded -> {
                val game = data.data ?: return
                updateState {
                    it.copy(
                        game = LCE.Content(game),
                        tracks = LCE.Content(game.tracks.orEmpty()),
                        artists = LCE.Content(game.artists.orEmpty()),
                        notFound = false,
                    )
                }
            }

            is Data.Failed -> updateState {
                val err = IllegalStateException(data.message)
                it.copy(
                    game = LCE.Error(LOAD_OP, err),
                    tracks = LCE.Error(LOAD_OP, err),
                    artists = LCE.Error(LOAD_OP, err),
                    notFound = false,
                )
            }
        }
    }

    @AssistedFactory
    @ManualViewModelAssistedFactoryKey
    @ContributesIntoMap(AppScope::class)
    fun interface Factory : ManualViewModelAssistedFactory {
        fun create(@Assisted gameId: Long): GameDetailViewModel
    }

    private companion object {
        const val LOAD_OP = "game_detail.load"
    }
}
