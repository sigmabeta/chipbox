package net.sigmabeta.chipbox.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.RewriteQueriesToDropUnusedColumns
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import net.sigmabeta.chipbox.entities.ArtistEntity
import net.sigmabeta.chipbox.entities.TrackEntity
import net.sigmabeta.chipbox.entities.joins.TrackArtistJoin

@Dao
interface TrackArtistDao {
    @Insert
    suspend fun insertAll(trackArtistJoins: List<TrackArtistJoin>)

    // Reconciliation: clear a track's artist links before rebuilding them on rescan.
    @Query("DELETE FROM track_artist_join WHERE trackId IN (:trackIds)")
    suspend fun deleteForTracks(trackIds: List<Long>)

    // One transaction, so a reader sees the tracks' old links or the new ones, never none: nothing
    // would reload an artist hydrated in between.
    @Transaction
    suspend fun replaceForTracks(trackIds: List<Long>, trackArtistJoins: List<TrackArtistJoin>) {
        deleteForTracks(trackIds)
        insertAll(trackArtistJoins)
    }

    // Artist ids for a track, in display order (by name). Hydration resolves each id through the
    // artist-by-id cache, so a track's artist rows aren't re-marshalled per track the way the
    // full-row join below does. Joins artist only to order by name.
    @Query(
        """
            SELECT track_artist_join.artistId FROM track_artist_join
            INNER JOIN artist ON artist.id=track_artist_join.artistId
            WHERE track_artist_join.trackId=:trackId
            ORDER BY artist.name COLLATE NOCASE
            """
    )
    suspend fun getArtistIdsForTrack(trackId: Long): List<Long>

    // The join table's columns aren't part of the result, so let Room drop them from the query.
    @RewriteQueriesToDropUnusedColumns
    @Query(
        """
            SELECT * FROM artist INNER JOIN track_artist_join
            ON artist.id=track_artist_join.artistId
            WHERE track_artist_join.trackId=:trackId
            ORDER BY name
            COLLATE NOCASE
            """
    )
    suspend fun getArtistsForTrack(trackId: Long): List<ArtistEntity>

    @RewriteQueriesToDropUnusedColumns
    @Query(
        """
            SELECT * FROM artist INNER JOIN track_artist_join
            ON artist.id=track_artist_join.artistId
            WHERE track_artist_join.trackId=:trackId
            ORDER BY name
            COLLATE NOCASE
            """
    )
    suspend fun getArtistsForTrackSync(trackId: Long): List<ArtistEntity>

    // Canonical order for an artist's tracks: A–Z by game title, then track number within a game.
    // Sorting here (joining game for its title) makes the order independent of whether the caller
    // hydrates each track's Game — so the artist-detail screen (withGame=true, for the row caption)
    // and the playback Director (withGame=false, ids only) get identical order. SELECT track.* so the
    // game join's id/title columns don't collide with track's.
    @Query(
        """
            SELECT track.* FROM track
            INNER JOIN track_artist_join ON track.id=track_artist_join.trackId
            INNER JOIN game ON track.game_id=game.id
            WHERE track_artist_join.artistId=:artistId
            ORDER BY game.title COLLATE NOCASE, track.trackNumber
            """
    )
    suspend fun getTracksForArtistSync(artistId: Long): List<TrackEntity>

    @Query(
        """
            SELECT track.* FROM track
            INNER JOIN track_artist_join ON track.id=track_artist_join.trackId
            INNER JOIN game ON track.game_id=game.id
            WHERE track_artist_join.artistId=:artistId
            ORDER BY game.title COLLATE NOCASE, track.trackNumber
            """
    )
    fun getTracksForArtist(artistId: Long): Flow<List<TrackEntity>>

    @Query("DELETE FROM track_artist_join")
    suspend fun nukeTable()
}
