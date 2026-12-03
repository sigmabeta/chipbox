package net.sigmabeta.chipbox.features.browsebygame

import net.sigmabeta.chipbox.models.Game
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

data class BrowseByGameState(
    /** The loaded part of the title-ordered catalog; a `PagedWindowController` produces each value. */
    val window: PagedWindow<Game> = PagedWindow(),
) : ListState() {
    /** The window's games, or the state of the first page while there are none. */
    val games: LCE<List<Game>> get() = window.content

    override val columnType: ColumnType = ColumnType.Regular(SQUARE_SIZE_DP)

    override val paginationType: PaginationType.Paginating = PaginationType.Standard()

    override fun title(stringProvider: StringProvider) = TitleBarModel(
        title = stringProvider.getString(ChipboxStringId.LIBRARY_BROWSE_BY_GAME),
    )

    override fun toListItems(stringProvider: StringProvider): List<ListModel> =
        games.withStandardErrorAndLoading(
            loadingType = LoadingType.COVER,
            loadingWithHeader = false,
        ) { content(data, stringProvider) }

    // The window renders the rows plus an inline header/footer spinner while a page above or below
    // is in flight.
    private fun content(games: List<Game>, stringProvider: StringProvider) = if (games.isEmpty()) {
        listOf(
            EmptyStateListModel(
                icon = Icon.Album,
                explanation = stringProvider.getString(ChipboxStringId.LIBRARY_BROWSE_BY_GAME_EMPTY),
            )
        )
    } else {
        window.toListItems(paginationType, PAGING_OP) { _, game ->
            GridImageListModel(
                dataId = game.id,
                name = game.title,
                sourceInfo = SourceInfo(game.photoUrl),
                imagePlaceholder = Icon.Album,
                clickAction = BrowseByGameAction.GameClicked(game.id),
                aspectRatio = GAME_COVER_ASPECT_RATIO,
            )
        }
    }

    private companion object {
        const val SQUARE_SIZE_DP = 160

        // Names the paging loaders `browse_by_game.load_previous` and `browse_by_game.load_more`.
        const val PAGING_OP = "browse_by_game"

        // 3:4 — IGDB serves covers at 528×704. Kept literal here because the feature
        // layer doesn't depend on the cbox UI module where CoverArtConstants lives.
        const val GAME_COVER_ASPECT_RATIO = 0.75f
    }
}
