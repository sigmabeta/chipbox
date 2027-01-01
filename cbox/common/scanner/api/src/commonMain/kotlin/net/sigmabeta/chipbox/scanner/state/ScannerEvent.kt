package net.sigmabeta.chipbox.scanner.state

sealed class ScannerEvent {
    object Unknown : ScannerEvent()

    /** The scanner has started walking a folder. A pure progress heartbeat — like [FileScanned] it
     *  is never added to the "Changes" list; it gives the UI the coarser "now in folder X" context
     *  above the per-file motion, and fires once per folder (including unchanged ones that get
     *  skipped). [name] is the folder's display name. */
    class FolderScanned(
        val name: String
    ) : ScannerEvent()

    /** A single file is being read right now. A pure progress heartbeat — it fires far more often
     *  than the Game* change events (once per file) so the UI can show live motion, and is never
     *  added to the "Changes" list. [name] is the file's display name. */
    class FileScanned(
        val name: String
    ) : ScannerEvent()

    /** A new game was added to the library this scan. [id] is its repository id; [imageUrl] is its
     *  cover-art source, or null when the game has no artwork. */
    class GameFoundEvent(
        val id: Long,
        val name: String,
        val trackCount: Int,
        val imageUrl: String?
    ) : ScannerEvent()

    /** An existing game was re-scanned and something meaningfully changed (tracks/metadata). */
    class GameUpdated(
        val id: Long,
        val name: String,
        val trackCount: Int,
        val imageUrl: String?
    ) : ScannerEvent()

    /** A game's folder is gone, so the game was pruned from the library this scan. */
    class GameRemoved(
        val name: String
    ) : ScannerEvent()
}

/** Whether the event is about a game that the scan added, updated or removed, rather than how far it has got. */
internal fun ScannerEvent.isChange(): Boolean = when (this) {
    is ScannerEvent.GameFoundEvent, is ScannerEvent.GameUpdated, is ScannerEvent.GameRemoved -> true
    ScannerEvent.Unknown, is ScannerEvent.FolderScanned, is ScannerEvent.FileScanned -> false
}
