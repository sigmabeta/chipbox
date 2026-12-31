package net.sigmabeta.chipbox.features.managelibrary

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import net.sigmabeta.chipbox.contentsource.fake.FakeLibrarySource
import net.sigmabeta.chipbox.telemetry.ChipboxAction
import net.sigmabeta.sage.components.EmptyStateListModel
import net.sigmabeta.sage.library.LibraryLocationInfo
import net.sigmabeta.sage.library.screens.ManageLibraryAction
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.testing.FakeTelemetry
import net.sigmabeta.sage.testing.FakeTelemetry.Call
import net.sigmabeta.sage.testing.setUpMainDispatcher
import net.sigmabeta.sage.testing.tearDownMainDispatcher
import net.sigmabeta.sage.ui.Icon
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What Chipbox adds to SAGE's Manage Library screen, whose own behaviour is tested there. */
@OptIn(ExperimentalCoroutinesApi::class)
class ManageLibraryViewModelTest {
    private val telemetry = FakeTelemetry()

    @BeforeTest
    fun setUp() {
        setUpMainDispatcher(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        tearDownMainDispatcher()
    }

    @Test
    fun `removing a folder reports folder_removed once`() {
        val source = FakeLibrarySource(initial = listOf(LibraryLocationInfo("/music/PSX", "PSX")))

        newViewModel(source).sendAction(ManageLibraryAction.FolderClicked("/music/PSX"))

        assertEquals(listOf("/music/PSX"), source.removedLocations)
        assertEquals(listOf<Call>(Call.Action(ChipboxAction.FOLDER_REMOVED, null)), telemetry.calls)
    }

    @Test
    fun `asking for the folder picker reports nothing`() {
        newViewModel(FakeLibrarySource()).sendAction(ManageLibraryAction.AddFolderClicked)

        assertEquals(emptyList(), telemetry.calls)
    }

    @Test
    fun `a library without folders shows a note`() {
        val rows = newViewModel(FakeLibrarySource()).state.value.toListItems(FakeStringProvider.ids())

        assertEquals(Icon.MusicNote, rows.filterIsInstance<EmptyStateListModel>().single().icon)
    }

    private fun newViewModel(source: FakeLibrarySource) =
        ManageLibraryViewModel(source, telemetry, FakeStringProvider.ids())
}
