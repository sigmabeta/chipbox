package net.sigmabeta.chipbox.scanner.real

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.contentsource.LibraryFileInfo
import net.sigmabeta.chipbox.contentsource.LibraryFolderInfo
import net.sigmabeta.chipbox.contentsource.LibraryLocationInfo
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.readers.Readers
import net.sigmabeta.chipbox.repository.GameWriteOutcome
import net.sigmabeta.chipbox.repository.GameWriteResult
import net.sigmabeta.chipbox.repository.RawGame
import net.sigmabeta.chipbox.repository.RawTrack
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

/** What the scanner records about a track's length: where it came from, and the stamp of its files. */
class RealScannerLengthSourceTest {

    @Test
    fun `a file with no length gets the default and says so`() = runTest {
        val track = scan(psf("a.psf", "title=A")).single()

        assertEquals(DEFAULT_LENGTH_MS, track.length)
        assertEquals(TrackLengthSource.DEFAULT, track.lengthSource)
        assertEquals(0, track.loopDetectorVersion)
    }

    @Test
    fun `a length from the file's tags is the file's`() = runTest {
        val track = scan(psf("a.psf", "title=A\nlength=1:00\nfade=5")).single()

        assertEquals(60_000L, track.length)
        assertEquals(TrackLengthSource.FILE, track.lengthSource)
    }

    @Test
    fun `a length from an m3u counts as the file's`() = runTest {
        val track = scan(nsf("a.nsf"), m3u("a.nsf::NSF,1,Overlay,1:00,,5")).single()

        assertEquals("Overlay", track.title)
        assertEquals(60_000L, track.length)
        assertEquals(TrackLengthSource.FILE, track.lengthSource)
    }

    @Test
    fun `an m3u entry without a length leaves the default a default`() = runTest {
        for (entry in listOf("a.nsf::NSF,1,Overlay", "a.nsf::NSF,1,Overlay,,,")) {
            val track = scan(nsf("a.nsf"), m3u(entry)).single()

            assertEquals("Overlay", track.title)
            assertEquals(DEFAULT_LENGTH_MS, track.length, entry)
            assertEquals(TrackLengthSource.DEFAULT, track.lengthSource, entry)
        }
    }

    @Test
    fun `a blank or zero m3u length or blank fade leaves the file's own values in place`() = runTest {
        for (entry in listOf("a.nsfe::NSFE,1,Overlay,,,", "a.nsfe::NSFE,1,Overlay,0:00,,")) {
            val track = scan(nsfe("a.nsfe", lengthMs = 60_000, fadeMs = 5_000), m3u(entry)).single()

            assertEquals(60_000L, track.length, entry)
            assertEquals(TrackLengthSource.FILE, track.lengthSource, entry)
            assertEquals(5_000L, track.fadeLengthMs, entry)
        }
    }

    @Test
    fun `the file stamp follows the track's own file and its chain and nothing else`() = runTest {
        val track = psf("a.psf", "_lib=b.psflib")
        val lib = psf("b.psflib", "_lib=c.psflib")
        val nestedLib = psf("c.psflib", "")
        val other = psf("z.psf", "title=Z")
        suspend fun stamp(vararg files: TestFile) = scan(*files).single { it.path == track.path }.fileStamp

        val original = stamp(track, lib, nestedLib, other)

        assertNotEquals("", original)
        assertEquals(original, stamp(track, lib, nestedLib, other))
        assertEquals(original, stamp(track, lib, nestedLib, other.copy(modifiedMs = 2)))
        assertEquals(original, stamp(track, lib, nestedLib))
        assertNotEquals(original, stamp(track.copy(modifiedMs = 2), lib, nestedLib, other))
        assertNotEquals(original, stamp(track, lib.copy(modifiedMs = 2), nestedLib, other))
        assertNotEquals(original, stamp(track, lib, nestedLib.copy(modifiedMs = 2), other))
        assertNotEquals(original, stamp(track, lib, psf("c.psflib", "comment=longer"), other))
        assertNotEquals(original, stamp(track, lib, other), "a chain file going missing is a change")
    }

