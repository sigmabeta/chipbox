package net.sigmabeta.chipbox.features.search.real

import net.sigmabeta.chipbox.models.SearchHistory
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.components.SearchHistoryListModel
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.Test
import kotlin.test.assertEquals

class SearchStateTest {

    @Test
    fun `recent searches name each search in their remove button`() {
        val state = SearchState(
            history = LCE.Content(
                listOf(
                    SearchHistory(id = 1L, query = "chrono"),
                    SearchHistory(id = 2L, query = "final fantasy"),
                ),
            ),
        )

        val rows = state.toListItems(FakeStringProvider.prefixed()).filterIsInstance<SearchHistoryListModel>()

        assertEquals(
            listOf(
                "ACCY_CDESC_REMOVE_RECENT_SEARCH:chrono",
                "ACCY_CDESC_REMOVE_RECENT_SEARCH:final fantasy",
            ),
            rows.map { it.removeDescription },
        )
    }
}
