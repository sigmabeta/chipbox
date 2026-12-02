package net.sigmabeta.chipbox.features.browsealltracks

import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.components.CtaListModel
import net.sigmabeta.sage.components.EmptyStateListModel
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.LoadingType
import net.sigmabeta.sage.components.NameCaptionValueListModel
import net.sigmabeta.sage.components.TitleBarModel
import net.sigmabeta.sage.list.ColumnType
import net.sigmabeta.sage.list.ListState
import net.sigmabeta.sage.list.PagedWindow
import net.sigmabeta.sage.list.PaginationType
import net.sigmabeta.sage.list.toListItems
import net.sigmabeta.sage.time.ClockHours
import net.sigmabeta.sage.time.formatClock
import net.sigmabeta.sage.ui.Icon
import net.sigmabeta.sage.ui.StringProvider
import kotlin.time.Duration.Companion.milliseconds

data class BrowseAllTracksState(
    /** The loaded part of the title-ordered catalog; a `PagedWindowController` produces each value. */
    val window: PagedWindow<Track> = PagedWindow(),
    val playingTrackId: Long? = null,
) : ListState() {
    /** The window's tracks, or the state of the first page while there are none. */
    val tracks: LCE<List<Track>> get() = window.content

    override val columnType: ColumnType = ColumnType.One

    override val paginationType: PaginationType.Paginating = PaginationType.Standard()

    override fun title(stringProvider: StringProvider) = TitleBarModel(
        title = stringProvider.getString(ChipboxStringId.LIBRARY_BROWSE_ALL_TRACKS),
    )

    override fun toListItems(stringProvider: StringProvider): List<ListModel> {
        // The shuffle-all CTA isn't gated on the track data finishing loading — show it up
        // front (during loading too) so the user can act immediately. It's hidden only when
        // there's nothing to shuffle: a loaded-but-empty library or a load error.
        val showCta = when (val lce = tracks) {
            is LCE.Content -> lce.data.isNotEmpty()
            is LCE.Loading -> true
            LCE.Uninitialized -> true
            is LCE.Error -> false
        }
        val cta = if (showCta) listOf(shuffleAllCta(stringProvider)) else emptyList()
        val content = tracks.withStandardErrorAndLoading(
            loadingType = LoadingType.TEXT_CAPTION,
            loadingItemCount = LOADING_COUNT,
            loadingWithHeader = false,
        ) { content(data, stringProvider) }
        return cta + content
    }

    private fun shuffleAllCta(stringProvider: StringProvider) = CtaListModel(
        icon = Icon.Shuffle,
        name = stringProvider.getString(ChipboxStringId.LIBRARY_BROWSE_ALL_TRACKS_CTA_SHUFFLE_ALL),
        clickAction = BrowseAllTracksAction.ShuffleAllClicked,
    )

    private fun content(tracks: List<Track>, stringProvider: StringProvider): List<ListModel> = if (tracks.isEmpty()) {
            listOf(
                EmptyStateListModel(
                    icon = Icon.MusicNote,
                    explanation = stringProvider.getString(ChipboxStringId.LIBRARY_BROWSE_ALL_TRACKS_EMPTY),
                )
            )
        } else {
            // The rows plus an inline header/footer spinner while a page above or below is in flight.
            window.toListItems(paginationType, PAGING_OP, ::trackRow)
        }

    private fun trackRow(index: Int, track: Track): ListModel = NameCaptionValueListModel(
        dataId = track.id,
        name = track.title,
        caption = track.game?.title.orEmpty(),
        value = formatClock(track.trackLengthMs.milliseconds, ClockHours.Never),
        // The track id picks the track to start; the catalog offset is only a hint (see TrackClicked).
        clickAction = BrowseAllTracksAction.TrackClicked(position = window.start + index, trackId = track.id),
        active = track.id == playingTrackId,
    )

    private companion object {
        const val LOADING_COUNT = 12

        // Names the paging loaders `browse_all_tracks.load_previous` and `browse_all_tracks.load_more`.
        const val PAGING_OP = "browse_all_tracks"
    }
}
