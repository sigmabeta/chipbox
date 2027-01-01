package net.sigmabeta.chipbox.features.search.real

import net.sigmabeta.chipbox.models.SearchHistory
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.components.SearchHistoryListModel
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.Test
import kotlin.test.assertEquals

class SearchStateTest {

    @Test
    fun `recent searches name their remove button`() {
        val state = SearchState(
            history = LCE.Content(listOf(SearchHistory(id = 1L, query = "chrono"))),
        )

        val rows = state.toListItems(FakeStringProvider.ids()).filterIsInstance<SearchHistoryListModel>()

        assertEquals(
            listOf(ChipboxStringId.ACCY_CDESC_REMOVE_RECENT_SEARCH.toString()),
            rows.map { it.removeDescription },
        )
    }
}
