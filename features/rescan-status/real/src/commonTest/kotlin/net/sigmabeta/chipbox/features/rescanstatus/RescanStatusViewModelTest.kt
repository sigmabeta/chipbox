package net.sigmabeta.chipbox.features.rescanstatus

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.scanner.state.ScanFailureKind
import net.sigmabeta.chipbox.scanner.state.ScannerEvent
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.components.EmptyStateListModel
import net.sigmabeta.sage.components.ImageNameCaptionListModel
import net.sigmabeta.sage.components.LabelValueListModel
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.library.screens.LibraryScreenEvent
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.testing.setUpMainDispatcher
import net.sigmabeta.sage.testing.tearDownMainDispatcher
import net.sigmabeta.sage.ui.Icon
import net.sigmabeta.sage.ui.SageLibraryStringId
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** What Chipbox adds to SAGE's scan status screen, whose own behaviour is tested there. */
@OptIn(ExperimentalCoroutinesApi::class)
class RescanStatusViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()

    @BeforeTest
    fun setUp() {
        setUpMainDispatcher(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        tearDownMainDispatcher()
    }

    @Test
    fun `without a scan the screen shows a note`() = rescanTest { vm, _ ->
        assertEquals(Icon.MusicNote, rows(vm).filterIsInstance<EmptyStateListModel>().single().icon)
    }

    @Test
    fun `a scan counts games, tracks and failed tracks`() = rescanTest { vm, scanner ->
        scanner.pushState(ScannerState.Scanning(timeInSeconds = 7, gamesFound = 3, tracksFound = 42, tracksFailed = 1))

        assertEquals(
            listOf(
                SageLibraryStringId.SCAN_STATUS_LABEL_ELAPSED.toString() to "7",
                ChipboxStringId.RESCAN_STATUS_LABEL_GAMES.toString() to "3",
                ChipboxStringId.RESCAN_STATUS_LABEL_TRACKS.toString() to "42",
                ChipboxStringId.RESCAN_STATUS_LABEL_FAILED.toString() to "1",
            ),
            labelsAndValues(vm),
        )
    }

    @Test
    fun `a wrong folder configuration is explained in Chipbox's words`() = rescanTest { vm, scanner ->
        scanner.pushState(ScannerState.Failed("Overlapping library locations", ScanFailureKind.CONFIGURATION))

        assertEquals(
            ChipboxStringId.RESCAN_STATUS_LABEL_CONFIGURATION.toString() to
                ChipboxStringId.RESCAN_STATUS_CONFIGURATION_ERROR.toString(),
            labelsAndValues(vm).last(),
        )
    }

    @Test
    fun `a changed game says how many tracks it has and a removed one does not`() = rescanTest { vm, scanner ->
        scanner.pushState(ScannerState.Scanning())
        scanner.pushEvent(ScannerEvent.GameFoundEvent(9L, "Chrono Trigger", trackCount = 60, imageUrl = "cover.png"))
        scanner.pushEvent(ScannerEvent.GameRemoved("Actraiser"))

        val rows = rows(vm).filterIsInstance<ImageNameCaptionListModel>()
        assertEquals(listOf("Actraiser", "Chrono Trigger"), rows.map { it.name })
        assertEquals(listOf("SCAN_CHANGE_REMOVED", "SCAN_CHANGE_ADDED · 60 tracks"), rows.map { it.caption })
        assertEquals(listOf(Icon.Album, Icon.Album), rows.map { it.imagePlaceholder })
        assertEquals("cover.png", rows.last().sourceInfo.info)
    }

    @Test
    fun `tapping a changed game asks to open it by its id`() = rescanTest { vm, scanner ->
        scanner.pushState(ScannerState.Scanning())
        scanner.pushEvent(ScannerEvent.GameUpdated(9L, "Chrono Trigger", trackCount = 60, imageUrl = null))

        val event = async(start = CoroutineStart.UNDISPATCHED) { vm.uiEvents.first() }

        vm.sendAction(rows(vm).filterIsInstance<ImageNameCaptionListModel>().single().clickAction)

        assertEquals(LibraryScreenEvent.OpenEntry(9L), event.await())
    }

    /** The rows once the screen has caught up with the scan. */
    private fun TestScope.rows(vm: RescanStatusViewModel): List<ListModel> {
        advanceTimeBy(CATCH_UP_MILLIS)
        runCurrent()
        return vm.state.value.toListItems(FakeStringProvider.ids())
    }

    private fun TestScope.labelsAndValues(vm: RescanStatusViewModel) =
        rows(vm).filterIsInstance<LabelValueListModel>().map { it.label to it.value }

    /** Cancels the ViewModel at the end: its ticker never stops, and `runTest` would wait for it. */
    private fun rescanTest(block: suspend TestScope.(RescanStatusViewModel, CountingScanner) -> Unit) =
        runTest(dispatcher) {
            val scanner = CountingScanner()
            val vm = RescanStatusViewModel(scanner, FakeStringProvider.ids())
            try {
                block(vm, scanner)
            } finally {
                vm.viewModelScope.cancel()
            }
        }

    private companion object {
        const val CATCH_UP_MILLIS = 1_000L
    }
}
