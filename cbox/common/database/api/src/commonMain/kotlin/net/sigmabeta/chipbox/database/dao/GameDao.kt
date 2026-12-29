package net.sigmabeta.chipbox.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow
import net.sigmabeta.chipbox.entities.GameEntity

/**
 * A seeded shuffle for the sampled Home rows: `((id XOR :seed) * 2654435761) mod 2^32`.
 *
 * SQLite's `RANDOM()` cannot be seeded. This orders rows by a hash of their id mixed with
 * `:seed`, so one seed always gives the same order and different seeds give different ones.
 * SQLite has no XOR operator, so it is written as `(a | b) - (a & b)`. The multiplier is Knuth's
 * multiplicative-hash constant and the mask keeps the low 32 bits. With `id` and `:seed` both
 * below 2^31 the product stays below 2^63, so SQLite never promotes it to a float.
 * [seededOrderKey] is the same expression in Kotlin, for fakes that mirror these queries.
 */
const val SEEDED_ORDER = "((((id | :seed) - (id & :seed)) * 2654435761) & 4294967295), id"

/** [SEEDED_ORDER]'s sort key for one row, so a fake can order rows exactly as SQLite does. */
fun seededOrderKey(id: Long, seed: Long): Long = ((id xor seed) * SEEDED_ORDER_MULTIPLIER) and SEEDED_ORDER_MASK

private const val SEEDED_ORDER_MULTIPLIER = 2_654_435_761L
private const val SEEDED_ORDER_MASK = 0xFFFF_FFFFL

@Dao
interface GameDao {
    @Query("SELECT * FROM game WHERE id = :gameId")
    fun getGame(gameId: Long): Flow<GameEntity?>

    // Reconciliation: match a scanned folder to its existing game row.
    @Query("SELECT * FROM game WHERE folder_key = :folderKey")
    suspend fun getByFolderKeySync(folderKey: String): GameEntity?

    @Query("SELECT * FROM game")
    suspend fun getAllSync(): List<GameEntity>

    // Pre-scan snapshot: each game's folder signature + track count + scanner version, for
    // skip-unchanged decisions. IFNULL keeps games with no tracks at scanner_version 0 (stale).
    @Query(
        "SELECT game.folder_key AS folderKey, game.folder_signature AS signature, " +
            "COUNT(track.id) AS trackCount, " +
            "IFNULL(MAX(track.scanner_version), 0) AS scannerVersion FROM game " +
            "LEFT JOIN track ON track.game_id = game.id GROUP BY game.id"
    )
    suspend fun getSignatureRows(): List<GameSignatureRow>

    // Reader versions per (folder, extension) for the skip check: a folder whose tracks were parsed
    // by an older reader version must be re-read even when its file signature is unchanged. Grouped
    // by extension so only folders containing a bumped format are invalidated.
    @Query(
        "SELECT game.folder_key AS folderKey, track.extension AS extension, " +
            "MAX(track.reader_version) AS readerVersion FROM game " +
            "INNER JOIN track ON track.game_id = game.id " +
            "GROUP BY game.folder_key, track.extension"
    )
    suspend fun getReaderVersionRows(): List<GameReaderVersionRow>

    @Update
    suspend fun update(game: GameEntity)

    @Query("DELETE FROM game WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    // Nullable because a scan's prune can delete the row between a reload's id read and this
    // lookup; hydration leaves the vanished row out rather than failing the flow.
    @Query("SELECT * FROM game WHERE id = :gameId")
    suspend fun getGameOrNullSync(gameId: Long): GameEntity?

    // `id` is a tiebreaker, not a display order: titles tie under COLLATE NOCASE (same title on two
    // platforms, "abc" vs "ABC"), and SQLite doesn't define an order among peers. Without it a page
    // boundary through a tie group can repeat or skip rows between requests.
    @Query("SELECT * FROM game ORDER BY title COLLATE NOCASE, id")
    fun getAll(): Flow<List<GameEntity>>

    // Paged variant of [getAll]. SQLite treats a negative LIMIT as "no limit", so passing -1 yields
    // every row from [offset] onward — letting the repository express "skip N, take the rest".
    @Query("SELECT * FROM game ORDER BY title COLLATE NOCASE, id LIMIT :limit OFFSET :offset")
    fun getAllPaged(limit: Int, offset: Int): Flow<List<GameEntity>>

    @Query(
        "SELECT DISTINCT game.* FROM game " +
            "INNER JOIN track ON track.game_id = game.id " +
            "WHERE track.platform = :platformName " +
            "ORDER BY game.title COLLATE NOCASE"
    )
    fun getGamesForPlatform(platformName: String): Flow<List<GameEntity>>

    @Query("SELECT * FROM game WHERE title LIKE :title ORDER BY title COLLATE NOCASE")
    fun searchGamesByTitle(title: String): Flow<List<GameEntity>>

    @Query("SELECT * FROM game ORDER BY RANDOM() LIMIT 1")
    suspend fun getRandom(): GameEntity?

    // Resolve a known set of games by id (most-played and other id-driven surfaces) without scanning
    // the whole table.
    @Query("SELECT * FROM game WHERE id IN (:ids)")
    fun getGamesByIds(ids: List<Long>): Flow<List<GameEntity>>

    // Suspend sibling of [getGamesByIds] for hydration paths that have a whole set of games to
    // resolve in one shot — replacing a `getGameOrNullSync` round-trip per row (the artist-detail N+1).
    @Query("SELECT * FROM game WHERE id IN (:ids)")
    suspend fun getGamesByIdsSync(ids: List<Long>): List<GameEntity>

    // Count + offset pick: a stable, surgical alternative to loading every game to choose one
    // (e.g. the date-seeded "game of the day").
    @Query("SELECT COUNT(*) FROM game")
    suspend fun count(): Int

    @Query("SELECT * FROM game ORDER BY id LIMIT 1 OFFSET :offset")
    suspend fun getAtOffset(offset: Int): GameEntity?

    // Home "recently added" row: a seeded sample of games added at/after :threshold, capped by
    // :limit. The date_added index serves the range filter, so this stays surgical instead of
    // scanning the whole table. The seeded order (see SEEDED_ORDER) shuffles only the (small)
    // in-window set.
    @Query("SELECT * FROM game WHERE date_added >= :threshold ORDER BY $SEEDED_ORDER LIMIT :limit")
    fun getRecentlyAdded(threshold: Long, limit: Int, seed: Long): Flow<List<GameEntity>>

    // Home "New to You" row: a seeded sample of games the user hasn't played. Play counts live in a
    // separate (history) database, so the caller passes the played game ids to exclude. SQLite treats
    // `id NOT IN ()` as true for every row, so an empty :playedIds (nothing played yet) yields a
    // sample of the whole library — exactly what we want for a brand-new library.
    @Query("SELECT * FROM game WHERE id NOT IN (:playedIds) ORDER BY $SEEDED_ORDER LIMIT :limit")
    fun getUnplayed(playedIds: List<Long>, limit: Int, seed: Long): Flow<List<GameEntity>>

    @Insert
    suspend fun insert(game: GameEntity): Long

    @Query("DELETE FROM game")
    suspend fun nukeTable()
}

/** Projection for [GameDao.getSignatureRows]. */
data class GameSignatureRow(
    val folderKey: String,
    val signature: String,
    val trackCount: Int,
    val scannerVersion: Int,
)

/** Projection for [GameDao.getReaderVersionRows] — the reader version stored for one extension. */
data class GameReaderVersionRow(
    val folderKey: String,
    val extension: String,
    val readerVersion: Int,
)
