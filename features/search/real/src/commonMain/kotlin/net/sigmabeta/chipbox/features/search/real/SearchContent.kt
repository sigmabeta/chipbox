package net.sigmabeta.chipbox.features.search.real

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.collections.immutable.ImmutableList
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.strings.api.text
import net.sigmabeta.sage.appcomm.ActionSink
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.ui.search.SearchScreen

/**
 * Chipbox's search screen: SAGE's [SearchScreen] (results grid, search field, status-bar scrim)
 * fed with Chipbox's strings and wired to [SearchAction]s.
 */
@Composable
fun SearchContent(
    listItems: ImmutableList<ListModel>,
    query: String,
    showDebug: Boolean,
    actionSink: ActionSink,
    modifier: Modifier = Modifier,
) {
    SearchScreen(
        listItems = listItems,
        query = query,
        hint = ChipboxStringId.SEARCH_HINT.text(),
        clearContentDescription = ChipboxStringId.ACCY_CDESC_SEARCH_CLEAR.text(),
        backContentDescription = ChipboxStringId.ACCY_CDESC_TOPBAR_BACK.text(),
        onQueryChange = { actionSink.sendAction(SearchAction.QueryChanged(it)) },
        onClear = { actionSink.sendAction(SearchAction.QueryChanged("")) },
        onBack = { actionSink.sendAction(SearchAction.BackClicked) },
        actionSink = actionSink,
        showDebug = showDebug,
        modifier = modifier,
    )
}
