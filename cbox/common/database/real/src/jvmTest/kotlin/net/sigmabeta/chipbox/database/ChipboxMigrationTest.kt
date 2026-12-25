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
import net.sigmabeta.chipbox.entities.joins.GameArtistJoin

/**
 * Upgrading a v12 library to v13 keeps its rows. The builder here has the app's migrations but no
 * destructive fallback, so a missing migration fails the open instead of silently wiping the
 * database, and Room's post-migration schema validation checks the index names it created.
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
    fun `12 to 13 keeps the library and adds the artist join indices`() = runTest {
        val ids = seedVersion12Library()

        val database = openWithMigrations()
        try {
            assertEquals("Composer", database.artistDao().getArtistByIdSync(ids.artistId).name)
            assertEquals(listOf(ids.gameId), database.gameArtistDao().getGameIdsForArtist(ids.artistId))
            assertEquals(listOf(ids.artistId), database.gameArtistDao().getArtistIdsForGame(ids.gameId))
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

    /**
     * v12's schema is v13's without the two artistId indices, so a v12 file is built by letting
     * Room create the current schema, then dropping those indices and stamping version 12.
     */
    private suspend fun seedVersion12Library(): SeededIds {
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
            SeededIds(gameId = gameId, artistId = artistId)
        } finally {
            database.close()
        }

        withRawConnection { connection ->
            for ((table, index) in JOIN_INDICES) {
                connection.execSQL("DROP INDEX `$index`")
                assertTrue(index !in connection.indicesOn(table), "$index dropped from $table")
            }
            connection.execSQL("PRAGMA user_version = $PREVIOUS_VERSION")
        }
        return ids
    }

    private fun openWithMigrations(): ChipboxDatabase = Room.databaseBuilder<ChipboxDatabase>(name = path)
        .setDriver(BundledSQLiteDriver())
        .addMigrations(MIGRATION_11_12, MIGRATION_12_13)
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

    private data class SeededIds(val gameId: Long, val artistId: Long)

    private companion object {
        const val PREVIOUS_VERSION = 12
        const val MIGRATED_VERSION = 13
        val JOIN_INDICES = listOf(
            "game_artist_join" to "index_game_artist_join_artistId",
            "track_artist_join" to "index_track_artist_join_artistId",
        )
    }
}
