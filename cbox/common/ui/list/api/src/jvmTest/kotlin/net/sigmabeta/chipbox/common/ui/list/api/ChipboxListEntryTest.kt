package net.sigmabeta.chipbox.common.ui.list.api

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalTitleBarController
import net.sigmabeta.chipbox.common.ui.chrome.api.TitleBarController
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.TitleBarModel
import net.sigmabeta.sage.list.ColumnType
import net.sigmabeta.sage.list.ListState
import net.sigmabeta.sage.list.ListViewModel
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.ui.StringProvider
import kotlin.test.Test
import kotlin.test.assertEquals

/** Pins how [ChipboxListEntry] lays out a screen whose column type does not fit the width. */
@OptIn(ExperimentalTestApi::class)
class ChipboxListEntryTest {

    @Test
    fun `a column wider than the screen renders its rows as a list instead of crashing`() = runComposeUiTest {
        // A 1000 dp column fits zero times into any width class (the widest averages 920 dp).
        val viewModel = RowsViewModel(ColumnType.Regular(widthInDp = 1000), rowCount = 3)

        setContent {
            CompositionLocalProvider(LocalTitleBarController provides TitleBarController()) {
                Box(Modifier.width(400.dp).height(800.dp)) {
                    ChipboxListEntry(viewModel, onEvent = {})
                }
            }
        }

        // Unknown ListModels render as blank cells tagged with their class name.
        assertEquals(3, onAllNodesWithTag("Row").fetchSemanticsNodes().size)
    }

    @Test
    fun `a plain SAGE list view model renders through the entry`() = runComposeUiTest {
        val viewModel = PlainRowsViewModel(RowsState(ColumnType.One, rowCount = 2))

        setContent {
            CompositionLocalProvider(LocalTitleBarController provides TitleBarController()) {
                Box(Modifier.width(400.dp).height(800.dp)) {
                    ChipboxListEntry(viewModel, onEvent = {})
                }
            }
        }

        assertEquals(2, onAllNodesWithTag("Row").fetchSemanticsNodes().size)
    }

    private class Row(override val dataId: Long) : ListModel() {
        override val columns = 1
    }

    private class RowsState(override val columnType: ColumnType, private val rowCount: Int) : ListState() {
        override fun title(stringProvider: StringProvider) = TitleBarModel("Rows")

        override fun toListItems(stringProvider: StringProvider): List<ListModel> =
            (1L..rowCount).map(::Row)
    }

    private class RowsViewModel(
        columnType: ColumnType,
        rowCount: Int,
    ) : ChipboxListViewModel<RowsState>(RowsState(columnType, rowCount), FakeStringProvider.ids(), BluntHatchet()) {
        override fun handleAction(action: SageAction) = Unit
    }

    /** A list view model straight from SAGE's base: no Chipbox base class, no logging. */
    private class PlainRowsViewModel(private val opening: RowsState) : ListViewModel<RowsState>() {
        override val stringProvider: StringProvider = FakeStringProvider.ids()

        override fun initialState(): RowsState = opening

        override fun handleAction(action: SageAction) = Unit
    }
}
