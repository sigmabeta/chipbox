package net.sigmabeta.chipbox.repository.database

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import net.sigmabeta.chipbox.database.dao.TrackDao
import net.sigmabeta.chipbox.database.fake.FakeDatabase
import net.sigmabeta.chipbox.entities.TrackEntity
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.GameWriteResult
import net.sigmabeta.chipbox.repository.RawGame
import net.sigmabeta.chipbox.repository.RawTrack
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Saving a loop search's result, and what a rescan does to it. */
@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseRepositoryLoopSearchTest {

    private val db = FakeDatabase()
    private val trackDao = HookedTrackDao(db.trackDao)
    private val repo = DatabaseRepository(
        artistDao = db.artistDao,
        gameDao = db.gameDao,
        trackDao = trackDao,
        gameArtistDao = db.gameArtistDao,
        trackArtistDao = db.trackArtistDao,
        searchHistoryDao = db.searchHistoryDao,
        hatchet = BluntHatchet(),
        dispatcher = UnconfinedTestDispatcher(),
    )

    // ---- saving ----

    @Test
    fun `a found loop replaces a default length and leaves the fade alone`() = runTest {
        val id = scanOne(raw())

        assertTrue(repo.saveLoopSearch(id, STAMP, detectorVersion = 2, detectedLengthMs = 97_000L))

        val track = db.tracks.getValue(id)
        assertLength(track, 97_000L, TrackLengthSource.DETECTED, version = 2)
        assertEquals(FADE_MS, track.fadeLengthMs)
    }

    @Test
    fun `no loop found marks the track searched and keeps its default length`() = runTest {
        val id = scanOne(raw())

        assertTrue(repo.saveLoopSearch(id, STAMP, detectorVersion = 2, detectedLengthMs = null))

        assertLength(db.tracks.getValue(id), DEFAULT_LENGTH_MS, TrackLengthSource.DEFAULT, version = 2)
    }

    @Test
    fun `no loop found by a newer version withdraws an older version's length`() = runTest {
        val id = scanOne(raw())
        repo.saveLoopSearch(id, STAMP, detectorVersion = 1, detectedLengthMs = 97_000L)

        assertTrue(repo.saveLoopSearch(id, STAMP, detectorVersion = 2, detectedLengthMs = null))

        val track = db.tracks.getValue(id)
        assertLength(track, DEFAULT_LENGTH_MS, TrackLengthSource.DEFAULT, version = 2)
        assertEquals(FADE_MS, track.fadeLengthMs)
    }

    @Test
    fun `a length from the file or of unknown origin is never overwritten`() = runTest {
        for (source in listOf(TrackLengthSource.FILE, TrackLengthSource.UNKNOWN)) {
            val id = scanOne(raw(length = 60_000L, source = source))
            val before = db.tracks.getValue(id)

            assertFalse(repo.saveLoopSearch(id, STAMP, detectorVersion = 1, detectedLengthMs = 97_000L))
            assertFalse(repo.saveLoopSearch(id, STAMP, detectorVersion = 1, detectedLengthMs = null))

            assertEquals(before, db.tracks.getValue(id))
        }
        assertFalse(repo.saveLoopSearch(999L, STAMP, detectorVersion = 1, detectedLengthMs = 97_000L))
    }

    @Test
    fun `an unrecorded length of exactly the default is replaced like a default one`() = runTest {
        val old = raw(source = TrackLengthSource.UNKNOWN, stamp = "")
        val found = scanOne(old)
        assertTrue(repo.saveLoopSearch(found, "", detectorVersion = 1, detectedLengthMs = 97_000L))
        assertLength(db.tracks.getValue(found), 97_000L, TrackLengthSource.DETECTED, version = 1)

        repo.upsertGame(game(old))
        assertLength(db.tracks.getValue(found), DEFAULT_LENGTH_MS, TrackLengthSource.UNKNOWN, version = 0)
        assertTrue(repo.saveLoopSearch(found, "", detectorVersion = 1, detectedLengthMs = null))
        assertLength(db.tracks.getValue(found), DEFAULT_LENGTH_MS, TrackLengthSource.DEFAULT, version = 1)
    }

    @Test
    fun `a search of an older version of the file changes nothing`() = runTest {
        val id = scanOne(raw(stamp = STAMP))
        val searched = repo.getTrack(id)!!.fileStamp
        repo.upsertGame(game(raw(stamp = "changed")))
        val rescanned = db.tracks.getValue(id)

        assertFalse(repo.saveLoopSearch(id, searched, detectorVersion = 1, detectedLengthMs = 97_000L))
        assertFalse(repo.saveLoopSearch(id, searched, detectorVersion = 1, detectedLengthMs = null))
        assertEquals(rescanned, db.tracks.getValue(id))

        assertTrue(repo.saveLoopSearch(id, repo.getTrack(id)!!.fileStamp, 1, 97_000L))
    }

    @Test
    fun `a non-positive length or version is rejected`() = runTest {
        val id = scanOne(raw())
        val before = db.tracks.getValue(id)

        assertFailsWith<IllegalArgumentException> { repo.saveLoopSearch(id, STAMP, 0, 97_000L) }
        assertFailsWith<IllegalArgumentException> { repo.saveLoopSearch(id, STAMP, 0, null) }
        assertFailsWith<IllegalArgumentException> { repo.saveLoopSearch(id, STAMP, 1, 0L) }
        assertFailsWith<IllegalArgumentException> { repo.saveLoopSearch(id, STAMP, 1, -1L) }

        assertEquals(before, db.tracks.getValue(id))
    }

    @Test
    fun `reads after a save show the new length`() = runTest {
        val id = scanOne(raw())
        val gameId = db.games.keys.single()
        val artistId = db.artists.keys.single()
        suspend fun gameLength() = repo.getGame(gameId, withTracks = true).loaded()?.tracks?.single()?.trackLengthMs
        suspend fun artistLength() =
            repo.getArtist(artistId, withTracks = true).loaded()?.tracks?.single()?.trackLengthMs
        // Fill the track-list caches with the old length first.
        assertEquals(DEFAULT_LENGTH_MS, gameLength())
        assertEquals(DEFAULT_LENGTH_MS, artistLength())

        repo.saveLoopSearch(id, STAMP, detectorVersion = 1, detectedLengthMs = 97_000L)

        assertEquals(97_000L, gameLength())
        assertEquals(97_000L, artistLength())
        val byId = repo.getTrack(id)
        assertEquals(97_000L, byId?.trackLengthMs)
        assertEquals(TrackLengthSource.DETECTED, byId?.lengthSource)
        assertEquals(1, byId?.loopDetectorVersion)
        assertEquals(97_000L, repo.getAllTracks().loaded().single().trackLengthMs)
    }

    @Test
    fun `a game flow that is already open shows the new length`() = runTest {
        val id = scanOne(raw())
        val lengths = mutableListOf<Long?>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.getGame(db.games.keys.single(), withTracks = true).collect { data ->
                if (data is Data.Succeeded<Game?>) lengths += data.data?.tracks?.single()?.trackLengthMs
            }
        }

        repo.saveLoopSearch(id, STAMP, detectorVersion = 1, detectedLengthMs = 97_000L)

        assertEquals(DEFAULT_LENGTH_MS, lengths.first())
        assertEquals(97_000L, lengths.last())
        collector.cancel()
    }

    @Test
    fun `a save cancelled once its write has landed still refreshes reads and open flows`() = runTest {
        val id = scanOne(raw())
        val gameId = db.games.keys.single()
        val lengths = mutableListOf<Long?>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) {
            repo.getGame(gameId, withTracks = true).collect { data ->
                if (data is Data.Succeeded<Game?>) lengths += data.data?.tracks?.single()?.trackLengthMs
            }
        }
        lateinit var save: Job
        trackDao.afterSave = {
            save.cancel()
            yield() // as a real query does, notice the cancellation on the way back
        }
        save = launch(start = CoroutineStart.LAZY) { repo.saveLoopSearch(id, STAMP, 1, 97_000L) }

        save.join()

        assertTrue(save.isCancelled)
        assertEquals(97_000L, db.tracks.getValue(id).trackLengthMs, "the write itself landed")
        assertEquals(97_000L, repo.getGame(gameId, withTracks = true).loaded()?.tracks?.single()?.trackLengthMs)
        assertEquals(97_000L, lengths.last())
        collector.cancelAndJoin()
    }

    // ---- rescans ----

    @Test
    fun `a touched file with the same content is unchanged but its new stamp is stored`() = runTest {
        val id = scanOne(raw(stamp = STAMP))
        db.tracks[id] = db.tracks.getValue(id).copy(dateAdded = 1, dateLastUpdated = 1)
        val gameId = db.games.keys.single()
        db.games[gameId] = db.games.getValue(gameId).copy(dateAdded = 1, dateLastUpdated = 1)
        val before = db.tracks.getValue(id)

        val outcome = repo.upsertGame(game(raw(stamp = "10-30"), signature = "touched"))

        assertEquals(GameWriteResult.UNCHANGED, outcome.result)
        assertEquals(before.copy(fileStamp = "10-30"), db.tracks.getValue(id))
        assertEquals(1, db.games.getValue(gameId).dateLastUpdated)
    }

    @Test
    fun `a touched file that drops a search that found no loop is a change`() = runTest {
        val id = scanOne(raw(stamp = STAMP))
        repo.saveLoopSearch(id, STAMP, detectorVersion = 1, detectedLengthMs = null)

        val outcome = repo.upsertGame(game(raw(stamp = "10-30")))

        assertEquals(GameWriteResult.UPDATED, outcome.result)
        assertLength(db.tracks.getValue(id), DEFAULT_LENGTH_MS, TrackLengthSource.DEFAULT, version = 0)
    }

    @Test
    fun `a save that lands after a rescan read the rows survives it`() = runTest {
        saveDuringScan(folder = "/library/game") { save -> trackDao.afterRead = save }
    }

    @Test
    fun `a save made as a rescan writes the rows survives it`() = runTest {
        saveDuringScan(folder = "/library/game") { save -> trackDao.beforeUpdateAll = save }
    }

    @Test
    fun `a save that lands after an adopting scan read the rows survives it`() = runTest {
        saveDuringScan(folder = "/library/renamed") { save -> trackDao.afterRead = save }
    }

    @Test
    fun `a save made as an adopting scan writes the rows survives it`() = runTest {
        saveDuringScan(folder = "/library/renamed") { save -> trackDao.beforeUpdateAll = save }
    }

    @Test
    fun `a rescan that drops a search saved after it read the rows reports a change`() = runTest {
        val id = scanOne(raw(stamp = STAMP))
        trackDao.afterRead = { repo.saveLoopSearch(id, STAMP, detectorVersion = 1, detectedLengthMs = 97_000L) }

        // Against the rows as first read, only the stamp differs.
        val outcome = repo.upsertGame(game(raw(stamp = "10-30")))

        assertEquals(GameWriteResult.UPDATED, outcome.result)
        assertLength(db.tracks.getValue(id), DEFAULT_LENGTH_MS, TrackLengthSource.DEFAULT, version = 0)
    }

    @Test
    fun `a rescan keeps a detected length and reports the game unchanged`() = runTest {
        val id = scanOne(raw())
        repo.saveLoopSearch(id, STAMP, detectorVersion = 2, detectedLengthMs = 97_000L)
        val before = db.tracks.getValue(id)

        val outcome = repo.upsertGame(game(raw(), signature = "another file changed"))

        assertEquals(GameWriteResult.UNCHANGED, outcome.result)
        assertEquals(before, db.tracks.getValue(id))
    }

    @Test
    fun `a rescan keeps the marker of a search that found no loop`() = runTest {
        val id = scanOne(raw())
        repo.saveLoopSearch(id, STAMP, detectorVersion = 2, detectedLengthMs = null)

        val outcome = repo.upsertGame(game(raw()))

        assertEquals(GameWriteResult.UNCHANGED, outcome.result)
        assertLength(db.tracks.getValue(id), DEFAULT_LENGTH_MS, TrackLengthSource.DEFAULT, version = 2)
    }

    @Test
    fun `a rescan that changes other metadata still keeps the detected length`() = runTest {
        val id = scanOne(raw())
        repo.saveLoopSearch(id, STAMP, detectorVersion = 2, detectedLengthMs = 97_000L)

        val outcome = repo.upsertGame(game(raw().copy(title = "From a new m3u")))

        assertEquals(GameWriteResult.UPDATED, outcome.result)
        assertEquals("From a new m3u", db.tracks.getValue(id).title)
        assertLength(db.tracks.getValue(id), 97_000L, TrackLengthSource.DETECTED, version = 2)
    }

    @Test
    fun `a changed file drops the old search`() = runTest {
        val id = scanOne(raw())
        repo.saveLoopSearch(id, STAMP, detectorVersion = 2, detectedLengthMs = 97_000L)

        val outcome = repo.upsertGame(game(raw(stamp = "changed")))

        assertEquals(GameWriteResult.UPDATED, outcome.result)
        assertLength(db.tracks.getValue(id), DEFAULT_LENGTH_MS, TrackLengthSource.DEFAULT, version = 0)
    }

    @Test
    fun `an empty file stamp never counts as unchanged`() = runTest {
        val id = scanOne(raw(stamp = ""))
        assertTrue(repo.saveLoopSearch(id, "", detectorVersion = 2, detectedLengthMs = 97_000L))

        repo.upsertGame(game(raw(stamp = "")))

        assertLength(db.tracks.getValue(id), DEFAULT_LENGTH_MS, TrackLengthSource.DEFAULT, version = 0)
    }

    @Test
    fun `a length of the file's own replaces a detected one`() = runTest {
        val id = scanOne(raw())
        repo.saveLoopSearch(id, STAMP, detectorVersion = 2, detectedLengthMs = 97_000L)

        // The stamp is the same: the length can come from an m3u added beside the file.
        repo.upsertGame(game(raw(length = 60_000L, source = TrackLengthSource.FILE)))

        assertLength(db.tracks.getValue(id), 60_000L, TrackLengthSource.FILE, version = 0)
    }

    @Test
    fun `a track adopted by a renamed folder keeps its search unless its file changed`() = runTest {
        val id = scanOne(raw())
        repo.saveLoopSearch(id, STAMP, detectorVersion = 2, detectedLengthMs = 97_000L)

        val renamed = repo.upsertGame(game(raw(), folder = "/library/renamed"))

        assertEquals(GameWriteResult.ADDED, renamed.result)
        assertEquals(renamed.gameId, db.tracks.getValue(id).gameId)
        assertLength(db.tracks.getValue(id), 97_000L, TrackLengthSource.DETECTED, version = 2)

        repo.upsertGame(game(raw(stamp = "changed"), folder = "/library/renamed-again"))

        assertLength(db.tracks.getValue(id), DEFAULT_LENGTH_MS, TrackLengthSource.DEFAULT, version = 0)
    }

    // ---- helpers ----

    /** Rescans the one track into [folder], retitled so its row is written, saving a search at [hook]. */
    private suspend fun TestScope.saveDuringScan(folder: String, hook: (suspend () -> Unit) -> Unit) {
        val id = scanOne(raw())
        var save: Job? = null
        // Not awaited: a save has to be free to wait for the scan's write.
        hook {
            save = launch(start = CoroutineStart.UNDISPATCHED) {
                assertTrue(repo.saveLoopSearch(id, STAMP, detectorVersion = 1, detectedLengthMs = 97_000L))
            }
        }

        repo.upsertGame(game(raw().copy(title = "Retitled"), folder = folder))
        checkNotNull(save) { "the scan never reached the hook" }.join()

        val track = db.tracks.getValue(id)
        assertEquals("Retitled", track.title)
        assertLength(track, 97_000L, TrackLengthSource.DETECTED, version = 1)
    }

    /** Runs each hook once, at the named point of the call it wraps. */
    private class HookedTrackDao(private val delegate: TrackDao) : TrackDao by delegate {
        var afterRead: (suspend () -> Unit)? = null
        var beforeUpdateAll: (suspend () -> Unit)? = null
        var afterSave: (suspend () -> Unit)? = null

        override suspend fun getTracksForGameSync(gameId: Long): List<TrackEntity> =
            delegate.getTracksForGameSync(gameId).also { runAfterRead() }

        override suspend fun getTracksForPaths(paths: List<String>): List<TrackEntity> =
            delegate.getTracksForPaths(paths).also { if (it.isNotEmpty()) runAfterRead() }

        override suspend fun updateAll(tracks: List<TrackEntity>) {
            val hook = beforeUpdateAll
            beforeUpdateAll = null
            hook?.invoke()
            delegate.updateAll(tracks)
        }

        override suspend fun saveDetectedLength(
            trackId: Long,
            expectedFileStamp: String,
            lengthMs: Long,
            detectorVersion: Int,
        ): Int = delegate.saveDetectedLength(trackId, expectedFileStamp, lengthMs, detectorVersion)
            .also { afterSave?.invoke() }

        private suspend fun runAfterRead() {
            val hook = afterRead
            afterRead = null
            hook?.invoke()
        }
    }

    private suspend fun scanOne(track: RawTrack): Long {
        repo.upsertGame(game(track))
        return db.tracks.values.single().id
    }

    private fun assertLength(track: TrackEntity, lengthMs: Long, source: TrackLengthSource, version: Int) {
        assertEquals(lengthMs, track.trackLengthMs)
        assertEquals(source.name, track.lengthSource)
        assertEquals(version, track.loopDetectorVersion)
    }

    private suspend fun <T> Flow<Data<T>>.loaded(): T =
        assertIs<Data.Succeeded<T>>(first { it !is Data.Loading }).data

    private fun game(track: RawTrack, folder: String = "/library/game", signature: String = "sig") = RawGame(
        title = "Game",
        photoUrl = null,
        folderKey = folder,
        folderSignature = signature,
        tracks = listOf(track),
    )

    private fun raw(
        length: Long = DEFAULT_LENGTH_MS,
        source: TrackLengthSource = TrackLengthSource.DEFAULT,
        stamp: String = STAMP,
    ) = RawTrack(
        path = "/library/game/track.nsf",
        source = "test",
        title = "Track",
        artist = "Composer",
        game = "Game",
        length = length,
        trackNumber = 0,
        fadeLengthMs = FADE_MS,
        extension = "nsf",
        lengthSource = source,
        fileStamp = stamp,
    )

    private companion object {
        const val FADE_MS = 6_000L
        const val STAMP = "10-20"
    }
}
