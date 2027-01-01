package net.sigmabeta.chipbox.features.library

import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.components.IconNameValueListModel
import net.sigmabeta.sage.components.RowGlyph
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.TitleBarModel
import net.sigmabeta.sage.list.ColumnType
import net.sigmabeta.sage.list.ListState
import net.sigmabeta.sage.ui.Icon
import net.sigmabeta.sage.ui.StringProvider

data object LibraryState : ListState() {
    override val columnType: ColumnType = ColumnType.One

    override fun title(stringProvider: StringProvider) = TitleBarModel(
        title = stringProvider.getString(ChipboxStringId.APPUI_TAB_LIBRARY),
        shouldShowBack = false,
    )

    override fun toListItems(stringProvider: StringProvider): List<ListModel> = listOf(
        menuItem(
            stringProvider,
            ChipboxStringId.LIBRARY_FAVORITES,
            Icon.FavoriteFilled,
            LibraryAction.FavoritesClicked,
        ),
        menuItem(
            stringProvider,
            ChipboxStringId.LIBRARY_PLAYLISTS,
            Icon.QueueMusic,
            LibraryAction.PlaylistsClicked,
        ),
        menuItem(
            stringProvider,
            ChipboxStringId.LIBRARY_BROWSE_BY_GAME,
            Icon.Album,
            LibraryAction.BrowseByGameClicked,
        ),
        menuItem(
            stringProvider,
            ChipboxStringId.LIBRARY_BROWSE_BY_ARTIST,
            Icon.Person,
            LibraryAction.BrowseByArtistClicked,
        ),
        menuItem(
            stringProvider,
            ChipboxStringId.LIBRARY_BROWSE_BY_PLATFORM,
            Icon.Tag,
            LibraryAction.BrowseByPlatformClicked,
        ),
        menuItem(
            stringProvider,
            ChipboxStringId.LIBRARY_BROWSE_ALL_TRACKS,
            Icon.MusicNote,
            LibraryAction.BrowseAllTracksClicked,
        ),
    )

    private fun menuItem(
        stringProvider: StringProvider,
        labelId: ChipboxStringId,
        icon: Icon,
        action: LibraryAction,
    ) = IconNameValueListModel(
        dataId = labelId.hashCode().toLong(),
        name = stringProvider.getString(labelId),
        leading = RowGlyph.Registry(icon),
        clickAction = action,
    )
}
