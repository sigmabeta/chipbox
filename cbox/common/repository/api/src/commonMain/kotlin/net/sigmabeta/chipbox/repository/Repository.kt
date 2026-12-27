package net.sigmabeta.chipbox.repository

import kotlinx.coroutines.flow.Flow
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.SearchHistory
import net.sigmabeta.chipbox.models.Track

interface Repository {
    // Lists
    /**
     * Every artist in the library, ordered by name.
     *
     * Pass [limit] to load only a page of the catalog and [offset] to skip that many rows from the
     * start — the groundwork for paginated/lazy loading on large libraries. The defaults
     * ([limit] = null, [offset] = 0) load the whole catalog in one emission, matching the original
     * behaviour, so existing callers are unaffected. A null [limit] means "no upper bound"; [offset]
     * still applies when [limit] is null.
     */
    fun getAllArtists(
        withTracks: Boolean = false,
        withGames: Boolean = false,
        limit: Int? = null,
        offset: Int = 0
    ): Flow<Data<List<Artist>>>

    /**
     * Every game in the library, ordered by title.
     *
     * Pass [limit] to load only a page of the catalog and [offset] to skip that many rows from the
     * start — the groundwork for paginated/lazy loading on large libraries. The defaults
     * ([limit] = null, [offset] = 0) load the whole catalog in one emission, matching the original
     * behaviour, so existing callers are unaffected. A null [limit] means "no upper bound"; [offset]
     * still applies when [limit] is null.
     */
    fun getAllGames(
        withTracks: Boolean = false,
        withArtists: Boolean = false,
        limit: Int? = null,
        offset: Int = 0
    ): Flow<Data<List<Game>>>

    /**
     * Every track in the library, ordered by title.
     *
     * Pass [limit] to load only a page of the catalog and [offset] to skip that many rows from the
     * start — the groundwork for paginated/lazy loading on large libraries. The defaults
     * ([limit] = null, [offset] = 0) load the whole catalog in one emission, matching the original
     * behaviour, so existing callers are unaffected. A null [limit] means "no upper bound"; [offset]
     * still applies when [limit] is null.
     */
    fun getAllTracks(
        withGame: Boolean = false,
        withArtists: Boolean = false,
        limit: Int? = null,
        offset: Int = 0
    ): Flow<Data<List<Track>>>

    /**
     * Every track id in the library, in the same order as [getAllTracks] (title, then id).
     *
     * Pass [minLengthMs] to keep only tracks at least that long — the length filter runs in the
     * query, so callers that only need ids never load the full track rows. [Data.Empty] when no
     * track matches.
     */
    fun getAllTrackIds(minLengthMs: Long? = null): Flow<Data<List<Long>>>

    // Resolve a known set of tracks by id. Use this instead of filtering [getAllTracks] when a
    // caller already has the ids (e.g. play-history surfaces): it hydrates only the requested rows
    // rather than the whole library. Order is unspecified — re-sort by the id list if needed.
    fun getTracksByIds(
        ids: List<Long>,
        withGame: Boolean = false,
        withArtists: Boolean = false
    ): Flow<Data<List<Track>>>

    // Resolve a known set of games by id — the games analogue of [getTracksByIds]. Use this instead
    // of filtering [getAllGames] when a caller already has the ids (e.g. most-played surfaces): it
    // hydrates only the requested rows rather than the whole catalog. Order is unspecified.
    fun getGamesByIds(
        ids: List<Long>,
        withTracks: Boolean = false,
        withArtists: Boolean = false
    ): Flow<Data<List<Game>>>

    // Resolve a known set of artists by id — the artists analogue of [getTracksByIds]. Use this
    // instead of filtering [getAllArtists] when a caller already has the ids. Order is unspecified.
    fun getArtistsByIds(
        ids: List<Long>,
        withTracks: Boolean = false,
        withGames: Boolean = false
    ): Flow<Data<List<Artist>>>

    suspend fun getTracksForGame(
        id: Long,
        withGame: Boolean = false,
        withArtists: Boolean = false
    ): List<Track>

    suspend fun getTracksForArtist(
        id: Long,
        withGame: Boolean = false,
        withArtists: Boolean = false
    ): List<Track>

    suspend fun getTracksForPlatform(
        platform: Platform,
        withGame: Boolean = false,
        withArtists: Boolean = false
    ): List<Track>

    fun getGamesForPlatform(platform: Platform): Flow<Data<List<Game>>>

    /**
     * A surgical pick for the Home "recently added" row: a random sample of up to [limit] games
     * whose `dateAdded` falls within the last [withinMs] (relative to now), newest-window only.
     *
     * Backed by a single bounded, indexed query — Home rows must render fast, so implementations
     * MUST NOT materialize the whole catalog and filter in memory. Re-emits when the library
     * changes. Emits [Data.Empty] when nothing falls inside the window.
     */
    fun getRecentlyAddedGames(limit: Int, withinMs: Long): Flow<Data<List<Game>>>

