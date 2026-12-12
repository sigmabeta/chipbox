package net.sigmabeta.chipbox.features.search.real

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.features.artistdetail.ArtistDetail
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.telemetry.ChipboxTelemetry
import net.sigmabeta.chipbox.common.ui.list.api.ChipboxListViewModel
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.di.AppScope
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.search.SearchPipeline
import net.sigmabeta.sage.search.SearchSubmission
import net.sigmabeta.sage.search.SearchTimings
import net.sigmabeta.sage.search.allSettled
import net.sigmabeta.sage.search.anyHasContent
import net.sigmabeta.sage.ui.StringProvider

private const val OP_HISTORY = "search.history"
private const val OP_GAMES = "search.games"
private const val OP_SONGS = "search.songs"
private const val OP_ARTISTS = "search.artists"

/** The screen name a `search_performed` Event carries. */
private const val SEARCH_SCREEN = "Search"

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Inject
class SearchViewModel(
    private val repository: Repository,
    private val director: Director,
    private val telemetry: ChipboxTelemetry,
    stringProvider: StringProvider,
    hatchet: Hatchet,
) : ChipboxListViewModel<SearchState>(
    SearchState(),
    stringProvider,
    hatchet,
) {
    // Debounce, minimum length, superseded-search cancellation and the settled-results history
    // gate (SAGE's defaults: 3 characters, 300 ms, 3 s).
    private val pipeline = SearchPipeline(
        scope = viewModelScope,
        search = { query -> searchAll(query) },
        failure = { _, cause -> SearchResults.failed(cause) },
        isSettled = { allSettled(it.games, it.songs, it.artists) },
        hasContent = { anyHasContent(it.games, it.songs, it.artists) },
        record = { query -> repository.addSearchHistory(query) },
        timings = SearchTimings(),
    )

    /** Counts one `search_performed` per settled submission; see [SearchTelemetryReporter]. */
    private val searchTelemetry = SearchTelemetryReporter { resultCount ->
        telemetry.recordSearch(resultCount = resultCount, screen = SEARCH_SCREEN)
    }

    init {
        observeSearchHistory()
        observeSubmission()
    }

    override fun handleAction(action: SageAction) {
        when (action) {
            // Clearing the box returns to the history view (drop the submitted query).
            is SearchAction.QueryChanged -> setQuery(action.query)

            // Refill the box; the pipeline's debounce submits it from here.
            is SearchAction.HistoryClicked -> setQuery(action.query)

            is SearchAction.HistoryRemoved -> viewModelScope.launch {
                repository.removeSearchHistory(action.id)
            }

            is SearchAction.GameClicked -> emit(
                ChipboxEvent.NavigateTo(GameDetail(action.gameId))
            )

            // Treat the whole song-results list as a setlist; start from the tapped song.
            is SearchAction.SongClicked -> {
                val setlist = (state.value.songResults as? LCE.Content)?.data
                    ?.map { it.id }
                    .orEmpty()
                val startingPosition = setlist.indexOf(action.trackId)
                if (startingPosition >= 0) {
                    director.request(
                        SessionRequest.StartSetlist(
                            setlist = setlist,
                            startingPosition = startingPosition,
                            sourceName = state.value.submittedQuery,
                        ),
                    )
                }
            }

            is SearchAction.ArtistClicked -> emit(
                ChipboxEvent.NavigateTo(ArtistDetail(action.artistId))
            )

            SearchAction.BackClicked -> emit(SageEvent.NavigateBack(source = "Search"))
        }
    }

    private fun observeSearchHistory() {
        viewModelScope.launch {
            repository.getSearchHistory().collect { data ->
                updateState { it.copy(history = data.toLce(OP_HISTORY)) }
            }
        }
    }

    private fun setQuery(text: String) {
        // Blank text leaves the submission at once (the pipeline does the same), back to the history view.
        updateState { it.copy(query = text) }
        pipeline.setQuery(text)
    }

    private fun observeSubmission() {
        pipeline.submission
            .onEach { submission ->
                // Results not in yet: show every section loading rather than a flash of "no results".
                val results = submission?.results ?: SearchResults.loading()
                updateState {
                    it.copy(
                        submittedQuery = submission?.query.orEmpty(),
                        gameResults = if (submission == null) LCE.Uninitialized else results.games,
                        songResults = if (submission == null) LCE.Uninitialized else results.songs,
                        artistResults = if (submission == null) LCE.Uninitialized else results.artists,
                    )
                }
                searchTelemetry.onSubmission(submission)
            }
            .launchIn(viewModelScope)
    }

    private fun searchAll(query: String): Flow<SearchResults> = combine(
        repository.searchGames(query).asSection(OP_GAMES),
        repository.searchSongs(query).asSection(OP_SONGS),
        repository.searchArtists(query).asSection(OP_ARTISTS),
        ::SearchResults,
    )

    // Loading until the repository says otherwise, so a section that is slow to emit doesn't hold
    // back the others.
    private fun <T> Flow<Data<List<T>>>.asSection(operation: String): Flow<LCE<List<T>>> =
        map { it.toLce(operation) }.onStart { emit(LCE.Loading(operation)) }
}

/**
 * Counts one `search_performed` per submitted query whose three sections have all reached their
 * final result — a zero-result search counts too, and the query text never leaves the device.
 *
 * The reported state is keyed on the submission, not on the pipeline's null-results emission that
 * starts one: a `StateFlow` may conflate that transition away, so a new query can arrive already
 * settled. A null submission retires the current one (nothing on screen, or the pipeline cleared),
 * so a query searched again later counts again.
 */
internal class SearchTelemetryReporter(private val record: (resultCount: Int) -> Unit) {
    /** The query whose settled results were reported; null when no submission is live. */
    private var reportedQuery: String? = null

    fun onSubmission(submission: SearchSubmission<SearchResults>?) {
        val results = submission?.results
        if (submission == null || results == null) {
            // Nothing on screen, or a new submission is starting: the next settled result counts.
            reportedQuery = null
            return
        }
        if (submission.query == reportedQuery || !isSettled(results)) return
        reportedQuery = submission.query
        record(rowCount(results))
    }

    private fun isSettled(results: SearchResults): Boolean =
        allSettled(results.games, results.songs, results.artists)

    private fun rowCount(results: SearchResults): Int =
        results.games.rowCount() + results.songs.rowCount() + results.artists.rowCount()
}

/** What a search found, section by section; each section settles on its own. */
internal data class SearchResults(
    val games: LCE<List<Game>>,
    val songs: LCE<List<Track>>,
    val artists: LCE<List<Artist>>,
) {
    companion object {
        fun loading() = SearchResults(
            LCE.Loading(OP_GAMES),
            LCE.Loading(OP_SONGS),
            LCE.Loading(OP_ARTISTS),
        )

        fun failed(cause: Throwable) = SearchResults(
            LCE.Error(OP_GAMES, cause),
            LCE.Error(OP_SONGS, cause),
            LCE.Error(OP_ARTISTS, cause),
        )
    }
}

private fun <T> Data<List<T>>.toLce(operation: String): LCE<List<T>> = when (this) {
    Data.Loading -> LCE.Loading(operation)
    Data.Empty -> LCE.Content(emptyList())
    is Data.Succeeded -> LCE.Content(data)
    is Data.Failed -> LCE.Error(operation, IllegalStateException(message))
}

/** How many rows a settled section found; an error section contributes none. */
private fun LCE<List<*>>.rowCount(): Int = (this as? LCE.Content)?.data?.size ?: 0
