package net.sigmabeta.chipbox.browserstate

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository

/**
 * A [server]'s library with the loop searches made in this browser applied to it: every read that returns
 * tracks, nested ones included, goes through [LoopSearchResults]. It only reads [searches]: the player saves
 * to that store itself, and [saveLoopSearch] is still the server's.
 *
 * As with a library database, those flows stay open: a save (or another tab's) emits what the server sent
 * again with the new length, without asking the server, and only where it changes something.
 *
 * [getAllTrackIds] with a `minLengthMs` is the server's answer, by the server's lengths, without the ids
 * whose saved length is shorter. Two things differ from filtering by the lengths shown, since there is only
 * an id to go by. A track the server has a too short length for stays out even if the saved one is longer; the
 * app's only minimum is 10 s, and a length nobody has searched yet is 2:30. And after a server's library was
 * rebuilt, an id can be left out for the song that had it before, until its new song is searched.
 */
class LoopSearchedRepository(
    private val server: Repository,
    private val searches: StorageLoopSearchStore,
) : Repository by server {

    // ---------- lists ----------

    override fun getAllArtists(
        withTracks: Boolean,
        withGames: Boolean,
        limit: Int?,
        offset: Int,
    ): Flow<Data<List<Artist>>> = server.getAllArtists(withTracks, withGames, limit, offset).searchedArtists()

    override fun getAllGames(
        withTracks: Boolean,
        withArtists: Boolean,
        limit: Int?,
        offset: Int,
    ): Flow<Data<List<Game>>> = server.getAllGames(withTracks, withArtists, limit, offset).searchedGames()

    override fun getAllTracks(
        withGame: Boolean,
        withArtists: Boolean,
        limit: Int?,
        offset: Int,
    ): Flow<Data<List<Track>>> = server.getAllTracks(withGame, withArtists, limit, offset).searchedTracks()

    override fun getAllTrackIds(minLengthMs: Long?): Flow<Data<List<Long>>> {
        val ids = server.getAllTrackIds(minLengthMs)
        if (minLengthMs == null) return ids
        return ids.combine(searches.results()) { data, results ->
            if (data !is Data.Succeeded) return@combine data
            val kept = results.withoutShorter(data.data, minLengthMs)
            if (kept.isEmpty()) Data.Empty else Data.Succeeded(kept)
        }.distinctUntilChanged()
    }

    override fun getTracksByIds(ids: List<Long>, withGame: Boolean, withArtists: Boolean): Flow<Data<List<Track>>> =
        server.getTracksByIds(ids, withGame, withArtists).searchedTracks()

    override fun getGamesByIds(ids: List<Long>, withTracks: Boolean, withArtists: Boolean): Flow<Data<List<Game>>> =
        server.getGamesByIds(ids, withTracks, withArtists).searchedGames()

    override fun getArtistsByIds(ids: List<Long>, withTracks: Boolean, withGames: Boolean): Flow<Data<List<Artist>>> =
        server.getArtistsByIds(ids, withTracks, withGames).searchedArtists()

    override suspend fun getTracksForGame(id: Long, withGame: Boolean, withArtists: Boolean): List<Track> =
        server.getTracksForGame(id, withGame, withArtists).searched()

    override suspend fun getTracksForArtist(id: Long, withGame: Boolean, withArtists: Boolean): List<Track> =
        server.getTracksForArtist(id, withGame, withArtists).searched()

    override suspend fun getTracksForPlatform(
        platform: Platform,
        withGame: Boolean,
        withArtists: Boolean,
    ): List<Track> = server.getTracksForPlatform(platform, withGame, withArtists).searched()

    override fun getGamesForPlatform(platform: Platform): Flow<Data<List<Game>>> =
        server.getGamesForPlatform(platform).searchedGames()

    override fun getRecentlyAddedGames(limit: Int, withinMs: Long): Flow<Data<List<Game>>> =
        server.getRecentlyAddedGames(limit, withinMs).searchedGames()

    override fun getUnplayedGames(playedGameIds: List<Long>, limit: Int): Flow<Data<List<Game>>> =
        server.getUnplayedGames(playedGameIds, limit).searchedGames()

    override fun searchGames(query: String): Flow<Data<List<Game>>> = server.searchGames(query).searchedGames()

    override fun searchSongs(query: String): Flow<Data<List<Track>>> = server.searchSongs(query).searchedTracks()

    override fun searchArtists(query: String): Flow<Data<List<Artist>>> =
        server.searchArtists(query).searchedArtists()

    // ---------- single ----------

    override fun getGame(id: Long, withTracks: Boolean, withArtists: Boolean): Flow<Data<Game?>> =
        server.getGame(id, withTracks, withArtists).searched { game -> game?.let(::applyTo) }

    override fun getArtist(id: Long, withTracks: Boolean, withGames: Boolean): Flow<Data<Artist?>> =
        server.getArtist(id, withTracks, withGames).searched { artist -> artist?.let(::applyTo) }

    override suspend fun getTrack(id: Long, withGame: Boolean, withArtists: Boolean): Track? =
        server.getTrack(id, withGame, withArtists)?.let { results().applyTo(it) }

    override suspend fun getRandomTrack(): Track? = server.getRandomTrack()?.let { results().applyTo(it) }

    override suspend fun getRandomGame(): Game? = server.getRandomGame()?.let { results().applyTo(it) }

    override suspend fun getRandomArtist(): Artist? = server.getRandomArtist()?.let { results().applyTo(it) }

    override suspend fun getGameAtIndex(index: Int): Game? =
        server.getGameAtIndex(index)?.let { results().applyTo(it) }

    // ---------- helpers ----------

    private suspend fun results(): LoopSearchResults = searches.results().first()

    private suspend fun List<Track>.searched(): List<Track> {
        val results = results()
        return mapSharing(results::applyTo)
    }

    private fun Flow<Data<List<Track>>>.searchedTracks() = searched { tracks -> tracks.mapSharing(::applyTo) }

    private fun Flow<Data<List<Game>>>.searchedGames() = searched { games -> games.mapSharing(::applyTo) }

    private fun Flow<Data<List<Artist>>>.searchedArtists() = searched { artists -> artists.mapSharing(::applyTo) }

    private fun <T> Flow<Data<T>>.searched(apply: LoopSearchResults.(T) -> T): Flow<Data<T>> =
        combine(searches.results()) { data, results ->
            if (data is Data.Succeeded) Data.Succeeded(results.apply(data.data)) else data
        }.distinctUntilChanged()
}
