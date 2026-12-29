package net.sigmabeta.chipbox.database

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.entities.ArtistEntity
import net.sigmabeta.chipbox.entities.GameEntity

/** Reading a row a prune deleted returns null through the nullable DAO lookups, not a throw. */
class MissingRowDaoTest {

    private lateinit var directory: File
    private lateinit var path: String

    @BeforeTest
    fun createDirectory() {
        directory = Files.createTempDirectory("chipbox-missing-row").toFile()
        path = File(directory, "library.db").absolutePath
    }

    @AfterTest
    fun deleteDirectory() {
        directory.deleteRecursively()
    }

    @Test
    fun `missing game and artist lookups return null`() = runTest {
        val database = Room.databaseBuilder<ChipboxDatabase>(name = path)
            .setDriver(BundledSQLiteDriver())
            .build()
        try {
            val gameId = database.gameDao().insert(GameEntity("Game", null, "/g", "sig"))
            val artistId = database.artistDao().insert(ArtistEntity("Composer"))
            assertNotNull(database.gameDao().getGameOrNullSync(gameId))
            assertNotNull(database.artistDao().getArtistByIdOrNullSync(artistId))

            database.gameDao().deleteByIds(listOf(gameId))
            database.artistDao().deleteOrphans()

            assertNull(database.gameDao().getGameOrNullSync(gameId))
            assertNull(database.artistDao().getArtistByIdOrNullSync(artistId))
        } finally {
            database.close()
        }
    }
}
