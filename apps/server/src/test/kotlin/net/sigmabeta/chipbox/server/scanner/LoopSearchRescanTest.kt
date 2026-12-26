package net.sigmabeta.chipbox.server.scanner

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.RawGame
import net.sigmabeta.chipbox.repository.RawTrack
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
            assertTrue(runBlocking { repository.saveLoopSearch(scanned.id, scanned.fileStamp, 1, 97_000L) })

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
                assertFalse(repository.saveLoopSearch(real.id, real.fileStamp, 1, 97_000L))
                assertFalse(repository.saveLoopSearch(real.id, real.fileStamp, 1, null))
                assertTrue(repository.saveLoopSearch(madeUp.id, madeUp.fileStamp, 1, 97_000L))
            }
            assertEquals(TrackLengthSource.FILE, real.lengthSource)
            assertEquals(real, track("Real"))
            assertEquals(97_000L, track("Made up").trackLengthMs)
            assertEquals(TrackLengthSource.DETECTED, track("Made up").lengthSource)

            assertTrue(runBlocking { repository.saveLoopSearch(madeUp.id, madeUp.fileStamp, 2, null) })
            assertEquals(madeUp.copy(loopDetectorVersion = 2), track("Made up"))
        }
    }

    @Test
    fun `a track stored before sources were recorded is changed only at exactly the default length`() {
        RealRepository().use { database ->
            val repository = database.repository
            val titles = listOf("Found" to DEFAULT_LENGTH_MS, "No loop" to DEFAULT_LENGTH_MS, "Other" to 149_999L)
            val stored = titles.map { (title, length) -> unrecorded("/library/$title.spc", title, length) }
            runBlocking { repository.upsertGame(oldGame(stored)) }
            fun track(title: String) = repository.allTracks().single { it.title == title }
            val noLoop = track("No loop")
            val other = track("Other")
            assertEquals(TrackLengthSource.UNKNOWN, other.lengthSource)

            runBlocking {
                assertTrue(repository.saveLoopSearch(track("Found").id, track("Found").fileStamp, 1, 97_000L))
                assertTrue(repository.saveLoopSearch(noLoop.id, noLoop.fileStamp, 1, null))
                assertFalse(repository.saveLoopSearch(other.id, other.fileStamp, 1, 97_000L))
                assertFalse(repository.saveLoopSearch(other.id, other.fileStamp, 1, null))
            }

            assertEquals(97_000L, track("Found").trackLengthMs)
            assertEquals(TrackLengthSource.DETECTED, track("Found").lengthSource)
            assertEquals(1, track("Found").loopDetectorVersion)
            assertEquals(
                noLoop.copy(lengthSource = TrackLengthSource.DEFAULT, loopDetectorVersion = 1),
                track("No loop"),
            )
            assertEquals(other, track("Other"))
        }
    }

    @Test
    fun `a rescan puts back a real length of exactly the default that a search replaced`() {
        val corpus = tempDir("loop-corpus")
        val workDir = tempDir("loop-work")
        File(corpus, "real.spc").writeBytes(spcFile(title = "Real", lengthSeconds = REAL_SECONDS))
        File(corpus, "made-up.spc").writeBytes(spcFile(title = "Made up", lengthSeconds = 0))
        RealRepository().use { database ->
            val repository = database.repository
            // Store the files' tracks as a library from before sources were recorded has them.
            scanCorpus(corpus, workDir, repository = repository)
            val old = repository.allTracks().map { unrecorded(it.path, it.title, DEFAULT_LENGTH_MS, it.source) }
            val folder = runBlocking { repository.folderSnapshots() }.keys.single()
            runBlocking { repository.upsertGame(oldGame(old, folder)) }
            for (track in repository.allTracks()) {
                assertEquals(TrackLengthSource.UNKNOWN, track.lengthSource)
                assertTrue(runBlocking { repository.saveLoopSearch(track.id, track.fileStamp, 1, 97_000L) })
            }

            scanCorpus(corpus, workDir, repository = repository)

            val rescanned = repository.allTracks().associateBy { it.title }
            assertEquals(setOf("Real", "Made up"), rescanned.keys)
            assertEquals(TrackLengthSource.FILE, rescanned.getValue("Real").lengthSource)
            assertEquals(TrackLengthSource.DEFAULT, rescanned.getValue("Made up").lengthSource)
            for (track in rescanned.values) {
                assertEquals(DEFAULT_LENGTH_MS, track.trackLengthMs)
                assertEquals(0, track.loopDetectorVersion)
            }
        }
    }

    private fun unrecorded(path: String, title: String, length: Long, source: String = "test") = RawTrack(
        path = path,
        source = source,
        title = title,
        artist = "Composer",
        game = "Old game",
        length = length,
        trackNumber = 0,
        fadeLengthMs = 6_000L,
        extension = "spc",
    )

    private fun oldGame(tracks: List<RawTrack>, folder: String = "/library/old") = RawGame(
        title = "Old game",
        photoUrl = null,
        folderKey = folder,
        folderSignature = "old",
        tracks = tracks,
    )

    @Test
    fun `a search of an older version of the file is not saved`() {
        val corpus = tempDir("loop-corpus")
        val workDir = tempDir("loop-work")
        val file = File(corpus, "made-up.spc")
        file.writeBytes(spcFile(title = "Made up", lengthSeconds = 0))
        RealRepository().use { database ->
            val repository = database.repository
            scanCorpus(corpus, workDir, repository = repository)
            val searched = repository.allTracks().single()
            assertTrue(file.setLastModified(1_000_000L))
            scanCorpus(corpus, workDir, repository = repository)
            val rescanned = repository.allTracks().single()

            runBlocking {
                assertFalse(repository.saveLoopSearch(searched.id, searched.fileStamp, 1, 97_000L))
                assertFalse(repository.saveLoopSearch(searched.id, searched.fileStamp, 1, null))
            }

            assertEquals(searched.id, rescanned.id)
            assertNotEquals(searched.fileStamp, rescanned.fileStamp)
            assertEquals(rescanned, repository.allTracks().single())
        }
    }

    // A save reloads open flows at any moment, so a rescan must never leave a moment without links.

    @Test
    fun `an open artist never loses its tracks or games while they are rescanned`() =
        assertArtistStaysComplete(folderFor = { "/library/game" })

    @Test
    fun `an open artist never loses its tracks while renamed folders adopt them`() =
        assertArtistStaysComplete(folderFor = { scan -> "/library/game $scan" })

    /**
     * Saves reload an artist's open flow [RELOADS] times, each while the artist's game is rescanned
     * [RESCANS_PER_RELOAD] times, and no reload may miss a track. Each save waits for its own reload:
     * saves made back to back restart it every time and could keep the flow from ever emitting.
     */
    private fun assertArtistStaysComplete(folderFor: (Int) -> String) {
        RealRepository().use { database ->
            val repository = database.repository
            runBlocking(Dispatchers.Default) {
                repository.upsertGame(linkedGame(folderFor(0)))
                val track = repository.getTrack(repository.allTracks().first().id, withArtists = true)!!
                val artistId = track.artists!!.single().id
                val seen = Channel<Pair<Int, Int>>(Channel.UNLIMITED)
                val collector = launch {
                    repository.getArtist(artistId, withTracks = true, withGames = true)
                        .onEach { if (it is Data.Failed) fail("the open flow failed and ended: ${it.message}") }
                        .succeeded()
                        .collect { seen.send(it!!.tracks!!.size to it.games!!.size) }
                }
                val emissions = mutableListOf<Pair<Int, Int>>()
                var rescans = 0
                val finished = withTimeoutOrNull(RELOADS_TIMEOUT_MS) {
                    emissions += seen.receive()
                    repeat(RELOADS) {
                        val rescanning = launch {
                            repeat(RESCANS_PER_RELOAD) { repository.upsertGame(linkedGame(folderFor(++rescans))) }
                        }
                        assertTrue(repository.saveLoopSearch(track.id, track.fileStamp, 1, 97_000L))
                        emissions += seen.receive()
                        rescanning.join()
                    }
                }
                collector.cancelAndJoin()

                assertNotNull(
                    finished,
                    "the open flow emitted ${emissions.size} times in $RELOADS_TIMEOUT_MS ms and $rescans rescans; " +
                        "expected its first emission and $RELOADS reloads",
                )
                assertEquals(emptyList(), emissions.filter { (tracks, games) -> tracks != LINKED_TRACKS || games < 1 })
            }
        }
    }

    private fun linkedGame(folder: String) = RawGame(
        title = "Game",
        photoUrl = null,
        folderKey = folder,
        folderSignature = "signature",
        tracks = List(LINKED_TRACKS) { index ->
            RawTrack(
                path = "/library/tracks.nsf",
                source = "test",
                title = "Track $index",
                artist = "Composer",
                game = "Game",
                length = DEFAULT_LENGTH_MS,
                trackNumber = index,
                fadeLengthMs = 6_000L,
                extension = "nsf",
                lengthSource = TrackLengthSource.DEFAULT,
                fileStamp = "10-20",
            )
        },
    )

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

                repository.saveLoopSearch(track.id, track.fileStamp, 1, 97_000L)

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
        const val RELOADS = 100
        const val RESCANS_PER_RELOAD = 5
        const val RELOADS_TIMEOUT_MS = 60_000L
        const val LINKED_TRACKS = 40

        /** The scanner adds 2 s to a length tagged without a fade, which makes this 2:30. */
        const val REAL_SECONDS = 148
    }
}
