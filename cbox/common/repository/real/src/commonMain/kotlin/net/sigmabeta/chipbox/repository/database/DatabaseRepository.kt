package net.sigmabeta.chipbox.repository.database

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.sigmabeta.chipbox.database.dao.ArtistDao
import net.sigmabeta.chipbox.database.dao.GameArtistDao
import net.sigmabeta.chipbox.database.dao.GameDao
import net.sigmabeta.chipbox.database.dao.SearchHistoryDao
import net.sigmabeta.chipbox.database.dao.TrackArtistDao
import net.sigmabeta.chipbox.database.dao.TrackDao
import net.sigmabeta.chipbox.entities.ArtistEntity
import net.sigmabeta.chipbox.entities.GameEntity
import net.sigmabeta.chipbox.entities.SearchHistoryEntity
import net.sigmabeta.chipbox.entities.TrackEntity
import net.sigmabeta.chipbox.entities.joins.GameArtistJoin
import net.sigmabeta.chipbox.entities.joins.TrackArtistJoin
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.SearchHistory
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.models.decodeChainFiles
import net.sigmabeta.chipbox.models.encodeChainFiles
import net.sigmabeta.chipbox.perf.traceAsync
import net.sigmabeta.chipbox.repository.ARTIST_NAME_DELIMITERS
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.FolderSnapshot
import net.sigmabeta.chipbox.repository.GameWriteOutcome
import net.sigmabeta.chipbox.repository.GameWriteResult
import net.sigmabeta.chipbox.repository.RawGame
import net.sigmabeta.chipbox.repository.RawTrack
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.SampleSeed
import net.sigmabeta.sage.logging.Hatchet

/**
 * Room KMP makes every non-Flow DAO method `suspend` on non-Android targets, so every method
 * that called a `*Sync` DAO query (including the `toArtist`/`toGame`/`toTrack` model converters
 * that fan out for `withTracks`/`withGames`/`withArtists` joins) is now `suspend` too. The
 * standard-library `Iterable.map` can't accept a suspending transform, so [suspendMap] does
 * the obvious `for`-loop equivalent.
 */
