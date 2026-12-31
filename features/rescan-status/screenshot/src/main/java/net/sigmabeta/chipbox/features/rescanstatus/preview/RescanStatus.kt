package net.sigmabeta.chipbox.features.rescanstatus.preview

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import kotlinx.collections.immutable.persistentListOf
import net.sigmabeta.chipbox.features.rescanstatus.chipboxScanPresentation
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.ui.previews.ListScreenPreview
import net.sigmabeta.chipbox.ui.previews.previewWidthClass
import net.sigmabeta.sage.library.scan.LibraryScanChange
import net.sigmabeta.sage.library.scan.LibraryScanChangeKind
import net.sigmabeta.sage.library.scan.LibraryScanCount
import net.sigmabeta.sage.library.scan.LibraryScanPhase
import net.sigmabeta.sage.library.scan.LibraryScanProgress
import net.sigmabeta.sage.library.screens.ScanStatusState
import net.sigmabeta.sage.list.WidthClass
import net.sigmabeta.sage.testing.screenshot.DevicePreviews

@DevicePreviews
@Composable
internal fun RescanStatus(
    darkTheme: Boolean = isSystemInDarkTheme(),
    syntheticWidthClass: WidthClass = previewWidthClass(),
) {
    ListScreenPreview(
        screenState = scanningState(),
        syntheticWidthClass = syntheticWidthClass,
        darkTheme = darkTheme,
    )
}

@DevicePreviews
@Composable
internal fun RescanStatusIdle(
    darkTheme: Boolean = isSystemInDarkTheme(),
    syntheticWidthClass: WidthClass = previewWidthClass(),
) {
    ListScreenPreview(
        screenState = ScanStatusState(presentation = chipboxScanPresentation),
        syntheticWidthClass = syntheticWidthClass,
        darkTheme = darkTheme,
    )
}

private fun scanningState() = ScanStatusState(
    progress = LibraryScanProgress(
        phase = LibraryScanPhase.SCANNING,
        elapsedSeconds = 7,
        counts = listOf(
            LibraryScanCount(ChipboxStringId.RESCAN_STATUS_LABEL_GAMES, 3),
            LibraryScanCount(ChipboxStringId.RESCAN_STATUS_LABEL_TRACKS, 42),
            LibraryScanCount(ChipboxStringId.RESCAN_STATUS_LABEL_FAILED, 1),
        ),
        currentFile = "02 - title.nsf",
        // Chronological (oldest first); the screen reverses for display, so Mega Man 2 shows on top.
        changes = persistentListOf(
            LibraryScanChange(LibraryScanChangeKind.REMOVED, "Final Fantasy VI"),
            LibraryScanChange(LibraryScanChangeKind.UPDATED, "Chrono Trigger", entryId = 102L, itemCount = 21),
            LibraryScanChange(LibraryScanChangeKind.ADDED, "Mega Man 2", entryId = 101L, itemCount = 18),
        ),
    ),
    presentation = chipboxScanPresentation,
)
