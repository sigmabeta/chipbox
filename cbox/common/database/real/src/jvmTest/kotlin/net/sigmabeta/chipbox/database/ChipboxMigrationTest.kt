package net.sigmabeta.chipbox.database

import androidx.room.Room
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.entities.ArtistEntity
import net.sigmabeta.chipbox.entities.GameEntity
import net.sigmabeta.chipbox.entities.TrackEntity
import net.sigmabeta.chipbox.entities.joins.GameArtistJoin
import net.sigmabeta.chipbox.entities.joins.TrackArtistJoin

/**
 * Upgrading a v12 or v13 library to the current version keeps its rows. The builder here has the
 * app's migrations but no destructive fallback, so a missing migration fails the open instead of
 * silently wiping the database, and Room's post-migration schema validation checks the index names
 * and columns it created.
 */
class ChipboxMigrationTest {

    private lateinit var directory: File
    private lateinit var path: String

    @BeforeTest
    fun createDirectory() {
        directory = kotlin.io.path.createTempDirectory("chipbox-migration").toFile()
        path = File(directory, "library.db").absolutePath
    }

    @AfterTest
    fun deleteDirectory() {
        directory.deleteRecursively()
    }

    @Test
    fun `12 to 14 keeps the library and adds the artist join indices`() = runTest {
        val ids = seedLibrary(version = 12)

        val database = openWithMigrations()
        try {
            assertEquals("Composer", database.artistDao().getArtistByIdSync(ids.artistId).name)
            assertEquals(listOf(ids.gameId), database.gameArtistDao().getGameIdsForArtist(ids.artistId))
            assertEquals(listOf(ids.artistId), database.gameArtistDao().getArtistIdsForGame(ids.gameId))
            assertEquals(listOf(seededTrack(ids)), database.trackDao().getTracksForGameSync(ids.gameId))
        } finally {
            database.close()
        }

        withRawConnection { connection ->
            assertEquals(MIGRATED_VERSION, connection.userVersion())
            for ((table, index) in JOIN_INDICES) {
                assertEquals(listOf("artistId"), connection.indexColumns(index), "columns of $index")
                assertTrue(index in connection.indicesOn(table), "$index exists on $table")
            }
        }
    }

    @Test
    fun `13 to 14 keeps tracks, ids and links and marks their length source unknown`() = runTest {
        val ids = seedLibrary(version = 13)

        val database = openWithMigrations()
        try {
            val track = database.trackDao().getTracksForGameSync(ids.gameId).single()
            assertEquals(seededTrack(ids), track)
            assertEquals("UNKNOWN", track.lengthSource)
            assertEquals(0, track.loopDetectorVersion)
            assertEquals("", track.fileStamp)
            assertEquals(listOf(ids.artistId), database.trackArtistDao().getArtistIdsForTrack(ids.trackId))
            assertEquals(listOf(ids.gameId), database.gameArtistDao().getGameIdsForArtist(ids.artistId))
        } finally {
            database.close()
        }

        withRawConnection { connection -> assertEquals(MIGRATED_VERSION, connection.userVersion()) }
    }

    /**
     * Builds a library file at an older [version] by letting Room create the current schema, then
     * undoing what the later versions added (v14: three track columns; v13: the two artistId
     * indices) and stamping [version].
     */
    private suspend fun seedLibrary(version: Int): SeededIds {
        val database = openWithMigrations()
        val ids = try {
            val gameId = database.gameDao().insert(
                GameEntity(
                    title = "Game",
                    photoUrl = null,
                    folderKey = "/library/game",
                    folderSignature = "signature",
                    dateAdded = 1,
                )
            )
            val artistId = database.artistDao().insert(ArtistEntity(name = "Composer"))
            database.gameArtistDao().insertAll(listOf(GameArtistJoin(gameId = gameId, artistId = artistId)))
            val trackId = database.trackDao().insert(seededTrack(SeededIds(gameId, artistId, trackId = 0)))
            database.trackArtistDao().insertAll(listOf(TrackArtistJoin(trackId = trackId, artistId = artistId)))
            SeededIds(gameId = gameId, artistId = artistId, trackId = trackId)
        } finally {
            database.close()
        }

        withRawConnection { connection ->
            for (column in V14_TRACK_COLUMNS) connection.execSQL("ALTER TABLE track DROP COLUMN $column")
            if (version < 13) {
                for ((table, index) in JOIN_INDICES) {
                    connection.execSQL("DROP INDEX `$index`")
                    assertTrue(index !in connection.indicesOn(table), "$index dropped from $table")
                }
            }
            connection.execSQL("PRAGMA user_version = $version")
        }
        return ids
    }

    private fun seededTrack(ids: SeededIds) = TrackEntity(
        title = "Track",
        path = "/library/game/track.psf",
        source = "file",
        trackLengthMs = 90_000,
        trackNumber = 1,
        fadeLengthMs = 6_000,
        gameId = ids.gameId,
        scannerVersion = 2,
        readerVersion = 1,
        dateAdded = 1,
        id = ids.trackId,
    )

    private fun openWithMigrations(): ChipboxDatabase = Room.databaseBuilder<ChipboxDatabase>(name = path)
        .setDriver(BundledSQLiteDriver())
        .addMigrations(MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14)
        .build()

    private fun withRawConnection(block: (SQLiteConnection) -> Unit) {
        val connection = BundledSQLiteDriver().open(path)
        try {
            block(connection)
        } finally {
            connection.close()
        }
    }

    private fun SQLiteConnection.userVersion(): Int = prepare("PRAGMA user_version").use { statement ->
        statement.step()
        statement.getInt(0)
    }

    private fun SQLiteConnection.indicesOn(table: String): List<String> =
        prepare("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = ?").use { statement ->
            statement.bindText(1, table)
            buildList { while (statement.step()) add(statement.getText(0)) }
        }

    private fun SQLiteConnection.indexColumns(index: String): List<String> =
        prepare("SELECT name FROM pragma_index_info(?)").use { statement ->
            statement.bindText(1, index)
            buildList { while (statement.step()) add(statement.getText(0)) }
        }

    private data class SeededIds(val gameId: Long, val artistId: Long, val trackId: Long)

    private companion object {
        const val MIGRATED_VERSION = 14
        val V14_TRACK_COLUMNS = listOf("length_source", "loop_detector_version", "file_stamp")
        val JOIN_INDICES = listOf(
            "game_artist_join" to "index_game_artist_join_artistId",
            "track_artist_join" to "index_track_artist_join_artistId",
        )
    }
}
