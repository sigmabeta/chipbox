package net.sigmabeta.chipbox.server.scanner

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.server.testing.RarEntry
import net.sigmabeta.chipbox.server.testing.RealRepository
import net.sigmabeta.chipbox.server.testing.allTracks
import net.sigmabeta.chipbox.server.testing.rar4
import net.sigmabeta.chipbox.server.testing.scanCorpus
import net.sigmabeta.chipbox.server.testing.spcFile
import net.sigmabeta.chipbox.server.testing.tempDir
import net.sigmabeta.sage.logging.BluntHatchet

/** Loop searches saved to a real database: the SQL guard, rescans by the real scanner, and open flows. */
class LoopSearchRescanTest {

    @Test
    fun `an extracted RSN member keeps its search across a folder rename but not an archive change`() {
        val corpus = tempDir("loop-corpus")
        val workDir = tempDir("loop-work")
        val archive = File(File(corpus, "Game").apply { mkdirs() }, "tiny.rsn")
        archive.writeBytes(rar4(RarEntry("01 First.spc", spcFile(title = "First", lengthSeconds = 0))))
        RealRepository().use { database ->
            val repository = database.repository
            fun scan() {
                val result = scanCorpus(corpus, workDir, ServerRsnExtractor(workDir, BluntHatchet()), repository)
                assertEquals(0, assertIs<ScannerState.Complete>(result.state).tracksFailed)
            }
            scan()
            val scanned = repository.allTracks().single()
            assertEquals(TrackLengthSource.DEFAULT, scanned.lengthSource)
            assertEquals(DEFAULT_LENGTH_MS, scanned.trackLengthMs)
            assertTrue(runBlocking { repository.saveLoopSearch(scanned.id, 1, 97_000L) })

            val renamed = File(corpus, "Renamed Game")
            assertTrue(archive.parentFile.renameTo(renamed))
            scan()

            val adopted = repository.allTracks().single()
            assertEquals(scanned.id, adopted.id)
            assertEquals(97_000L, adopted.trackLengthMs)
            assertEquals(TrackLengthSource.DETECTED, adopted.lengthSource)
            assertEquals(1, adopted.loopDetectorVersion)

            assertTrue(File(renamed, "tiny.rsn").setLastModified(1_000_000L))
            scan()

            val rescanned = repository.allTracks().single()
            assertEquals(scanned.id, rescanned.id)
            assertEquals(DEFAULT_LENGTH_MS, rescanned.trackLengthMs)
            assertEquals(TrackLengthSource.DEFAULT, rescanned.lengthSource)
            assertEquals(0, rescanned.loopDetectorVersion)
        }
    }

    @Test
    fun `the stored source decides whether a search may change a track`() {
        val corpus = tempDir("loop-corpus")
        File(corpus, "real.spc").writeBytes(spcFile(title = "Real", lengthSeconds = 10))
        File(corpus, "made-up.spc").writeBytes(spcFile(title = "Made up", lengthSeconds = 0))
        RealRepository().use { database ->
            val repository = database.repository
            scanCorpus(corpus, tempDir("loop-work"), repository = repository)
            fun track(title: String) = repository.allTracks().single { it.title == title }
            val real = track("Real")
            val madeUp = track("Made up")

            runBlocking {
                assertFalse(repository.saveLoopSearch(real.id, 1, 97_000L))
                assertFalse(repository.saveLoopSearch(real.id, 1, null))
                assertTrue(repository.saveLoopSearch(madeUp.id, 1, 97_000L))
            }
            assertEquals(TrackLengthSource.FILE, real.lengthSource)
            assertEquals(real, track("Real"))
            assertEquals(97_000L, track("Made up").trackLengthMs)
            assertEquals(TrackLengthSource.DETECTED, track("Made up").lengthSource)

            assertTrue(runBlocking { repository.saveLoopSearch(madeUp.id, 2, null) })
            assertEquals(madeUp.copy(loopDetectorVersion = 2), track("Made up"))
        }
    }

    // Room re-emits a query only when a table it reads changes, and a save writes only `track`. Unlike
    // the in-memory fake, these fail if the repository doesn't refresh the flows itself.

    @Test
    fun `an open game flow shows a saved length`() = assertOpenFlowShowsSave { track ->
        getGame(track.gameId, withTracks = true).succeeded().map { it?.tracks }
    }

    @Test
    fun `an open artist flow shows a saved length`() = assertOpenFlowShowsSave { track ->
        getArtist(track.artists!!.single().id, withTracks = true).succeeded().map { it?.tracks }
    }

    @Test
    fun `an open list of games with tracks shows a saved length`() = assertOpenFlowShowsSave {
        getAllGames(withTracks = true).succeeded().map { it.single().tracks }
    }

    private fun assertOpenFlowShowsSave(open: Repository.(Track) -> Flow<List<Track>?>) {
        val corpus = tempDir("loop-corpus")
        File(corpus, "made-up.spc").writeBytes(spcFile(title = "Made up", lengthSeconds = 0))
        RealRepository().use { database ->
            val repository = database.repository
            scanCorpus(corpus, tempDir("loop-work"), repository = repository)
            runBlocking {
                val track = repository.getTrack(repository.allTracks().single().id, withArtists = true)!!
                val lengths = Channel<Long?>(Channel.UNLIMITED)
                val collector = launch {
                    repository.open(track).collect { lengths.send(it?.single()?.trackLengthMs) }
                }
                withTimeout(FLOW_TIMEOUT_MS) { assertEquals(DEFAULT_LENGTH_MS, lengths.receive()) }

                repository.saveLoopSearch(track.id, 1, 97_000L)

                withTimeout(FLOW_TIMEOUT_MS) {
                    var shown = lengths.receive()
                    while (shown != 97_000L) shown = lengths.receive()
                }
                collector.cancel()
            }
        }
    }

    private fun <T> Flow<Data<T>>.succeeded(): Flow<T> = filterIsInstance<Data.Succeeded<T>>().map { it.data }

    private companion object {
        const val FLOW_TIMEOUT_MS = 10_000L
    }
}