    /**
     * A surgical pick for the Home "New to You" row: a random sample of up to [limit] games whose id
     * is NOT in [playedGameIds] (the set of games the user has played, sourced from the playback
     * history database — the two live in separate databases, so the caller supplies the exclusion
     * set). An empty [playedGameIds] means nothing has been played yet, so every game is eligible.
     *
     * Backed by a single bounded query — Home rows must render fast, so implementations MUST NOT
     * materialize the whole catalog and filter in memory. Re-emits when the library changes. Emits
     * [Data.Empty] when there are no unplayed games.
     */
    fun getUnplayedGames(playedGameIds: List<Long>, limit: Int): Flow<Data<List<Game>>>

    fun getAvailablePlatforms(): Flow<Data<List<Platform>>>

    // Individual models
    fun getGame(
        id: Long,
        withTracks: Boolean = false,
        withArtists: Boolean = false
    ): Flow<Data<Game?>>

    fun getArtist(
        id: Long,
        withTracks: Boolean = false,
        withGames: Boolean = false
    ): Flow<Data<Artist?>>

    /**
     * Pre-scan snapshot of every stored game's folder signature and track count, keyed by
     * [RawGame.folderKey]. The scanner loads this once and uses it to skip re-reading folders whose
     * recomputed signature matches.
     */
    suspend fun folderSnapshots(): Map<String, FolderSnapshot>

    /**
     * Idempotently reconcile one scanned game (identified by [RawGame.folderKey]) into the library:
     * insert it if new, otherwise update its metadata and reconcile its tracks by (path,
     * trackNumber) — adding new songs, updating changed ones, deleting songs no longer present —
     * and refresh its artist links. Safe to call concurrently for distinct folders.
     *
     * Returns the game's id plus what actually happened, so the scanner can raise the right
     * `ScannerEvent` (and carry the id for navigation): [GameWriteResult.ADDED] for a new game,
     * [GameWriteResult.UPDATED] when an existing game meaningfully changed, [GameWriteResult.UNCHANGED]
     * when re-scanning produced identical data.
     */
    suspend fun upsertGame(rawGame: RawGame): GameWriteOutcome

    /**
     * Sweep step of an idempotent scan: delete every game whose folder was not seen this scan
     * (cascading its tracks and joins), then drop any artists left with no tracks. [keptFolderKeys]
     * is the set of [RawGame.folderKey]s that produced a game during the scan.
     *
     * Returns the titles of the games that were removed, so the scanner can raise a
     * `ScannerEvent.GameRemoved` for each.
     */
    suspend fun pruneGames(keptFolderKeys: Set<String>): List<String>

    /**
     * Save what loop detector version [detectorVersion] found for one track: [detectedLengthMs], or
     * null when it found neither a loop nor an end. Both must be positive.
     *
     * The stored result is always that version's own. Null for a track an earlier version did
     * measure withdraws that length: the track goes back to the default one, as if it had never been
     * detected. The fade is left alone either way.
     *
     * Only a track that [Track.hasMadeUpLength] changes: its length source is `DEFAULT` or `DETECTED`,
     * or `UNKNOWN` with exactly the default length. It is `DETECTED` or `DEFAULT` afterwards. A length
     * known to be the file's own, or any other of unrecorded origin, is never overwritten.
     *
     * [expectedFileStamp] is the [Track.fileStamp] read before the search began. A search takes minutes,
     * and a rescan may store a new version of the file meanwhile; the result is then for the old one, so
     * a stamp that no longer matches changes nothing. Two empty stamps match, but the next rescan that
     * reads the track replaces the result with what the file says. That is always so for a track stored
     * with an `UNKNOWN` source, whose stamp is empty: a real length of exactly the default comes back as
     * `FILE`, and a made-up one becomes `DEFAULT` and is searched once more.
     *
     * Returns whether the track was changed.
     */
    suspend fun saveLoopSearch(
        trackId: Long,
        expectedFileStamp: String,
        detectorVersion: Int,
        detectedLengthMs: Long?,
    ): Boolean

    suspend fun getTrack(
        id: Long,
        withGame: Boolean = false,
        withArtists: Boolean = false
    ): Track?

    /**
     * One-shot uniform-random pick across the catalog. Returns null only when the catalog is
     * empty — the random "shuffle me one thing" UX (Home RNG row, etc.) calls these every tap.
     * Bytes-served Repositories (RemoteRepository over HTTP) must do the random pick
     * server-side; the alternative (fetch everything, randomOrNull locally) would round-trip
     * the whole catalog on every click.
     */
    suspend fun getRandomTrack(): Track?

    suspend fun getRandomGame(): Game?

    suspend fun getRandomArtist(): Artist?

    /**
     * Total number of games in the library. Paired with [getGameAtIndex] to pick one game by a
     * stable index without materializing the catalog — e.g. a deterministic daily pick:
     * `getGameAtIndex(seed % getGameCount())`.
     */
    suspend fun getGameCount(): Int

    /**
     * The game at [index] in a stable order (by id), or null if [index] is out of range. The cheap
     * half of the count-then-fetch pick described on [getGameCount].
     */
    suspend fun getGameAtIndex(index: Int): Game?

    suspend fun clearLibrary()

    // Search
    fun searchGames(query: String): Flow<Data<List<Game>>>

    fun searchSongs(query: String): Flow<Data<List<Track>>>

    fun searchArtists(query: String): Flow<Data<List<Artist>>>

    // Search history
    fun getSearchHistory(): Flow<Data<List<SearchHistory>>>

    suspend fun addSearchHistory(query: String)

    suspend fun removeSearchHistory(id: Long)
}