    @Test
    fun `a file whose modified time is unknown leaves the stamp empty`() = runTest {
        val track = psf("a.psf", "_lib=b.psflib")
        val lib = psf("b.psflib", "")
        suspend fun stamp(vararg files: TestFile) = scan(*files).single { it.path == track.path }.fileStamp

        assertNotEquals("", stamp(track, lib))
        assertEquals("", stamp(track.copy(modifiedMs = 0), lib))
        assertEquals("", stamp(track.copy(modifiedMs = -1), lib))
        assertEquals("", stamp(track, lib.copy(modifiedMs = 0)), "a chain file counts too")
    }

    private suspend fun scan(vararg files: TestFile): List<RawTrack> {
        val repository = CapturingRepository()
        val hatchet = BluntHatchet()
        val scanner = RealScanner(
            repository = repository,
            librarySource = InMemorySource(files.toList()),
            readers = Readers(hatchet),
            hatchet = hatchet,
            dispatcher = Dispatchers.Default,
        )
        scanner.startScan()
        assertIs<ScannerState.Complete>(
            scanner.state().first { it is ScannerState.Complete || it is ScannerState.Failed }
        )
        return repository.games.single().tracks
    }

    private data class TestFile(val name: String, val bytes: ByteArray, val modifiedMs: Long = 1) {
        val path = "$FOLDER/$name"
    }

    /** Minimal PSF header + `[TAG]` block, as the reader accepts it. */
    private fun psf(name: String, tags: String): TestFile {
        val header = ByteArray(PSF_HEADER_SIZE)
        "PSF".encodeToByteArray().copyInto(header)
        header[3] = 0x01 // PSX
        return TestFile(name, header + "[TAG]$tags\n".encodeToByteArray())
    }

    /** A one-song NSF: a format that never carries a length of its own. */
    private fun nsf(name: String): TestFile {
        val bytes = ByteArray(NSF_HEADER_SIZE)
        "NESM".encodeToByteArray().copyInto(bytes)
        bytes[4] = 0x1A
        bytes[5] = 1 // version
        bytes[6] = 1 // song count
        bytes[7] = 1 // first song
        return TestFile(name, bytes)
    }

    /** A one-track NSFE carrying its own length and fade. */
    private fun nsfe(name: String, lengthMs: Long, fadeMs: Long): TestFile {
        fun intLe(value: Int) = byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte(),
        )
        fun chunk(id: String, content: ByteArray) =
            intLe(content.size) + id.encodeToByteArray() + content
        val info = ByteArray(9).also { it[8] = 1 }
        val bytes = "NSFE".encodeToByteArray() +
            chunk("INFO", info) +
            chunk("tlbl", "A".encodeToByteArray()) +
            chunk("time", intLe(lengthMs.toInt())) +
            chunk("fade", intLe(fadeMs.toInt())) +
            chunk("NEND", ByteArray(0))
        return TestFile(name, bytes)
    }

    private fun m3u(entry: String) = TestFile("list.m3u", entry.encodeToByteArray())

    private class CapturingRepository : Repository by FakeRepository(emptyMap()) {
        val games = mutableListOf<RawGame>()

        override suspend fun upsertGame(rawGame: RawGame): GameWriteOutcome {
            games += rawGame
            return GameWriteOutcome(1L, GameWriteResult.ADDED)
        }
    }

    private class InMemorySource(private val files: List<TestFile>) : LibrarySource {
        override val sourceId = "test"
        override val locations = MutableStateFlow(listOf(LibraryLocationInfo("/library", "Library")))

        override fun scanFolders(): Flow<LibraryFolderInfo> = flowOf(
            LibraryFolderInfo(
                FOLDER,
                files.map {
                    LibraryFileInfo(
                        identifier = it.path,
                        parentFolderId = FOLDER,
                        name = it.name,
                        extension = it.name.substringAfterLast('.'),
                        mimeType = null,
                        sizeBytes = it.bytes.size.toLong(),
                        lastModifiedMs = it.modifiedMs,
                    )
                },
            )
        )

        override suspend fun openBytes(identifier: String) = files.firstOrNull { it.path == identifier }?.bytes
        override fun addLibraryLocation(identifier: String) = Unit
        override fun removeLibraryLocation(identifier: String) = Unit
    }

    private companion object {
        const val FOLDER = "/library/Game"
        const val PSF_HEADER_SIZE = 16
        const val NSF_HEADER_SIZE = 0x80
    }
}
