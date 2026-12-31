package net.sigmabeta.chipbox.features.rescanstatus

import net.sigmabeta.sage.library.scan.LibraryScanChange
import net.sigmabeta.sage.library.scan.LibraryScanChangeKind
import net.sigmabeta.sage.library.screens.LibraryScanPresentation
import net.sigmabeta.sage.library.screens.stringId
import net.sigmabeta.sage.ui.Icon
import net.sigmabeta.sage.ui.StringProvider

/** How a scan looks in Chipbox, on the scan status screen and on the Home card alike. */
val chipboxScanPresentation = LibraryScanPresentation(
    idleIcon = Icon.MusicNote,
    entryIcon = Icon.Album,
    captionOf = ::gameCaption,
)

/** "Added · 12 tracks". A removed game has no tracks left to count. */
private fun gameCaption(change: LibraryScanChange, stringProvider: StringProvider): String {
    val word = stringProvider.getString(change.kind.stringId())
    return if (change.kind == LibraryScanChangeKind.REMOVED) word else "$word · ${change.itemCount} tracks"
}
