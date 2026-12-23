package net.sigmabeta.chipbox.repository.database

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.database.fake.FakeDatabase
import net.sigmabeta.chipbox.entities.GameEntity
import net.sigmabeta.chipbox.entities.TrackEntity
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.sage.logging.BluntHatchet

/**
 * Tests `getAllTrackIds`: the id-only read matches `getAllTracks`'s order (title, id) and applies
 * the optional minimum length in the query rather than after loading rows.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseRepositoryTrackIdsTest {

    @Test
    fun `returns the same ids in the same order as getAllTracks across duplicate and mixed-case titles`() = runTest {
        val db = FakeDatabase()
        val repo = repo(db)
        val gameId = db.gameDao.insert(GameEntity("Game", null, "/g", "sig"))
        listOf("Same", "same", "Same", "Beta", "alpha", "beta").forEachIndexed { index, title ->
            db.trackDao.insert(
                TrackEntity(title, "/g/$index.spc", "file", 60_000L, 0, 0L, gameId),
            )
        }

        val allTracks = (repo.getAllTracks().first { it !is Data.Loading } as Data.Succeeded).data
        val ids = (repo.getAllTrackIds().first { it !is Data.Loading } as Data.Succeeded).data

        assertEquals(allTracks.map { it.id }, ids)
        assertEquals(
            listOf("Beta", "Same", "Same", "alpha", "beta", "same"),
            allTracks.map { it.title },
            "fixture must exercise case-sensitive order and duplicate-title id ties",
        )
    }

    @Test
    fun `length filter keeps tracks at the limit and excludes those just under it`() = runTest {
        val db = FakeDatabase()
        val repo = repo(db)
        val gameId = db.gameDao.insert(GameEntity("Game", null, "/g", "sig"))
        val justUnder = db.trackDao.insert(TrackEntity("A", "/g/1.spc", "file", 9_999L, 0, 0L, gameId))
        val at = db.trackDao.insert(TrackEntity("B", "/g/2.spc", "file", 10_000L, 0, 0L, gameId))
        val over = db.trackDao.insert(TrackEntity("C", "/g/3.spc", "file", 10_001L, 0, 0L, gameId))

        val all = (repo.getAllTrackIds().first { it !is Data.Loading } as Data.Succeeded).data
        val filtered = (repo.getAllTrackIds(10_000L).first { it !is Data.Loading } as Data.Succeeded).data

        assertEquals(listOf(justUnder, at, over), all)
        assertEquals(listOf(at, over), filtered)
    }

    @Test
    fun `reports Empty when the library has no tracks or none long enough`() = runTest {
        val db = FakeDatabase()
        val repo = repo(db)
        assertEquals(Data.Empty, repo.getAllTrackIds().first { it !is Data.Loading })

        val gameId = db.gameDao.insert(GameEntity("Game", null, "/g", "sig"))
        db.trackDao.insert(TrackEntity("Short", "/g/1.spc", "file", 9_999L, 0, 0L, gameId))
        assertEquals(Data.Empty, repo.getAllTrackIds(10_000L).first { it !is Data.Loading })
    }

    private fun repo(db: FakeDatabase) = DatabaseRepository(
        artistDao = db.artistDao,
        gameDao = db.gameDao,
        trackDao = db.trackDao,
        gameArtistDao = db.gameArtistDao,
        trackArtistDao = db.trackArtistDao,
        searchHistoryDao = db.searchHistoryDao,
        hatchet = BluntHatchet(),
        dispatcher = UnconfinedTestDispatcher(),
    )
}
