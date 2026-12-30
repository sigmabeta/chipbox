package net.sigmabeta.chipbox.features.home

import kotlinx.collections.immutable.persistentListOf
import net.sigmabeta.sage.home.HomeModuleSection
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.components.ErrorStateListModel
import net.sigmabeta.sage.home.HomeSectionState
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.Test
import kotlin.test.assertEquals

class HomeSectionRenderingTest {

    @Test
    fun `an errored module renders its own inline row named for the module`() {
        val state = HomeState(
            sections = persistentListOf(
                HomeSectionState(
                    id = "broken",
                    priority = 0,
                    lce = LCE.Error("legacy.op", IllegalStateException("boom")),
                ),
            ),
            hasTracks = true,
        )

        val row = state.toListItems(FakeStringProvider.ids()).single() as ErrorStateListModel
        assertEquals("home.broken.load", row.failedOperationName)
    }

    @Test
    fun `a module that resolves to no items renders no header or scroller`() {
        val state = HomeState(
            sections = persistentListOf(
                HomeSectionState(
                    id = "empty",
                    priority = 0,
                    lce = LCE.Content(HomeModuleSection(title = "Empty", items = persistentListOf())),
                ),
            ),
            hasTracks = true,
        )

        assertEquals(emptyList(), state.toListItems(FakeStringProvider.ids()))
    }
}
