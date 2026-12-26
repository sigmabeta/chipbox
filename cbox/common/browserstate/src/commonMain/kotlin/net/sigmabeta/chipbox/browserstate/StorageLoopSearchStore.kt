package net.sigmabeta.chipbox.browserstate

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import net.sigmabeta.sage.storage.common.Storage
import kotlin.concurrent.Volatile

/**
 * Loop search results over browser `localStorage` (through [VersionedStorageStore]), because the server
 * takes no writes from the web app. Bounded to the newest [LoopSearchState.MAX_ENTRIES] tracks and
 * cross-tab-live. Writes are non-throwing; a quota failure surfaces as a [BrowserStateEvent].
 */
class StorageLoopSearchStore(
    private val store: VersionedStorageStore<LoopSearchState>,
) {
    constructor(
        storage: Storage,
        events: BrowserStateEvents,
    ) : this(
        storage.versionedStore(
            key = BrowserStateKeys.LOOP_SEARCHES,
            codec = BrowserStateCodecs.loopSearches,
            emptyValue = LoopSearchState(),
            events = events,
        ),
    )

    private class Indexed(val state: LoopSearchState, val results: LoopSearchResults)

    /** The results last handed out. The store returns one instance until what is stored changes. */
    @Volatile
    private var indexed: Indexed? = null

    /** The saved results, and again whenever they change. Every reader shares one parse of them. */
    fun results(): Flow<LoopSearchResults> = store.values().map(::resultsOf)

    /** Saves [entry] over any other for its track id. False when it is not valid or storage refused it. */
    suspend fun save(entry: LoopSearchEntry): Boolean =
        entry.isValid && store.update { it.withEntry(entry) } != null

    private fun resultsOf(state: LoopSearchState): LoopSearchResults {
        indexed?.let { if (it.state === state) return it.results }
        return LoopSearchResults(state).also { indexed = Indexed(state, it) }
    }
}
