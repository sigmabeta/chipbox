package net.sigmabeta.chipbox.features.browsebyartist

import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.components.EmptyStateListModel
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.LoadingType
import net.sigmabeta.sage.components.GridImageListModel
import net.sigmabeta.sage.components.TitleBarModel
import net.sigmabeta.sage.images.SourceInfo
import net.sigmabeta.sage.list.ColumnType
import net.sigmabeta.sage.list.ListState
import net.sigmabeta.sage.list.PagedWindow
import net.sigmabeta.sage.list.PaginationType
import net.sigmabeta.sage.list.toListItems
import net.sigmabeta.sage.ui.Icon
import net.sigmabeta.sage.ui.StringProvider

data class BrowseByArtistState(
    /** The loaded part of the name-ordered catalog; a `PagedWindowController` produces each value. */
    val window: PagedWindow<Artist> = PagedWindow(),
) : ListState() {
    /** The window's artists, or the state of the first page while there are none. */
    val artists: LCE<List<Artist>> get() = window.content

    override val columnType: ColumnType = ColumnType.Regular(SQUARE_SIZE_DP)

    override val paginationType: PaginationType.Paginating = PaginationType.Standard()

    override fun title(stringProvider: StringProvider) = TitleBarModel(
        title = stringProvider.getString(ChipboxStringId.LIBRARY_BROWSE_BY_ARTIST),
    )

    override fun toListItems(stringProvider: StringProvider): List<ListModel> =
        artists.withStandardErrorAndLoading(
            loadingType = LoadingType.SQUARE,
            loadingWithHeader = false,
        ) { content(data, stringProvider) }

    // The window renders the rows plus an inline header/footer spinner while a page above or below
    // is in flight.
    private fun content(artists: List<Artist>, stringProvider: StringProvider) = if (artists.isEmpty()) {
        listOf(
            EmptyStateListModel(
                icon = Icon.Person,
                explanation = stringProvider.getString(ChipboxStringId.LIBRARY_BROWSE_BY_ARTIST_EMPTY),
            )
        )
    } else {
        window.toListItems(paginationType, PAGING_OP) { _, artist ->
            GridImageListModel(
                dataId = artist.id,
                name = artist.name,
                sourceInfo = SourceInfo(artist.photoUrl),
                imagePlaceholder = Icon.Person,
                clickAction = BrowseByArtistAction.ArtistClicked(artist.id),
            )
        }
    }

    private companion object {
        const val SQUARE_SIZE_DP = 160

        // Names the paging loaders `browse_by_artist.load_previous` and `browse_by_artist.load_more`.
        const val PAGING_OP = "browse_by_artist"
    }
}
