package net.sigmabeta.chipbox.features.nowplaying.real

import net.sigmabeta.chipbox.appcomm.ChipboxAction

sealed class NowPlayingAction : ChipboxAction() {
    data object PlayPauseClicked : NowPlayingAction()
    data object SkipForwardClicked : NowPlayingAction()
    data object SkipBackClicked : NowPlayingAction()

    /** Toggle shuffle. Now fired only from the CONTROLS context menu row, not a transport button. */
    data object ShuffleClicked : NowPlayingAction()

    /** Cycle the repeat mode. Now fired only from the CONTROLS context menu row. */
    data object RepeatClicked : NowPlayingAction()

    /** CONTROLS menu row — add the current track to the user's favorites. */
    data object AddToFavoritesClicked : NowPlayingAction()

    /** CONTROLS menu row — add the current track to a playlist (opens the playlist picker). */
    data object AddToPlaylistClicked : NowPlayingAction()

    /** Setlist pane row — add every track in the current setlist to a playlist. */
    data object AddSetlistToPlaylistClicked : NowPlayingAction()

    /** Tap on the Now Playing content — brings the shell chrome back in the immersive layout. */
    data object ContentTapped : NowPlayingAction()
    data class SeekRequested(val positionMs: Long) : NowPlayingAction()
    data class DismissErrorClicked(val id: Long) : NowPlayingAction()

    /** Tap on the track-info block — opens the LINKS context menu. */
    data object TrackInfoClicked : NowPlayingAction()

    /** Transport "menu" button (where repeat used to live) — opens the CONTROLS context menu. */
    data object MenuClicked : NowPlayingAction()

    /** Transport "setlist" button — toggles the inline SETLIST mode (the reorderable queue). */
    data object SetlistClicked : NowPlayingAction()

    /** A row in the inline setlist was tapped — jump playback to that queue slot. Carries the
     *  slot id (not a track id) so a duplicated track resolves to the exact slot tapped. */
    data class SetlistTrackClicked(val slotId: Long) : NowPlayingAction()

    /** A setlist row was swiped away — remove that queue slot. Carries the slot id, not a track id. */
    data class SetlistTrackRemoved(val slotId: Long) : NowPlayingAction()

    /** The context menu's back row — return to the NONE state (track info). */
    data object ContextMenuBackClicked : NowPlayingAction()

    /** LINKS game row — navigate to the playing track's game detail screen. */
    data object ContextMenuGameClicked : NowPlayingAction()

    /** LINKS platform row — navigate to the games-for-platform screen for the track's platform. */
    data object ContextMenuPlatformClicked : NowPlayingAction()

    /**
     * LINKS artist row — navigate to artist detail when the track has a single artist, or expand
     * into the ARTISTS state to pick one when it has several. The VM decides which.
     */
    data object ContextMenuArtistsClicked : NowPlayingAction()

    /** ARTISTS row — navigate to the detail screen for one specific artist. */
    data class ContextMenuArtistClicked(val artistId: Long) : NowPlayingAction()

    /**
     * LINKS metadata row whose text was too long to read inline — open the TAG view showing that
     * tag's full value. Only dispatched by rows the UI deems expandable; short rows are inert.
     */
    data class ContextMenuTagClicked(val kind: NowPlayingTagKind) : NowPlayingAction()
}
