package net.sigmabeta.chipbox.features.browsealltracks

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListViewModel
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.list.PagedWindowController
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.ui.StringProvider

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
class BrowseAllTracksViewModel @Inject constructor(
    private val repository: Repository,
    private val director: Director,
    stringProvider: StringProvider,
    hatchet: Hatchet,
) : ChipboxListViewModel<BrowseAllTracksState>(
    BrowseAllTracksState(),
    stringProvider,
    hatchet,
) {

    // Pages the title-ordered catalog: one request at a time, rows distinct by id, rows kept when a
    // later page fails, and paging stops at a short or empty page.
    private val pages = PagedWindowController(
        scope = viewModelScope,
        operationName = LOAD_OP,
        pageSize = state.value.paginationType.pageSize,
        idOf = Track::id,
    ) { offset, limit ->
        repository.getAllTracks(withGame = true, limit = limit, offset = offset).firstPage(LOAD_OP)
    }

    init {
        pages.windows.onEach { window -> updateState { it.copy(window = window) } }.launchIn(viewModelScope)
        pages.open()

        viewModelScope.launch {
            director.metadataState().collect { track ->
                updateState { it.copy(playingTrackId = track?.id) }
            }
        }
    }

    override fun handleAction(action: SageAction) {
        when (action) {
            // Start on the clicked row's own track: the director resolves the id against the
            // catalog-ordered setlist, so a duplicate the window dropped cannot shift it.
            is BrowseAllTracksAction.TrackClicked ->
                startSession(startingPosition = action.position, startingTrackId = action.trackId)

            BrowseAllTracksAction.ShuffleAllClicked -> startSession(startingPosition = 0, shuffled = true)

            SageAction.LoadMoreRequested -> pages.loadMore()

            SageAction.LoadPreviousRequested -> pages.loadPrevious()

            // Entry-at-offset seam: open the window around a target page. No route sends this yet;
            // it's the hook for a future "resume where I left off" / jump-to entry, and the tests
            // use it to exercise prepend.
            is SageAction.InitWithPageNumber -> pages.openPage(action.pageNumber)

            else -> Unit
        }
    }

    private fun startSession(startingPosition: Int, startingTrackId: Long? = null, shuffled: Boolean = false) {
        val session = Session(
            type = SessionType.ALL_TRACKS,
            contentId = 0L,
            startingTrackId = startingTrackId,
            startingPosition = startingPosition,
            shuffled = shuffled,
        )
        director.request(SessionRequest.Start(session))
    }

    private companion object {
        const val LOAD_OP = "browse_all_tracks.load"
    }
}

/** The repository's first settled answer for one page, as the [LCE] a [PagedWindowController] takes. */
private suspend fun <T> Flow<Data<List<T>>>.firstPage(operation: String): LCE<List<T>> =
    when (val data = first { it !is Data.Loading }) {
        is Data.Succeeded -> LCE.Content(data.data)
        Data.Empty -> LCE.Content(emptyList())
        is Data.Failed -> LCE.Error(operation, IllegalStateException(data.message))
        Data.Loading -> error("unreachable: Loading is filtered out")
    }