@OptIn(ExperimentalAtomicApi::class, ExperimentalTime::class)
class DatabaseRepository(
    private val artistDao: ArtistDao,
    private val gameDao: GameDao,
    private val trackDao: TrackDao,
    private val gameArtistDao: GameArtistDao,
    private val trackArtistDao: TrackArtistDao,
    private val searchHistoryDao: SearchHistoryDao,
    private val hatchet: Hatchet,
    private val dispatcher: CoroutineDispatcher,
    gameCacheSize: Int = DEFAULT_GAME_CACHE_SIZE,
    artistCacheSize: Int = DEFAULT_ARTIST_CACHE_SIZE,
    trackListCacheSize: Int = DEFAULT_TRACK_LIST_CACHE_SIZE,
    // Seeds the sampled Home rows (recently added, unplayed). The benchmark build fixes it so
    // every launch shows the same games; everything else draws a fresh one per query.
    private val sampleSeed: SampleSeed = SampleSeed.Random,
) : Repository {

    // Hydration fans out one DAO roundtrip per row. The leaf entities — artists and games — are
    // cached by their OWN id, not by the parent's, because the reuse is at the entity level: one
    // artist appears across many tracks/games, one game across an artist's many games. The artist
    // resolvers fetch only the relevant artist ids (cheap join) and resolve each through
    // [artistByIdCache], so a shared artist is read once and reused for the rest of the screen;
    // games-for-artist does the same through [gameByIdCache]. Track lists stay keyed by parent id
    // (tracks aren't shared enough to dedup) — those caches pay off mainly on revisit. Every
    // mutation calls invalidateCaches() to stay coherent with Room's Flow re-emissions.
    private val gameByIdCache = LruCache<Long, Game>(gameCacheSize, "gameById", hatchet)
    private val artistByIdCache = LruCache<Long, Artist>(artistCacheSize, "artistById", hatchet)
    private val tracksForGameCache = LruCache<Long, List<Track>>(trackListCacheSize, "tracksForGame", hatchet)
    private val tracksForArtistCache = LruCache<Long, List<Track>>(trackListCacheSize, "tracksForArtist", hatchet)

    // Counts saved loop searches. Room re-emits a game or artist query only when its own table
    // changes, and saving a length touches just `track`, so flows that hydrate track lists watch this.
    private val loopSearchSaves = MutableStateFlow(0)

    // upsertGame runs on the scanner's IO coroutine and its DAO calls suspend (Room KMP makes them
    // suspend off-Android), so begin/end can resume on different threads — trace with `traceAsync`,
    // which needs a cookie unique among concurrently-open same-named sections.
    private val traceCookies = AtomicInt(0)

    private fun nextCookie() = traceCookies.fetchAndAdd(1)

    // Serializes the get-or-create-artist step across concurrent upsertGame calls. The scanner
    // processes folders in parallel; the unique index on artist.name is the backstop, and this
    // mutex keeps the lookup-then-insert from racing (and failing that constraint) in the first
    // place.
    private val artistWriteMutex = Mutex()

    // Held by [saveLoopSearch], and by a scan only while it re-reads and rewrites existing track rows
    // ([rewriteTracks]), so a search saved while its folder is being scanned isn't written over.
    private val trackRewriteMutex = Mutex()

    override fun getAllArtists(
        withTracks: Boolean,
        withGames: Boolean,
        limit: Int?,
        offset: Int
    ): Flow<Data<List<Artist>>> = setupFlow(
        {
            val rows = if (limit == null && offset == 0) {
                artistDao.getAll()
            } else {
                artistDao.getAllPaged(limit ?: -1, offset)
            }
            rows.refreshingTracks(withTracks)
        },
        { list -> list.suspendMap { it.toArtist(withTracks, withGames) } }
    )

    override fun getAllGames(withTracks: Boolean, withArtists: Boolean, limit: Int?, offset: Int) = setupFlow(
        {
            val rows = if (limit == null && offset == 0) {
                gameDao.getAll()
            } else {
                gameDao.getAllPaged(limit ?: -1, offset)
            }
            rows.refreshingTracks(withTracks)
        },
        { list -> list.suspendMap { it.toGame(withTracks, withArtists) } }
    )

    override fun getAllTracks(
        withGame: Boolean,
        withArtists: Boolean,
        limit: Int?,
        offset: Int
    ) = setupFlow(
        {
            if (limit == null && offset == 0) {
                trackDao.getAll()
            } else {
                trackDao.getAllPaged(limit ?: -1, offset)
            }
        },
        { list -> list.suspendMap { it.toTrack(withGame, withArtists) } }
    )

    override fun getAllTrackIds(minLengthMs: Long?) = setupFlow(
        {
            if (minLengthMs == null) trackDao.getAllIds() else trackDao.getAllIdsMinLength(minLengthMs)
        },
        { ids -> ids }
    )

    override fun getTracksByIds(ids: List<Long>, withGame: Boolean, withArtists: Boolean) = setupFlow(
        { trackDao.getTracksByIds(ids) },
        { list -> list.suspendMap { it.toTrack(withGame, withArtists) } }
    )

    override fun getGamesByIds(ids: List<Long>, withTracks: Boolean, withArtists: Boolean) = setupFlow(
        { gameDao.getGamesByIds(ids).refreshingTracks(withTracks) },
        { list -> list.suspendMap { it.toGame(withTracks, withArtists) } }
    )

    override fun getArtistsByIds(ids: List<Long>, withTracks: Boolean, withGames: Boolean) = setupFlow(
        { artistDao.getArtistsByIds(ids).refreshingTracks(withTracks) },
        { list -> list.suspendMap { it.toArtist(withTracks, withGames) } }
    )

    override suspend fun getTracksForGame(
        id: Long,
        withGame: Boolean,
        withArtists: Boolean
    ): List<Track> = trackDao
        .getTracksForGameSync(id)
        .suspendMap { entity -> entity.toTrack(withGame, withArtists) }

    override suspend fun getTracksForArtist(
        id: Long,
        withGame: Boolean,
        withArtists: Boolean
    ): List<Track> = trackArtistDao
        .getTracksForArtistSync(id)
        .suspendMap { entity -> entity.toTrack(withGame, withArtists) }

    override suspend fun getTracksForPlatform(
        platform: Platform,
        withGame: Boolean,
        withArtists: Boolean
    ): List<Track> = trackDao
        .getTracksForPlatformSync(platform.name)
        .suspendMap { entity -> entity.toTrack(withGame, withArtists) }

    override fun getGamesForPlatform(platform: Platform) = setupFlow(
        { gameDao.getGamesForPlatform(platform.name) },
        { list -> list.suspendMap { it.toGame() } }
    )

    override fun getRecentlyAddedGames(limit: Int, withinMs: Long) = setupFlow(
        { gameDao.getRecentlyAdded(currentTimeMillis() - withinMs, limit, sampleSeed.next()) },
        { list -> list.suspendMap { it.toGame() } }
    )

    override fun getUnplayedGames(playedGameIds: List<Long>, limit: Int) = setupFlow(
        { gameDao.getUnplayed(playedGameIds, limit, sampleSeed.next()) },
        { list -> list.suspendMap { it.toGame() } }
    )

    override fun getAvailablePlatforms() = setupFlow(
        { trackDao.getDistinctPlatforms() },
        { list -> list.map { Platform.valueOf(it) } }
    )

    override fun getGame(id: Long, withTracks: Boolean, withArtists: Boolean) = setupFlowWithId(
        id,
        { gameDao.getGame(id).refreshingTracks(withTracks) },
        { it?.toGame(withTracks, withArtists) }
    )

    override fun getArtist(
        id: Long,
        withTracks: Boolean,
        withGames: Boolean
    ): Flow<Data<Artist?>> = setupFlowWithId(
        id,
        { artistDao.getArtist(id).refreshingTracks(withTracks) },
        { it?.toArtist(withTracks, withGames) }
    )

    override suspend fun getTrack(
        id: Long,
        withGame: Boolean,
        withArtists: Boolean
    ): Track? = trackDao
        .getTrackSync(id)
        ?.toTrack(withGame, withArtists)

    // Random picks — `ORDER BY RANDOM() LIMIT 1` is constant-roundtrip vs the
    // fetch-everything-then-randomOrNull anti-pattern Home used to do. Returns null only when
    // the table is empty.
    override suspend fun getRandomTrack(): Track? =
        trackDao.getRandom()?.toTrack(withGame = false, withArtists = false)

    override suspend fun getRandomGame(): Game? =
        gameDao.getRandom()?.toGame(withTracks = false, withArtists = false)

    override suspend fun getGameCount(): Int = gameDao.count()

    override suspend fun getGameAtIndex(index: Int): Game? =
        gameDao.getAtOffset(index)?.toGame(withTracks = false, withArtists = false)

    override suspend fun getRandomArtist(): Artist? =
        artistDao.getRandom()?.toArtist(withTracks = false, withGames = false)

    override suspend fun folderSnapshots(): Map<String, FolderSnapshot> {
        // Reader versions are keyed by (folder, extension); fold them into a per-folder map so the
        // scanner can invalidate just the folders containing a format whose reader was bumped.
        val readerVersionsByFolder = gameDao.getReaderVersionRows()
            .groupBy({ it.folderKey }, { it.extension to it.readerVersion })
        return gameDao.getSignatureRows().associate { row ->
            row.folderKey to FolderSnapshot(
                signature = row.signature,
                trackCount = row.trackCount,
                scannerVersion = row.scannerVersion,
                readerVersions = readerVersionsByFolder[row.folderKey].orEmpty().toMap(),
            )
        }
    }

    override suspend fun upsertGame(rawGame: RawGame): GameWriteOutcome =
        when (val existing = gameDao.getByFolderKeySync(rawGame.folderKey)) {
            null -> GameWriteOutcome(insertNewGame(rawGame), GameWriteResult.ADDED)
            else -> GameWriteOutcome(existing.id, updateExistingGame(existing, rawGame))
        }

    private suspend fun insertNewGame(rawGame: RawGame): Long {
        val now = currentTimeMillis()
        val gameId = traceAsync(TRACE_INSERT_GAME, nextCookie()) {
            gameDao.insert(
                GameEntity(
                    title = rawGame.title,
                    photoUrl = rawGame.photoUrl,
                    folderKey = rawGame.folderKey,
                    folderSignature = rawGame.folderSignature,
                    copyright = rawGame.copyright,
                    releaseDate = rawGame.releaseDate,
                    genre = rawGame.genre,
                    titleJp = rawGame.titleJp,
                    dateAdded = now,
                    dateLastUpdated = now,
                )
            )
        }
        val artistsByName = resolveGameArtists(rawGame)

        // A content-addressed extracted path can outlive the game that first owned it (the admin
        // renames the folder, or deletes the owner and keeps the duplicate). Those rows still
        // satisfy the unique (path, trackNumber) index, so adopt them into this game — preserving
        // their ids, and therefore playlists/queue/favorites — instead of inserting and failing.
        val staleByKey = tracksForPaths(rawGame.tracks.map { it.path }).associateBy { it.path to it.trackNumber }
        val idByTrackKey = HashMap<Pair<String, Int>, Long>(rawGame.tracks.size)
        val toInsert = mutableListOf<RawTrack>()
        val toAdopt = mutableListOf<TrackEntity>()
        for (raw in rawGame.tracks) {
            val key = raw.trackKey()
            val existing = staleByKey[key]
            if (existing == null) {
                toInsert += raw
            } else {
                toAdopt += raw.toTrackEntity(gameId, now).copy(id = existing.id)
                idByTrackKey[key] = existing.id
            }
        }
        if (toAdopt.isNotEmpty()) {
            rewriteTracks(toAdopt, now)
        }
        // One batched insert for the remaining tracks (a single transaction / commit); the returned
        // ids line up with toInsert by index.
        if (toInsert.isNotEmpty()) {
            val trackIds = traceAsync(TRACE_INSERT_TRACKS, nextCookie()) {
                trackDao.insertAll(toInsert.map { it.toTrackEntity(gameId, now) })
            }
            toInsert.forEachIndexed { index, raw -> idByTrackKey[raw.trackKey()] = trackIds[index] }
        }
        // Adopted rows now belong to this game; replacing their links means a changed m3u credit does
        // not leave the old joins behind.
        linkArtists(gameId, rawGame, idByTrackKey, artistsByName, relinkedTrackIds = toAdopt.map { it.id })
        invalidateCaches()
        return gameId
    }

    /**
     * Existing rows, from any game, with one of [paths]. A content-addressed extracted path can move
     * between games on a folder rename; the row is adopted by the new game. Chunked because SQLite
     * caps a statement's bind parameters.
     */
    private suspend fun tracksForPaths(paths: List<String>): List<TrackEntity> =
        paths.distinct()
            .chunked(MAX_SQL_BIND_PARAMS)
            .flatMap { chunk -> trackDao.getTracksForPaths(chunk) }

    private suspend fun updateExistingGame(existing: GameEntity, rawGame: RawGame): GameWriteResult {
        val gameId = existing.id
        val now = currentTimeMillis()
        // We only reach the update path because the folder's signature changed.
        val metadataChanged = existing.title != rawGame.title ||
            existing.photoUrl != rawGame.photoUrl ||
            existing.copyright != rawGame.copyright ||
            existing.releaseDate != rawGame.releaseDate ||
            existing.genre != rawGame.genre ||
            existing.titleJp != rawGame.titleJp

        val artistsByName = resolveGameArtists(rawGame)

        // Reconcile tracks by (path, trackNumber): keep+update existing rows (preserving their ids
        // so queue/now-playing references survive), insert new ones, delete the ones gone from disk.
        val existingByKey = trackDao.getTracksForGameSync(gameId).associateBy { it.path to it.trackNumber }
        val scannedKeys = rawGame.tracks.mapTo(HashSet()) { it.trackKey() }

        val removedIds = existingByKey.values.filterNot { it.trackKey() in scannedKeys }.map { it.id }
        if (removedIds.isNotEmpty()) {
            traceAsync(TRACE_DELETE_TRACKS, nextCookie()) { trackDao.deleteByIds(removedIds) }
        }

        val idByTrackKey = HashMap<Pair<String, Int>, Long>(rawGame.tracks.size)
        val toUpdate = mutableListOf<TrackEntity>()
        val toInsert = mutableListOf<RawTrack>()
        for (raw in rawGame.tracks) {
            val current = existingByKey[raw.trackKey()]
            if (current == null) {
                toInsert += raw
            } else {
                val scanned = raw.toTrackEntity(gameId, now).copy(id = current.id)
                if (scanned.over(current) != current) toUpdate += scanned
                idByTrackKey[raw.trackKey()] = current.id
            }
        }
        val tracksChanged = toUpdate.isNotEmpty() && rewriteTracks(toUpdate, now)
        if (toInsert.isNotEmpty()) {
            val ids = traceAsync(TRACE_INSERT_TRACKS, nextCookie()) {
                trackDao.insertAll(toInsert.map { it.toTrackEntity(gameId, now) })
            }
            toInsert.forEachIndexed { index, raw -> idByTrackKey[raw.trackKey()] = ids[index] }
        }

        // Rebuild this game's artist links from scratch (joins are tiny, so a diff isn't worth it).
        linkArtists(gameId, rawGame, idByTrackKey, artistsByName, relinkedTrackIds = idByTrackKey.values.toList())

        // "Meaningfully changed" = the title/photo moved, or a track was added, updated, or removed.
        // A touched mtime with identical bytes moves only the signature and the tracks' file stamps, and
        // reports UNCHANGED, unless the new stamp drops a track's saved loop search: that is a change.
        val changed = metadataChanged ||
            removedIds.isNotEmpty() ||
            tracksChanged ||
            toInsert.isNotEmpty()

        // Refresh the row (title/photo may have changed) and store the new signature for next time.
        // date_added is preserved; date_last_updated only advances when something actually changed.
        gameDao.update(
            existing.copy(
                title = rawGame.title,
                photoUrl = rawGame.photoUrl,
                folderSignature = rawGame.folderSignature,
                copyright = rawGame.copyright,
                releaseDate = rawGame.releaseDate,
                genre = rawGame.genre,
                titleJp = rawGame.titleJp,
                dateLastUpdated = if (changed) now else existing.dateLastUpdated,
            )
        )

        invalidateCaches()
        return if (changed) GameWriteResult.UPDATED else GameWriteResult.UNCHANGED
    }

    /**
     * Write [scanned] rows over the stored rows with the same ids, and return whether any changed in
     * more than its file stamp; only those get [now] as their update time. The stored rows are read
     * again under the lock, because a loop search may have been saved since the caller read them.
     */
    private suspend fun rewriteTracks(scanned: List<TrackEntity>, now: Long): Boolean =
        trackRewriteMutex.withLock {
            val storedById = tracksForPaths(scanned.map { it.path }).associateBy { it.id }
            var changed = false
            val rows = scanned.mapNotNull { track ->
                val stored = storedById[track.id] ?: return@mapNotNull null
                val row = track.over(stored)
                if (row.copy(fileStamp = stored.fileStamp) == stored) {
                    row
                } else {
                    changed = true
                    row.copy(dateLastUpdated = now)
                }
            }
            traceAsync(TRACE_INSERT_TRACKS, nextCookie()) { trackDao.updateAll(rows) }
            changed
        }

    /** This scanned row with what a rescan keeps from [stored]: its timestamps and any loop search. */
    private fun TrackEntity.over(stored: TrackEntity): TrackEntity = copy(
        dateAdded = stored.dateAdded,
        dateLastUpdated = stored.dateLastUpdated,
    ).keepingLoopSearch(stored)

    /**
     * A scan rebuilds a track's row from its file, which would drop a loop search's result. Keep
     * [stored]'s while the file still gives no length of its own and hasn't changed since the search.
     */
    private fun TrackEntity.keepingLoopSearch(stored: TrackEntity): TrackEntity {
        val keep = lengthSource == TrackLengthSource.DEFAULT.name &&
            stored.loopDetectorVersion > 0 &&
            stored.fileStamp.isNotEmpty() &&
            stored.fileStamp == fileStamp
        if (!keep) return this
        return copy(
            trackLengthMs = stored.trackLengthMs,
            lengthSource = stored.lengthSource,
            loopDetectorVersion = stored.loopDetectorVersion,
        )
    }

    // Resolve every distinct artist name across the game's tracks once, instead of a DB lookup per
    // track. Serialized across concurrent upsertGame calls (the scanner walks folders in parallel)
    // so two games can't insert the same new artist twice.
    private suspend fun resolveGameArtists(rawGame: RawGame): Map<String, ArtistEntity> =
        traceAsync(TRACE_RESOLVE_ARTISTS, nextCookie()) {
            artistWriteMutex.withLock { resolveArtists(rawGame.tracks) }
        }

    // Links [rawGame]'s tracks and game to their artists, replacing any links the game and
    // [relinkedTrackIds] have. A save can make an open artist flow reload at any point of a scan, so
    // existing links must never be missing, not even briefly.
    private suspend fun linkArtists(
        gameId: Long,
        rawGame: RawGame,
        idByTrackKey: Map<Pair<String, Int>, Long>,
        artistsByName: Map<String, ArtistEntity>,
        relinkedTrackIds: List<Long>,
    ) {
        val trackArtistJoins = rawGame.tracks.flatMap { track ->
            val trackId = idByTrackKey.getValue(track.trackKey())
            track.artistNames().map { name -> TrackArtistJoin(trackId, artistsByName.getValue(name).id) }
        }.distinct()
        traceAsync(TRACE_LINK_ARTISTS, nextCookie()) {
            trackArtistDao.replaceForTracks(relinkedTrackIds, trackArtistJoins)
        }

        val gameArtistJoins = artistsByName.values
            .distinctBy { it.id }
            .map { artist -> GameArtistJoin(gameId, artist.id) }
        traceAsync(TRACE_INSERT_GAME_ARTISTS, nextCookie()) {
            gameArtistDao.replaceForGame(gameId, gameArtistJoins)
        }
    }

    override suspend fun pruneGames(keptFolderKeys: Set<String>): List<String> {
        val removable = gameDao.getAllSync().filterNot { it.folderKey in keptFolderKeys }
        if (removable.isNotEmpty()) {
            traceAsync(TRACE_PRUNE_GAMES, nextCookie()) { gameDao.deleteByIds(removable.map { it.id }) }
        }
        traceAsync(TRACE_PRUNE_ARTISTS, nextCookie()) { artistDao.deleteOrphans() }
        invalidateCaches()
        return removable.map { it.title }
    }

    override suspend fun saveLoopSearch(
        trackId: Long,
        expectedFileStamp: String,
        detectorVersion: Int,
        detectedLengthMs: Long?,
    ): Boolean {
        require(detectorVersion > 0) { "Detector version must be positive, was $detectorVersion." }
        require(detectedLengthMs == null || detectedLengthMs > 0L) {
            "Detected length must be positive, was $detectedLengthMs."
        }
        return trackRewriteMutex.withLock {
            // Once the write starts, a cancelled caller must not leave the caches and flows behind it.
            withContext(NonCancellable) {
                val changedRows = if (detectedLengthMs != null) {
                    trackDao.saveDetectedLength(trackId, expectedFileStamp, detectedLengthMs, detectorVersion)
                } else {
                    trackDao.saveNoLoopFound(trackId, expectedFileStamp, DEFAULT_LENGTH_MS, detectorVersion)
                }
                val changed = changedRows > 0
                if (changed) {
                    // In this order: a re-emission before the caches are cleared would hydrate the
                    // old length.
                    invalidateCaches()
                    loopSearchSaves.update { it + 1 }
                }
                changed
            }
        }
    }

    private suspend fun ArtistEntity.toArtist(
        withTracks: Boolean = false,
        withGames: Boolean = false
    ) = Artist(
        id,
        name,
        photoUrl,
        if (withTracks) cachedTracksForArtist(id) else null,
        if (withGames) getGamesForArtist(id) else null
    )

    private suspend fun GameEntity.toGame(
        withTracks: Boolean = false,
        withArtists: Boolean = false
    ) = toGameModel(
        tracks = if (withTracks) getTracksForGame(id) else null,
        artists = if (withArtists) getArtistsForGame(id) else null,
    )

    // Model construction with pre-resolved joins, so batched callers (see [cachedTracksForArtist])
    // can build the base model without a per-row suspend round-trip.
    private fun GameEntity.toGameModel(
        tracks: List<Track>? = null,
        artists: List<Artist>? = null,
    ) = Game(
        id,
        title,
        photoUrl,
        artists,
        tracks,
        copyright,
        releaseDate,
        genre,
        titleJp,
        dateAdded,
    )

    private suspend fun TrackEntity.toTrack(
        withGame: Boolean = false,
        withArtists: Boolean = false
    ) = toTrack(
        game = if (withGame) getGameById(gameId) else null,
        artists = if (withArtists) getArtistsForTrack(id) else null,
    )

    // Model construction with the game/artist joins already resolved, so callers that batch their
    // lookups (see [cachedTracksForArtist]) can avoid the per-row `getGameById` fan-out.
    private fun TrackEntity.toTrack(game: Game?, artists: List<Artist>?) = Track(
        id,
        path,
        source,
        title,
        trackLengthMs,
        trackNumber,
        fadeLengthMs,
        game,
        artists,
        decodeChainFiles(chainFiles),
        extension,
        Platform.valueOf(platform),
        gameId = gameId,
        comment = comment,
        dumper = dumper,
        dumpDate = dumpDate,
        titleJp = titleJp,
        artistJp = artistJp,
        lengthSource = TrackLengthSource.valueOf(lengthSource),
        loopDetectorVersion = loopDetectorVersion,
        fileStamp = fileStamp,
    )

    /**
     * Look up (or create) each distinct artist name across [tracks], returning a name→entity map.
     * One [getArtistByNameSync][ArtistDao.getArtistByNameSync] per distinct name (not per track),
     * and a single batched insert for the names not already in the DB. Caller holds
     * [artistWriteMutex] so the lookup-then-insert can't race a concurrent game.
     */
    private suspend fun resolveArtists(tracks: List<RawTrack>): Map<String, ArtistEntity> {
        val names = tracks.flatMap { it.artistNames() }.distinct()
        val resolved = HashMap<String, ArtistEntity>(names.size)
        val missing = mutableListOf<String>()
        for (name in names) {
            val existing = artistDao.getArtistByNameSync(name)
            if (existing != null) resolved[name] = existing else missing += name
        }
        if (missing.isNotEmpty()) {
            val ids = artistDao.insertAll(missing.map { ArtistEntity(it, null) })
            missing.forEachIndexed { index, name ->
                resolved[name] = ArtistEntity(name, null, ids[index])
            }
        }
        return resolved
    }

    private fun RawTrack.artistNames(): List<String> = artist
        .split(ARTIST_NAME_DELIMITERS)
        .map { it.trim() }

    // A track's reconciliation identity: a single file can yield several tracks (NSF/GBS subtracks)
    // that share a path but differ by trackNumber.
    private fun RawTrack.trackKey(): Pair<String, Int> = path to trackNumber

    private fun TrackEntity.trackKey(): Pair<String, Int> = path to trackNumber

    // [now] seeds both timestamps for a freshly built row; the update path overwrites date_added (and,
    // when nothing changed, date_last_updated) with the existing row's values before persisting.
    private fun RawTrack.toTrackEntity(gameId: Long, now: Long): TrackEntity = TrackEntity(
        title,
        path,
        source,
        length,
        trackNumber,
        fadeLengthMs,
        gameId,
        encodeChainFiles(chainFiles),
        extension,
        platform.name,
        comment,
        dumper,
        dumpDate,
        titleJp,
        artistJp,
        scannerVersion,
        readerVersion,
        lengthSource = lengthSource.name,
        loopDetectorVersion = loopDetectorVersion,
        fileStamp = fileStamp,
        dateAdded = now,
        dateLastUpdated = now,
    )

    private suspend fun getGameById(id: Long): Game? = gameByIdCache.getOrLoadOrNull(id) {
        gameDao.getGameOrNullSync(id)?.toGame()
    }

    private suspend fun getArtistById(id: Long): Artist? = artistByIdCache.getOrLoadOrNull(id) {
        artistDao.getArtistByIdOrNullSync(id)?.toArtist()
    }

    // Each of these reads only the relevant ids from the join, then resolves them through the
    // by-id caches — so a shared artist/game is fetched from storage once per cache lifetime.
    // A row a concurrent prune deleted between the id read and this lookup is left out.
    private suspend fun getGamesForArtist(id: Long): List<Game> = gameArtistDao
        .getGameIdsForArtist(id)
        .suspendMapNotNull { getGameById(it) }

    private suspend fun getArtistsForTrack(id: Long): List<Artist> = trackArtistDao
        .getArtistIdsForTrack(id)
        .suspendMapNotNull { getArtistById(it) }

    private suspend fun getArtistsForGame(id: Long): List<Artist> = gameArtistDao
        .getArtistIdsForGame(id)
        .suspendMapNotNull { getArtistById(it) }

    private suspend fun getTracksForGame(id: Long): List<Track> = tracksForGameCache.getOrLoad(id) {
        trackDao.getTracksForGameSync(id).suspendMap { it.toTrack(withArtists = true) }
    }

    // The artist screen hydrates an artist's tracks with their game (withGame = true). This leaf
    // path has a fixed shape, so it's cached; the public getTracksForArtist overload keeps hitting
    // the DAO because its withGame/withArtists flags vary per caller.
    private suspend fun cachedTracksForArtist(id: Long): List<Track> = tracksForArtistCache.getOrLoad(id) {
        traceAsync(TRACE_TRACKS_FOR_ARTIST, nextCookie()) {
            val entities = trackArtistDao.getTracksForArtistSync(id)
            // One batched game fetch for the whole list instead of a `getGameById` round-trip per
            // track (the artist-detail N+1). The entities already arrive in display order and
            // resolving games from a map preserves it — do not re-sort.
            val gamesById = gameDao
                .getGamesByIdsSync(entities.map { it.gameId }.distinct())
                .associate { it.id to it.toGameModel() }
            entities.map { it.toTrack(game = gamesById[it.gameId], artists = null) }
        }
    }

    override suspend fun clearLibrary() = withContext(dispatcher) {
        artistDao.nukeTable()
        gameDao.nukeTable()
        trackDao.nukeTable()
        gameArtistDao.nukeTable()
        trackArtistDao.nukeTable()
        invalidateCaches()
    }

    // Clear every hydration cache after a mutation. Scans are batch writes while reads are
    // interactive, so the thrash is negligible; a subsequent Room-Flow re-emit repopulates from
    // fresh rows.
    private suspend fun invalidateCaches() {
        gameByIdCache.clear()
        artistByIdCache.clear()
        tracksForGameCache.clear()
        tracksForArtistCache.clear()
    }

    override fun searchGames(query: String) = setupFlow(
        { gameDao.searchGamesByTitle("%$query%") },
        { list -> list.suspendMap { it.toGame() } }
    )

    override fun searchSongs(query: String) = setupFlow(
        { trackDao.searchTracksByTitle("%$query%") },
        { list -> list.suspendMap { it.toTrack(withGame = true) } }
    )

    override fun searchArtists(query: String) = setupFlow(
        { artistDao.searchArtistsByName("%$query%") },
        { list -> list.suspendMap { it.toArtist() } }
    )

    override fun getSearchHistory(): Flow<Data<List<SearchHistory>>> = setupFlow(
        { searchHistoryDao.getRecent() },
        { list -> list.map { it.toSearchHistory() } }
    )

    override suspend fun addSearchHistory(query: String): Unit = withContext(dispatcher) {
        if (searchHistoryDao.getByQuerySync(query) == null) {
            searchHistoryDao.insert(SearchHistoryEntity(query, currentTimeMillis()))
        }
    }

    override suspend fun removeSearchHistory(id: Long) = withContext(dispatcher) {
        searchHistoryDao.deleteById(id)
    }

    private fun SearchHistoryEntity.toSearchHistory() = SearchHistory(id, query)

    /** Re-runs a query after each saved loop search if its rows are hydrated with track lists. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> Flow<T>.refreshingTracks(withTracks: Boolean): Flow<T> =
        if (withTracks) loopSearchSaves.flatMapLatest { this } else this

    private fun <Entity, Model> setupFlow(
        databaseOp: () -> Flow<Entity>,
        converter: suspend (Entity) -> Model
    ): Flow<Data<Model>> = databaseOp()
        .map { converter(it) }
        .map<Model, Data<Model>> { model ->
            if (model is List<*>) {
                if (model.isNotEmpty()) Data.Succeeded(model) else Data.Empty
            } else {
                if (model != null) Data.Succeeded(model) else Data.Empty
            }
        }
        .onStart { emit(Data.Loading) }
        .catch {
            hatchet.e("Error: ${it.message}")
            emit(Data.Failed(it.message ?: ERR_UNKNOWN))
        }
        .flowOn(dispatcher)

    private fun <Entity, Model> setupFlowWithId(
        id: Long,
        databaseOp: (Long) -> Flow<Entity>,
        converter: suspend (Entity) -> Model
    ): Flow<Data<Model>> = databaseOp(id)
        .map { converter(it) }
        .map<Model, Data<Model>> { model ->
            if (model is List<*>) {
                if (model.isNotEmpty()) Data.Succeeded(model) else Data.Empty
            } else {
                if (model != null) Data.Succeeded(model) else Data.Empty
            }
        }
        .onStart { emit(Data.Loading) }
        .catch {
            hatchet.e("Error: ${it.message}")
            emit(Data.Failed(it.message ?: ERR_UNKNOWN))
        }
        .flowOn(dispatcher)

    companion object {
        const val ERR_UNKNOWN = "Unknown Error"

        // LRU capacities. gameById / artistById are keyed by the entity's own id and are the hot
        // caches (one entry reused across every row that references it), so they hold a full
        // working set of distinct entities. The track-list caches are parent-keyed and bounded by
        // entry count.
        private const val DEFAULT_GAME_CACHE_SIZE = 128
        private const val DEFAULT_ARTIST_CACHE_SIZE = 128
        private const val DEFAULT_TRACK_LIST_CACHE_SIZE = 128

        // SQLite's default bind-parameter limit is 999 (older builds) — stay comfortably below.
        private const val MAX_SQL_BIND_PARAMS = 500

        // Perfetto trace labels for the scan-time insert path. All `traceAsync` because the DAO
        // calls suspend; the per-track spans (resolve/insert/link) fire once per track, so a slow
        // scan shows here as a wall of insert spans dominated by whichever sub-step is the cost.
        private const val TRACE_INSERT_GAME = "Repository:insertGame"
        private const val TRACE_INSERT_TRACKS = "Repository:insertTracks"
        private const val TRACE_INSERT_GAME_ARTISTS = "Repository:insertGameArtists"
        private const val TRACE_RESOLVE_ARTISTS = "Repository:resolveArtists"
        private const val TRACE_LINK_ARTISTS = "Repository:linkTrackArtists"
        private const val TRACE_DELETE_TRACKS = "Repository:deleteTracks"
        private const val TRACE_PRUNE_GAMES = "Repository:pruneGames"
        private const val TRACE_PRUNE_ARTISTS = "Repository:pruneArtists"

        // Read-path trace: the artist-detail leaf that used to fan out one game query per track.
        private const val TRACE_TRACKS_FOR_ARTIST = "Repository:cachedTracksForArtist"
    }
}

/**
 * `Iterable.map` accepts only non-suspend transforms, so this is the obvious for-loop
 * equivalent for the (sequential) suspending case the DAO `*Sync` calls introduce.
 */
private suspend fun <T, R> Iterable<T>.suspendMap(transform: suspend (T) -> R): List<R> {
    val out = mutableListOf<R>()
    for (e in this) out += transform(e)
    return out
}

/** [suspendMap] for a transform that returns null for a row that vanished mid-hydration. */
private suspend fun <T, R : Any> Iterable<T>.suspendMapNotNull(transform: suspend (T) -> R?): List<R> {
    val out = mutableListOf<R>()
    for (e in this) transform(e)?.let { out += it }
    return out
}

// Platform-neutral wall clock — System.currentTimeMillis() is JVM-only; kotlin.time.Clock works
// on all KMP targets (including the js() purity gate).
@OptIn(ExperimentalTime::class)
private fun currentTimeMillis(): Long = Clock.System.now().toEpochMilliseconds()
