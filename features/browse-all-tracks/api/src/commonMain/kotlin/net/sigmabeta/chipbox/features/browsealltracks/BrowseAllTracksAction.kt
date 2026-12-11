package net.sigmabeta.chipbox.features.browsealltracks

import net.sigmabeta.chipbox.appcomm.ChipboxAction

sealed class BrowseAllTracksAction : ChipboxAction() {
    /**
     * A track row was tapped. [trackId] is the row's own track, which playback starts on; [position]
     * is the row's offset from the window's start in the catalog, a fallback hint only: rows the
     * paging engine dropped as duplicates make it drift from the track's catalog position.
     */
    data class TrackClicked(val position: Int, val trackId: Long) : BrowseAllTracksAction()
    data object ShuffleAllClicked : BrowseAllTracksAction()
}
