package net.sigmabeta.chipbox.features.home.modules

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.features.home.HomeAction
import net.sigmabeta.chipbox.features.home.module.ScanRefreshInterval
import net.sigmabeta.chipbox.scanner.Scanner
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.scanner.state.ScanFailureKind
import net.sigmabeta.chipbox.scanner.state.ScannerEvent
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appcomm.LCE
import net.sigmabeta.sage.components.ImageNameCaptionListModel
import net.sigmabeta.sage.components.LabelValueListModel
import net.sigmabeta.sage.home.HomeModuleSection
import net.sigmabeta.sage.library.screens.ScanCardStatus
import net.sigmabeta.sage.library.screens.ScanStatusAction
import net.sigmabeta.sage.library.screens.ScanStatusCardListModel
import net.sigmabeta.sage.library.screens.ScanStatusDetail
import net.sigmabeta.sage.testing.FakeStringProvider
import net.sigmabeta.sage.ui.SageLibraryStringId
import kotlin.test.Test
import kotlin.test.assertEquals

/** What Chipbox adds to SAGE's scan card, whose own behaviour is tested there. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanStatusHomeModuleTest {
    @Test
    fun `a changed game says how many tracks it has and opens from Home`() {
        val scanner = CountingScanner(UnconfinedTestDispatcher())
        moduleTest(scanner) { cards ->
            scanner.pushState(ScannerState.Scanning())
            scanner.pushEvent(ScannerEvent.GameFoundEvent(9L, "Chrono Trigger", trackCount = 60, imageUrl = null))

            val row = cards.last().rows().filterIsInstance<ImageNameCaptionListModel>().single()
            assertEquals("SCAN_CHANGE_ADDED · 60 tracks", row.caption)
            assertEquals(HomeAction.GameClicked(9L), row.clickAction)
        }
    }

    @Test
    fun `a finished scan counts games, tracks and failed tracks`() {
        val scanner = CountingScanner(UnconfinedTestDispatcher())
        moduleTest(scanner) { cards ->
            scanner.pushState(ScannerState.Complete(60, gamesFound = 10, tracksFound = 200, tracksFailed = 4))

            assertEquals(
                listOf(
                    SageLibraryStringId.SCAN_STATUS_LABEL_ELAPSED.toString() to "60",
                    ChipboxStringId.RESCAN_STATUS_LABEL_GAMES.toString() to "10",
                    ChipboxStringId.RESCAN_STATUS_LABEL_TRACKS.toString() to "200",
                    ChipboxStringId.RESCAN_STATUS_LABEL_FAILED.toString() to "4",
                ),
                cards.last().rows().filterIsInstance<LabelValueListModel>().map { it.label to it.value },
            )
        }
    }

    @Test
    fun `the running card opens the scan status screen`() {
        val scanner = CountingScanner(UnconfinedTestDispatcher())
        moduleTest(scanner) { cards ->
            scanner.pushState(ScannerState.Scanning())

            assertEquals(ScanStatusAction.CardOpened, cards.last().openAction)
        }
    }

    @Test
    fun `a wrong folder configuration is explained in Chipbox's words`() {
        val scanner = CountingScanner(UnconfinedTestDispatcher())
        moduleTest(scanner) { cards ->
            scanner.pushState(ScannerState.Failed("Overlapping library locations", ScanFailureKind.CONFIGURATION))

            assertEquals(
                ScanStatusDetail.Error(ChipboxStringId.RESCAN_STATUS_CONFIGURATION_ERROR.toString()),
                cards.last().detail,
            )
        }
    }

    /** Two scans at once would leave the card on "Scanning": the second one's end is hidden by the first one's news. */
    @Test
    fun `a scan asked for during another leaves the card on Complete`() {
        val scanner = GatedScanner(UnconfinedTestDispatcher())
        moduleTest(scanner) { cards ->
            scanner.startScan()
            scanner.startScan()
            scanner.finishScan()
            assertEquals(ScanCardStatus.SCANNING, cards.last().status, "the second scan has begun")

            scanner.finishScan()

            assertEquals(ScanCardStatus.COMPLETE, cards.last().status)
        }
    }

    private fun moduleTest(scanner: Scanner, block: suspend TestScope.(List<ScanStatusCardListModel>) -> Unit) =
        runTest(UnconfinedTestDispatcher()) {
            val module = ScanStatusHomeModule(scanner, FakeStringProvider.ids(), ScanRefreshInterval(0L))
            val cards = mutableListOf<ScanStatusCardListModel>()
            backgroundScope.launch {
                module.state().collect { lce -> lce.card()?.let(cards::add) }
            }
            block(cards)
        }

    private fun LCE<HomeModuleSection>.card(): ScanStatusCardListModel? =
        (this as? LCE.Content)?.data?.items?.single() as? ScanStatusCardListModel

    private fun ScanStatusCardListModel.rows() = (detail as ScanStatusDetail.Rows).items
}

/** Scans until the test ends it. */
private class GatedScanner(dispatcher: CoroutineDispatcher) : Scanner(dispatcher) {
    private var gate = CompletableDeferred<Unit>()

    override suspend fun CoroutineScope.scan() {
        emitState(ScannerState.Scanning())
        gate.await()
        emitState(ScannerState.Complete(timeInSeconds = 1, gamesFound = 0, tracksFound = 0, tracksFailed = 0))
    }

    fun finishScan() {
        val ended = gate
        gate = CompletableDeferred()
        ended.complete(Unit)
    }
}
