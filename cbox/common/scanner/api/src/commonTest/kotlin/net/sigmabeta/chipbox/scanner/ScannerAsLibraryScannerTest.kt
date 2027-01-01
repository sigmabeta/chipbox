package net.sigmabeta.chipbox.scanner

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.scanner.state.ScanFailureKind
import net.sigmabeta.chipbox.scanner.state.ScannerEvent
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.library.scan.LibraryScanChange
import net.sigmabeta.sage.library.scan.LibraryScanChangeKind
import net.sigmabeta.sage.library.scan.LibraryScanCount
import net.sigmabeta.sage.library.scan.LibraryScanEvent
import net.sigmabeta.sage.library.scan.LibraryScanFailure
import net.sigmabeta.sage.library.scan.LibraryScanStatus
import net.sigmabeta.sage.library.scan.LibraryScanner
import kotlin.test.Test
import kotlin.test.assertEquals

/** The scanner as SAGE's library screens see it. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScannerAsLibraryScannerTest {
    @Test
    fun `a scanner that has not scanned is idle`() = adapterTest { _, _, statuses, _ ->
        assertEquals(setOf<LibraryScanStatus>(LibraryScanStatus.Idle), statuses.toSet())
    }

    @Test
    fun `a running scan has its time and counts of games, tracks and failures`() =
        adapterTest { scanner, _, statuses, _ ->
        scanner.pushState(ScannerState.Scanning(timeInSeconds = 3, gamesFound = 4, tracksFound = 50, tracksFailed = 6))

        assertEquals(LibraryScanStatus.Scanning(1L, 3, counts(4, 50, 6)), statuses.last())
    }

    @Test
    fun `a finished scan has its time and counts`() = adapterTest { scanner, _, statuses, _ ->
        scanner.pushState(ScannerState.Scanning())
        scanner.pushState(ScannerState.Complete(timeInSeconds = 9, gamesFound = 7, tracksFound = 80, tracksFailed = 1))

        assertEquals(LibraryScanStatus.Complete(1L, 9, counts(7, 80, 1)), statuses.last())
    }

    @Test
    fun `a scan that fails at a file keeps the time and counts it got to`() = adapterTest { scanner, _, statuses, _ ->
        scanner.pushState(ScannerState.Scanning(timeInSeconds = 3, gamesFound = 4, tracksFound = 50, tracksFailed = 6))
        scanner.pushState(ScannerState.Failed("bad.spc"))

        val failure = LibraryScanFailure.AtPath("bad.spc")
        assertEquals(LibraryScanStatus.Failed(1L, failure, 3, counts(4, 50, 6)), statuses.last())
    }

    @Test
    fun `a wrong configuration is explained, without a file`() = adapterTest { scanner, _, statuses, _ ->
        scanner.pushState(ScannerState.Scanning())
        scanner.pushState(ScannerState.Failed("Overlapping library locations", ScanFailureKind.CONFIGURATION))

        val failure = LibraryScanFailure.Explained(
            label = ChipboxStringId.RESCAN_STATUS_LABEL_CONFIGURATION,
            message = ChipboxStringId.RESCAN_STATUS_CONFIGURATION_ERROR,
        )
        assertEquals(LibraryScanStatus.Failed(1L, failure, 0, counts(0, 0, 0)), statuses.last())
    }

    @Test
    fun `a scan that fails at once does not show the last one's counts`() = adapterTest { scanner, _, statuses, _ ->
        scanner.pushState(ScannerState.Scanning(timeInSeconds = 3, gamesFound = 4, tracksFound = 50, tracksFailed = 6))
        scanner.pushState(ScannerState.Complete(timeInSeconds = 3, gamesFound = 4, tracksFound = 50, tracksFailed = 6))
        scanner.startScan()
        scanner.pushState(ScannerState.Failed("bad.spc"))

        val failure = LibraryScanFailure.AtPath("bad.spc")
        assertEquals(LibraryScanStatus.Failed(2L, failure, 0, counts(0, 0, 0)), statuses.last())
    }

    @Test
    fun `events keep their order and only tell of folders, files and games`() = adapterTest { scanner, _, _, events ->
        scanner.pushState(ScannerState.Scanning())
        scanner.pushEvent(ScannerEvent.FolderScanned("Pilotwings"))
        scanner.pushEvent(ScannerEvent.FileScanned("01.spc"))
        scanner.pushEvent(ScannerEvent.GameFoundEvent(5L, "Pilotwings", trackCount = 12, imageUrl = "a.png"))
        scanner.pushEvent(ScannerEvent.GameUpdated(6L, "F-Zero", trackCount = 15, imageUrl = null))
        scanner.pushEvent(ScannerEvent.GameRemoved("Actraiser"))
        scanner.pushEvent(ScannerEvent.Unknown)

        assertEquals(
            listOf(
                LibraryScanEvent.FolderStarted(1L, "Pilotwings"),
                LibraryScanEvent.FileStarted(1L, "01.spc"),
                changed(LibraryScanChange(LibraryScanChangeKind.ADDED, "Pilotwings", 5L, 12, "a.png")),
                changed(LibraryScanChange(LibraryScanChangeKind.UPDATED, "F-Zero", 6L, 15)),
                changed(LibraryScanChange(LibraryScanChangeKind.REMOVED, "Actraiser")),
            ),
            events,
        )
    }

    /** Without them, a Home screen opened late would say that the scan found nothing new. */
    @Test
    fun `a late collector hears every change of the latest scan once`() = adapterTest { scanner, library, _, _ ->
        scanner.pushState(ScannerState.Scanning())
        scanner.pushEvent(ScannerEvent.GameRemoved("Actraiser"))
        scanner.pushState(ScannerState.Complete(timeInSeconds = 1, gamesFound = 0, tracksFound = 0, tracksFailed = 0))
        scanner.pushState(ScannerState.Scanning())
        scanner.pushEvent(ScannerEvent.GameRemoved("F-Zero"))
        scanner.pushEvent(ScannerEvent.GameRemoved("Pilotwings"))

        val late = mutableListOf<LibraryScanEvent>()
        backgroundScope.launch { library.events.toList(late) }
        scanner.pushEvent(ScannerEvent.GameRemoved("SimCity"))

        assertEquals<List<LibraryScanEvent>>(
            listOf("F-Zero", "Pilotwings", "SimCity").map {
                LibraryScanEvent.Changed(2L, LibraryScanChange(LibraryScanChangeKind.REMOVED, it))
            },
            late,
        )
    }

    @Test
    fun `starting and clearing reach the scanner`() = adapterTest { scanner, library, statuses, _ ->
        library.startScan()
        assertEquals(1, scanner.startCount)

        scanner.pushState(ScannerState.Complete(timeInSeconds = 1, gamesFound = 1, tracksFound = 1, tracksFailed = 0))
        library.clearScan()
        assertEquals(LibraryScanStatus.Idle, statuses.last())
    }

    private fun changed(change: LibraryScanChange) = LibraryScanEvent.Changed(1L, change)

    private fun counts(games: Int, tracks: Int, failed: Int) = listOf(
        LibraryScanCount(ChipboxStringId.RESCAN_STATUS_LABEL_GAMES, games),
        LibraryScanCount(ChipboxStringId.RESCAN_STATUS_LABEL_TRACKS, tracks),
        LibraryScanCount(ChipboxStringId.RESCAN_STATUS_LABEL_FAILED, failed),
    )

    private fun adapterTest(
        block: suspend TestScope.(
            CountingScanner,
            LibraryScanner,
            List<LibraryScanStatus>,
            List<LibraryScanEvent>,
        ) -> Unit,
    ) = runTest(UnconfinedTestDispatcher()) {
        val scanner = CountingScanner(UnconfinedTestDispatcher(testScheduler))
        val library = scanner.asLibraryScanner()
        val statuses = mutableListOf<LibraryScanStatus>()
        val events = mutableListOf<LibraryScanEvent>()
        backgroundScope.launch { library.status.toList(statuses) }
        backgroundScope.launch { library.events.toList(events) }
        block(scanner, library, statuses, events)
    }
}
