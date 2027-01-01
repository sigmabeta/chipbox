package net.sigmabeta.chipbox.scanner

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.merge
import net.sigmabeta.chipbox.scanner.state.ScanFailureKind
import net.sigmabeta.chipbox.scanner.state.ScannerEvent
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.scanner.state.isChange
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.library.scan.LibraryScanChange
import net.sigmabeta.sage.library.scan.LibraryScanChangeKind
import net.sigmabeta.sage.library.scan.LibraryScanCount
import net.sigmabeta.sage.library.scan.LibraryScanEvent
import net.sigmabeta.sage.library.scan.LibraryScanFailure
import net.sigmabeta.sage.library.scan.LibraryScanStatus
import net.sigmabeta.sage.library.scan.LibraryScanner

/** This scanner as SAGE's library screens see it: games are the entries, and games and tracks are what it counts. */
fun Scanner.asLibraryScanner(): LibraryScanner = ScannerAsLibraryScanner(this)

private class ScannerAsLibraryScanner(private val scanner: Scanner) : LibraryScanner {
    override val status: Flow<LibraryScanStatus> = flow {
        // A failure says nothing of how far the scan got, so the last totals of the same scan go with it.
        var reached = InScan(scanId = 0L, value = ScannerState.Scanning())
        scanner.statesByScan().collect { (scanId, state) ->
            if (reached.scanId != scanId) reached = InScan(scanId, ScannerState.Scanning())
            if (state is ScannerState.Scanning) reached = InScan(scanId, state)
            emit(state.toStatus(reached))
        }
    }

    // A screen opened late must hear of every change so far, which only changesByScan() remembers.
    override val events: Flow<LibraryScanEvent> = merge(
        scanner.eachChange(),
        scanner.eventsByScan().filterNot { it.value.isChange() },
    ).mapNotNull { (scanId, event) -> event.toLibraryScanEvent(scanId) }

    override fun startScan() = scanner.startScan()

    override fun clearScan() = scanner.clearScan()
}

/** The latest scan's changes one by one: first those so far, then each new one. */
private fun Scanner.eachChange(): Flow<InScan<ScannerEvent>> = flow {
    var told = InScan(scanId = 0L, value = 0)
    changesByScan().collect { (scanId, changes) ->
        val alreadyTold = if (told.scanId == scanId) told.value else 0
        for (index in alreadyTold until changes.size) emit(InScan(scanId, changes[index]))
        told = InScan(scanId, changes.size)
    }
}

private fun ScannerState.toStatus(reached: InScan<ScannerState.Scanning>): LibraryScanStatus = when (this) {
    ScannerState.Unknown, ScannerState.Idle -> LibraryScanStatus.Idle

    is ScannerState.Scanning ->
        LibraryScanStatus.Scanning(reached.scanId, timeInSeconds, counts(gamesFound, tracksFound, tracksFailed))

    is ScannerState.Complete ->
        LibraryScanStatus.Complete(reached.scanId, timeInSeconds, counts(gamesFound, tracksFound, tracksFailed))

    is ScannerState.Failed -> LibraryScanStatus.Failed(
        scanId = reached.scanId,
        failure = toFailure(),
        elapsedSeconds = reached.value.timeInSeconds,
        counts = with(reached.value) { counts(gamesFound, tracksFound, tracksFailed) },
    )
}

private fun ScannerState.Failed.toFailure(): LibraryScanFailure = when (kind) {
    ScanFailureKind.FILE -> LibraryScanFailure.AtPath(path)

    // The path is a message for a log here, not a file.
    ScanFailureKind.CONFIGURATION -> LibraryScanFailure.Explained(
        label = ChipboxStringId.RESCAN_STATUS_LABEL_CONFIGURATION,
        message = ChipboxStringId.RESCAN_STATUS_CONFIGURATION_ERROR,
    )
}

private fun counts(games: Int, tracks: Int, failed: Int) = listOf(
    LibraryScanCount(ChipboxStringId.RESCAN_STATUS_LABEL_GAMES, games),
    LibraryScanCount(ChipboxStringId.RESCAN_STATUS_LABEL_TRACKS, tracks),
    LibraryScanCount(ChipboxStringId.RESCAN_STATUS_LABEL_FAILED, failed),
)

private fun ScannerEvent.toLibraryScanEvent(scanId: Long): LibraryScanEvent? = when (this) {
    ScannerEvent.Unknown -> null

    is ScannerEvent.FolderScanned -> LibraryScanEvent.FolderStarted(scanId, name)

    is ScannerEvent.FileScanned -> LibraryScanEvent.FileStarted(scanId, name)

    is ScannerEvent.GameFoundEvent -> LibraryScanEvent.Changed(
        scanId,
        LibraryScanChange(LibraryScanChangeKind.ADDED, name, id, trackCount, imageUrl),
    )

    is ScannerEvent.GameUpdated -> LibraryScanEvent.Changed(
        scanId,
        LibraryScanChange(LibraryScanChangeKind.UPDATED, name, id, trackCount, imageUrl),
    )

    is ScannerEvent.GameRemoved ->
        LibraryScanEvent.Changed(scanId, LibraryScanChange(LibraryScanChangeKind.REMOVED, name))
}
