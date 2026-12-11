package net.sigmabeta.chipbox.common.ui.list.api

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.TitleBarModel
import net.sigmabeta.sage.list.ListState
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.ui.StringProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins how [ChipboxListViewModel] passes the host's foreground actions to a screen.
 *
 * A screen is told it is in the foreground from two places: the host's lifecycle effect, and SAGE's
 * `ListScreen`/`GridScreen`, which send `Resume` again for every new title. Before the base moved
 * onto SAGE's `ListViewModel`, both reached `handleAction`, so a screen's resume side effect (a
 * reload, a chrome request) ran twice per foreground entry.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ChipboxListViewModelTest {

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a second Resume in the same foreground entry does not reach the screen`() {
        val vm = RecordingViewModel()

        vm.sendAction(SageAction.Resume) // the host's lifecycle effect
        vm.sendAction(SageAction.Resume) // ListScreen, on the first title

        assertEquals(listOf<SageAction>(SageAction.Resume), vm.handled)
    }

    @Test
    fun `each foreground entry reaches the screen once`() {
        val vm = RecordingViewModel()

        vm.sendAction(SageAction.Resume)
        vm.sendAction(SageAction.Resume)
        vm.sendAction(SageAction.Pause)
        vm.sendAction(SageAction.Resume)
        vm.sendAction(SageAction.Resume)

        assertEquals(
            listOf<SageAction>(SageAction.Resume, SageAction.Pause, SageAction.Resume),
            vm.handled,
        )
    }

    @Test
    fun `other actions reach the screen every time`() {
        val vm = RecordingViewModel()

        vm.sendAction(SageAction.DeviceBack)
        vm.sendAction(SageAction.DeviceBack)

        assertEquals(listOf<SageAction>(SageAction.DeviceBack, SageAction.DeviceBack), vm.handled)
    }

    private class EmptyState : ListState() {
        override fun title(stringProvider: StringProvider) = TitleBarModel("Test")

        override fun toListItems(stringProvider: StringProvider): List<ListModel> = emptyList()
    }

    private class RecordingViewModel : ChipboxListViewModel<EmptyState>(EmptyState(), FakeStringProvider.ids(), BluntHatchet()) {
        val handled = mutableListOf<SageAction>()

        override fun handleAction(action: SageAction) {
            handled += action
        }
    }
}
