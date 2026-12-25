package net.sigmabeta.chipbox.scanner.real

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.contentsource.LibraryFileInfo
import net.sigmabeta.chipbox.contentsource.LibraryFolderInfo
import net.sigmabeta.chipbox.contentsource.LibraryLocationInfo
import net.sigmabeta.chipbox.contentsource.LibrarySource
import net.sigmabeta.chipbox.contentsource.fake.FakeLibrarySource
import net.sigmabeta.chipbox.readers.Readers
import net.sigmabeta.chipbox.repository.fake.FakeRepository
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.chipbox.telemetry.recordRescanFinished
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeTelemetry
import net.sigmabeta.sage.testing.FakeTelemetry.Call
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A scan reports itself through [net.sigmabeta.sage.telemetry.Telemetry] where it runs,
 * not from a screen: every entry point (Settings' rescan row, adding a folder, the library screen)
 * calls the same `Scanner` and so counts exactly once. A scan that aborts before walking — no
 * location configured, overlapping locations refused — counts nothing, so `rescan_started` only
 * ever appears with the `rescan_finished` of a scan that actually ran.
 */
class RealScannerTelemetryTest {

    @Test
    fun `a scan reports started once and finished once with the Complete counts`() = runTest {
        val telemetry = FakeTelemetry()
        val folderId = "/library/Test Game"
        val file = psfFile(folderId = folderId)
        val scanner = RealScanner(
            repository = FakeRepository(emptyMap()),
            librarySource = OneFolderSource(
                folder = LibraryFolderInfo(folderId, listOf(file.info)),
                contents = mapOf(file.info.identifier to file.bytes),
            ),
            readers = Readers(BluntHatchet()),
            hatchet = BluntHatchet(),
            dispatcher = Dispatchers.Default,
            telemetry = telemetry,
        )

        scanner.startScan()
        val terminal = scanner.state().first { it is ScannerState.Complete || it is ScannerState.Failed }

        val complete = terminal as ScannerState.Complete
        assertEquals(
            listOf(
                Call.Action(ChipboxAction.RESCAN_STARTED, null),
            ) + FakeTelemetry().apply {
                recordRescanFinished(
                    games = complete.gamesFound,
                    tracks = complete.tracksFound,
                    failures = complete.tracksFailed,
                    skipped = complete.filesSkipped,
                )
            }.calls,
            telemetry.calls,
        )
        assertEquals(1, complete.gamesFound)
        assertEquals(1, complete.tracksFound)
    }

    @Test
    fun `an empty library reports nothing`() = runTest {
        val telemetry = FakeTelemetry()
        val scanner = RealScanner(
            repository = FakeRepository(emptyMap()),
            librarySource = OneFolderSource(folder = null, contents = emptyMap()),
            readers = Readers(BluntHatchet()),
            hatchet = BluntHatchet(),
            dispatcher = Dispatchers.Default,
            telemetry = telemetry,
        )

        scanner.startScan()
        scanner.state().first { it is ScannerState.Complete || it is ScannerState.Failed }

        // Nothing was scanned, so there is no rescan to count — not even a zero-count one.
        assertEquals(emptyList(), telemetry.calls)
    }

    @Test
    fun `a refused overlapping configuration reports nothing`() = runTest {
        val telemetry = FakeTelemetry()
        val scanner = RealScanner(
            repository = FakeRepository(emptyMap()),
            librarySource = FakeLibrarySource(
                initial = listOf(
                    LibraryLocationInfo("/library", "library"),
                    LibraryLocationInfo("/library/SNES", "SNES"),
                ),
            ),
            readers = Readers(BluntHatchet()),
            hatchet = BluntHatchet(),
            dispatcher = Dispatchers.Default,
            telemetry = telemetry,
        )

        scanner.startScan()
        assertIs<ScannerState.Failed>(
            scanner.state().first { it is ScannerState.Complete || it is ScannerState.Failed },
        )

        // The scan never walked the library, so it reports neither started nor finished.
        assertEquals(emptyList(), telemetry.calls)
    }

    private fun psfFile(folderId: String): TestFile {
        val tagBytes = "[TAG]".encodeToByteArray() + "title=Takeoff\n".encodeToByteArray()
        val bytes = ByteArray(16 + tagBytes.size)
        "PSF".encodeToByteArray().copyInto(bytes, 0)
        bytes[3] = 0x01
        tagBytes.copyInto(bytes, 16)
        return TestFile(
            info = LibraryFileInfo(
                identifier = "$folderId/01 Takeoff.psf",
                parentFolderId = folderId,
                name = "01 Takeoff.psf",
                extension = "psf",
                mimeType = null,
                sizeBytes = bytes.size.toLong(),
                lastModifiedMs = 0L,
            ),
            bytes = bytes,
        )
    }

    private data class TestFile(val info: LibraryFileInfo, val bytes: ByteArray)

    /** No configured location (the early empty-library path) or one location with [folder]. */
    private class OneFolderSource(
        private val folder: LibraryFolderInfo?,
        private val contents: Map<String, ByteArray>,
    ) : LibrarySource {
        override val sourceId: String = "test"

        override val locations = MutableStateFlow(
            if (folder == null) emptyList() else listOf(LibraryLocationInfo("/library", "Library")),
        )

        override fun scanFolders(): Flow<LibraryFolderInfo> =
            if (folder == null) emptyList<LibraryFolderInfo>().asFlow() else listOf(folder).asFlow()

        override suspend fun openBytes(identifier: String): ByteArray? = contents[identifier]

        override fun addLibraryLocation(identifier: String) = Unit

        override fun removeLibraryLocation(identifier: String) = Unit
    }
}
