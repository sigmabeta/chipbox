package net.sigmabeta.chipbox.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import net.sigmabeta.chipbox.entities.TrackEntity
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS

private const val MADE_UP_LENGTH = "(length_source IN ('DEFAULT', 'DETECTED') " +
    "OR (length_source = 'UNKNOWN' AND trackLengthMs = $DEFAULT_LENGTH_MS))"

@Dao
interface TrackDao {
    // `id` is a tiebreaker: many tracks share a title ("Unknown Title", one song on several rips),
    // and an unstable order among peers can duplicate or skip rows across page requests.
    @Query("SELECT * FROM track ORDER BY title, id")
    fun getAll(): Flow<List<TrackEntity>>

    // Paged variant of [getAll]. SQLite treats a negative LIMIT as "no limit", so passing -1 yields
    // every row from [offset] onward — letting the repository express "skip N, take the rest".
    @Query("SELECT * FROM track ORDER BY title, id LIMIT :limit OFFSET :offset")
    fun getAllPaged(limit: Int, offset: Int): Flow<List<TrackEntity>>

    // Id-only variants of [getAll], with the same total order. Callers that only need the ids
    // avoid hydrating every row (and, over HTTP, avoid serializing every track).
    @Query("SELECT id FROM track ORDER BY title, id")
    fun getAllIds(): Flow<List<Long>>

    @Query("SELECT id FROM track WHERE trackLengthMs >= :minLengthMs ORDER BY title, id")
    fun getAllIdsMinLength(minLengthMs: Long): Flow<List<Long>>

    @Query("SELECT * FROM track WHERE game_id = :gameId")
    fun getTracksForGame(gameId: Long): Flow<List<TrackEntity>>

    @Query("SELECT * FROM track WHERE game_id = :gameId")
    suspend fun getTracksForGameSync(gameId: Long): List<TrackEntity>

    @Query("SELECT * FROM track WHERE platform = :platformName")
    suspend fun getTracksForPlatformSync(platformName: String): List<TrackEntity>

    @Query("SELECT DISTINCT platform FROM track")
    fun getDistinctPlatforms(): Flow<List<String>>

    @Query("SELECT * FROM track WHERE id = :trackId")
    fun getTrack(trackId: Long): Flow<TrackEntity>

    @Query("SELECT * FROM track WHERE id IN (:ids)")
    fun getTracksByIds(ids: List<Long>): Flow<List<TrackEntity>>

    @Query("SELECT * FROM track WHERE id = :trackId")
    suspend fun getTrackSync(trackId: Long): TrackEntity?

    // Rows by path, whichever game owns them. A new game uses it to adopt a stale row (keeping its id)
    // instead of colliding with the unique (path, trackNumber) index: a content-addressed extracted
    // path can move between games when its source folder is renamed or replaced. Rescans also
    // use it to re-read the rows they are about to rewrite.
    @Query("SELECT * FROM track WHERE path IN (:paths)")
    suspend fun getTracksForPaths(paths: List<String>): List<TrackEntity>

    @Query("SELECT * FROM track WHERE title LIKE :title ORDER BY title COLLATE NOCASE")
    fun searchTracksByTitle(title: String): Flow<List<TrackEntity>>

    @Query("SELECT * FROM track ORDER BY RANDOM() LIMIT 1")
    suspend fun getRandom(): TrackEntity?

    @Insert
    suspend fun insert(track: TrackEntity): Long

    @Insert
    suspend fun insertAll(tracks: List<TrackEntity>): List<Long>

    @Update
    suspend fun updateAll(tracks: List<TrackEntity>)

    // The two loop-search writes. The guards are in the SQL: length_source (TrackLengthSource's names)
    // so that no caller can replace a real length, and file_stamp so that a search of an older version
    // of the file isn't saved over a newer one. As in TrackLengthSource.isMadeUpLength, an UNKNOWN
    // length may be replaced when it is exactly the default one; such a row has an empty file_stamp,
    // and so does the track that was searched. Each returns the number of rows changed.
    @Query(
        "UPDATE track SET trackLengthMs = :lengthMs, length_source = 'DETECTED', " +
            "loop_detector_version = :detectorVersion " +
            "WHERE id = :trackId AND $MADE_UP_LENGTH " +
            "AND file_stamp = :expectedFileStamp"
    )
    suspend fun saveDetectedLength(
        trackId: Long,
        expectedFileStamp: String,
        lengthMs: Long,
        detectorVersion: Int,
    ): Int

    // A length an earlier detector version found is withdrawn: it goes back to :defaultLengthMs.
    @Query(
        "UPDATE track SET " +
            "trackLengthMs = CASE length_source WHEN 'DETECTED' THEN :defaultLengthMs ELSE trackLengthMs END, " +
            "length_source = 'DEFAULT', loop_detector_version = :detectorVersion " +
            "WHERE id = :trackId AND $MADE_UP_LENGTH " +
            "AND file_stamp = :expectedFileStamp"
    )
    suspend fun saveNoLoopFound(
        trackId: Long,
        expectedFileStamp: String,
        defaultLengthMs: Long,
        detectorVersion: Int,
    ): Int

    @Query("DELETE FROM track WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM track")
    suspend fun nukeTable()
}
