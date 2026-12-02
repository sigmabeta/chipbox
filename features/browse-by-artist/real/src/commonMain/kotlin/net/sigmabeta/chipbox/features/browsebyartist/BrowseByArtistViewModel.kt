package net.sigmabeta.chipbox.features.browsebyartist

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
import net.sigmabeta.chipbox.appcomm.ChipboxEvent.NavigateTo
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListViewModel
import net.sigmabeta.chipbox.features.artistdetail.ArtistDetail
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.list.PagedWindowController
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.ui.StringProvider

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
class BrowseByArtistViewModel @Inject constructor(
    private val repository: Repository,
    stringProvider: StringProvider,
    hatchet: Hatchet,
) : ChipboxListViewModel<BrowseByArtistState>(
    BrowseByArtistState(),
    stringProvider,
    hatchet,
) {

    // Pages the name-ordered catalog: one request at a time, rows distinct by id, rows kept when a
    // later page fails, and paging stops at a short or empty page.
    private val pages = PagedWindowController(
        scope = viewModelScope,
        operationName = LOAD_OP,
        pageSize = state.value.paginationType.pageSize,
        idOf = Artist::id,
    ) { offset, limit ->
        repository.getAllArtists(limit = limit, offset = offset).firstPage(LOAD_OP)
    }

    init {
        pages.windows.onEach { window -> updateState { it.copy(window = window) } }.launchIn(viewModelScope)
        pages.open()
    }

    override fun handleAction(action: SageAction) {
        when (action) {
            is BrowseByArtistAction.ArtistClicked -> emit(NavigateTo(ArtistDetail(action.id)))

            SageAction.LoadMoreRequested -> pages.loadMore()

            SageAction.LoadPreviousRequested -> pages.loadPrevious()

            // Entry-at-offset seam: open the window around a target page. No route sends this yet;
            // it's the hook for a future "jump-to" entry, and the tests use it to exercise prepend.
            is SageAction.InitWithPageNumber -> pages.openPage(action.pageNumber)

            else -> Unit
        }
    }

    private companion object {
        const val LOAD_OP = "browse_by_artist.load"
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
