package net.sigmabeta.chipbox.features.rescanstatus

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.scanner.state.ScanFailureKind
import net.sigmabeta.chipbox.scanner.state.ScannerEvent
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.components.ImageNameCaptionListModel
import net.sigmabeta.sage.components.LabelValueListModel
import net.sigmabeta.sage.logging.BluntHatchet
import net.sigmabeta.sage.testing.FakeStringProvider
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [RescanStatusViewModel] reduces two scanner flows (state + events) into one batched UI state,
 * flushed on a 1-second tick. The batching is a perf mitigation — a fast scan can emit thousands
 * of events, and a per-event state recomposition would tank the screen.
 *
 * The tests below share a single [TestCoroutineScheduler] between `Dispatchers.Main` and the
 * runTest body so `advanceTimeBy(BATCH_INTERVAL_MS)` actually advances the VM's flush ticker
 * (it lives on viewModelScope, which is Main-confined).
 *
 * Cleanup contract — every test wraps its body in [rescanTest] because the VM's flush ticker is
 * an infinite `while (isActive) { delay(1s); flush() }` loop. `runTest` waits up to 60s for the
 * test scheduler to idle after the body returns; without cancelling [viewModelScope] in a
 * finally, every test stalls for that full 60s grace period (deceptive — looks like a hang).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RescanStatusViewModelTest {

    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = UnconfinedTestDispatcher(scheduler)

    @BeforeTest fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial state shows IDLE phase with zero progress and no events`() = rescanTest { vm, _ ->
        val state = vm.state.first()
        assertEquals(ScanPhase.IDLE, state.phase)
        assertEquals(0, state.timeInSeconds)
        assertEquals(0, state.gamesFound)
        assertEquals(0, state.tracksFound)
        assertEquals(0, state.tracksFailed)
        assertNull(state.failedPath)
        assertTrue(state.events.isEmpty())
    }

    @Test
    fun `Scanner Scanning state lifts phase to SCANNING and copies the counters`() = rescanTest { vm, scanner ->
        scanner.pushState(ScannerState.Scanning(timeInSeconds = 12, gamesFound = 3, tracksFound = 25, tracksFailed = 1))
        advanceTimeBy(BATCH_FLUSH_MS)

        val state = vm.state.first { it.phase == ScanPhase.SCANNING }
        assertEquals(12, state.timeInSeconds)
        assertEquals(3, state.gamesFound)
        assertEquals(25, state.tracksFound)
        assertEquals(1, state.tracksFailed)
        assertNull(state.failedPath, "Scanning never carries a failedPath, even after a previous Failed")
    }

    @Test
    fun `Scanner Complete state moves the phase forward and preserves the final counters`() = rescanTest { vm, scanner ->
        scanner.pushState(ScannerState.Complete(timeInSeconds = 60, gamesFound = 10, tracksFound = 200, tracksFailed = 4))
        advanceTimeBy(BATCH_FLUSH_MS)

        val state = vm.state.first { it.phase == ScanPhase.COMPLETE }
        assertEquals(60, state.timeInSeconds)
        assertEquals(10, state.gamesFound)
        assertEquals(200, state.tracksFound)
        assertEquals(4, state.tracksFailed)
    }

    @Test
    fun `Scanner Failed sets phase FAILED and surfaces the failed path`() = rescanTest { vm, scanner ->
        scanner.pushState(ScannerState.Failed(path = "/sdcard/Music/bad-folder"))
        advanceTimeBy(BATCH_FLUSH_MS)

        val state = vm.state.first { it.phase == ScanPhase.FAILED }
        assertEquals("/sdcard/Music/bad-folder", state.failedPath)
        assertEquals(ScanFailureKind.FILE, state.failureKind)
    }

    @Test
    fun `a configuration failure carries its kind and no failed path`() = rescanTest { vm, scanner ->
        scanner.pushState(
            ScannerState.Failed(
                path = "Overlapping library locations",
                kind = ScanFailureKind.CONFIGURATION,
            ),
        )
        advanceTimeBy(BATCH_FLUSH_MS)

        val state = vm.state.first { it.phase == ScanPhase.FAILED }
        assertEquals(ScanFailureKind.CONFIGURATION, state.failureKind)
        assertNull(state.failedPath, "a configuration failure is not a failing path")
    }

    @Test
    fun `Scanner Idle and Unknown both collapse the phase to IDLE`() = rescanTest { vm, scanner ->
        // Idle is the post-completion "scanner has nothing to report" state; Unknown is the
        // pre-init seed. Both should render the same empty-state on screen.
        scanner.pushState(ScannerState.Scanning(timeInSeconds = 1))
        advanceTimeBy(BATCH_FLUSH_MS)
        scanner.pushState(ScannerState.Idle)
        advanceTimeBy(BATCH_FLUSH_MS)
        assertEquals(ScanPhase.IDLE, vm.state.first { it.phase == ScanPhase.IDLE }.phase)

        scanner.pushState(ScannerState.Unknown)
        advanceTimeBy(BATCH_FLUSH_MS)
        assertEquals(ScanPhase.IDLE, vm.state.value.phase)
    }

    @Test
    fun `GameFoundEvent appears as an ADDED ScanEventItem after the batch flush`() = rescanTest { vm, scanner ->
        scanner.pushEvent(ScannerEvent.GameFoundEvent(id = 1L, name = "Chrono Trigger", trackCount = 60, imageUrl = "u"))
        advanceTimeBy(BATCH_FLUSH_MS)

        val state = vm.state.first { it.events.isNotEmpty() }
        assertEquals(1, state.events.size)
        val item = state.events.single()
        assertEquals("Chrono Trigger", item.gameName)
        assertEquals(ScanEventKind.ADDED, item.kind)
        assertEquals(60, item.trackCount)
        assertEquals(1L, item.gameId)
        assertEquals("u", item.imageUrl)
    }

    @Test
    fun `GameUpdated and GameRemoved map to their own ScanEventKinds, Removed clears gameId`() = rescanTest { vm, scanner ->
        // GameRemoved deliberately drops gameId — the row in the repo is gone, so a tap can't
        // navigate to a detail screen. The reducer encodes that by writing null.
        scanner.pushEvent(ScannerEvent.GameUpdated(id = 2L, name = "Updated", trackCount = 10, imageUrl = null))
        scanner.pushEvent(ScannerEvent.GameRemoved(name = "Removed"))
        advanceTimeBy(BATCH_FLUSH_MS)

        val state = vm.state.first { it.events.size >= 2 }
        val updated = state.events[0]
        val removed = state.events[1]
        assertEquals(ScanEventKind.UPDATED, updated.kind)
        assertEquals(2L, updated.gameId)
        assertEquals(ScanEventKind.REMOVED, removed.kind)
        assertNull(removed.gameId, "Removed events lose their gameId — the row is gone")
        assertEquals(0, removed.trackCount)
    }

    @Test
    fun `ScannerEvent Unknown does not add a row to the events list`() = rescanTest { vm, scanner ->
        // The replay=1 baseline ScannerEvent.Unknown shows up the moment the VM subscribes; the
        // reducer must filter it or every screen would start with a phantom row.
        advanceTimeBy(BATCH_FLUSH_MS)
        assertTrue(vm.state.value.events.isEmpty())

        scanner.pushEvent(ScannerEvent.Unknown)
        advanceTimeBy(BATCH_FLUSH_MS)
        assertTrue(vm.state.value.events.isEmpty(), "Unknown was filtered, not appended")
    }

    @Test
    fun `Multiple events buffered across a single tick all show up in one flushed batch`() = rescanTest { vm, scanner ->
        // The performance contract — N events fired within one tick produce ONE state update
        // carrying all N items. This is the whole reason for the BATCH_INTERVAL_MS gate.
        repeat(5) { idx ->
            scanner.pushEvent(
                ScannerEvent.GameFoundEvent(id = idx.toLong(), name = "G$idx", trackCount = 1, imageUrl = null),
            )
        }
        advanceTimeBy(BATCH_FLUSH_MS)

        val state = vm.state.first { it.events.size == 5 }
        assertEquals(listOf("G0", "G1", "G2", "G3", "G4"), state.events.map { it.gameName })
    }

    @Test
    fun `event ids increment monotonically so a re-flush keeps row keys stable`() = rescanTest { vm, scanner ->
        scanner.pushEvent(ScannerEvent.GameFoundEvent(id = 1L, name = "A", trackCount = 1, imageUrl = null))
        advanceTimeBy(BATCH_FLUSH_MS)
        scanner.pushEvent(ScannerEvent.GameFoundEvent(id = 2L, name = "B", trackCount = 1, imageUrl = null))
        advanceTimeBy(BATCH_FLUSH_MS)

        val ids = vm.state.first { it.events.size == 2 }.events.map { it.id }
        assertEquals(2, ids.distinct().size, "Each scan event gets its own row id")
        assertTrue(ids[1] > ids[0], "Ids are monotonic in flush order")
    }

    @Test
    fun `current file surfaces on the fast tick, before the full Changes list is flushed`() =
        rescanTest { vm, scanner ->
            scanner.pushState(ScannerState.Scanning(timeInSeconds = 1))
            scanner.pushEvent(ScannerEvent.FileScanned(name = "chrono.spc"))

            val state = vm.state.first { it.currentFile != null }
            assertEquals("chrono.spc", state.currentFile)
            assertTrue(state.events.isEmpty(), "FileScanned never enters the Changes list")
        }

    @Test
    fun `current file tracks the most recent FileScanned heartbeat`() = rescanTest { vm, scanner ->
        scanner.pushState(ScannerState.Scanning(timeInSeconds = 1))
        scanner.pushEvent(ScannerEvent.FileScanned(name = "a.nsf"))
        assertEquals("a.nsf", vm.state.first { it.currentFile != null }.currentFile)

        scanner.pushEvent(ScannerEvent.FileScanned(name = "b.nsf"))
        assertEquals("b.nsf", vm.state.first { it.currentFile == "b.nsf" }.currentFile)
    }

    @Test
    fun `FileScanned drives the current file but never the Changes list`() = rescanTest { vm, scanner ->
        scanner.pushState(ScannerState.Scanning(timeInSeconds = 1))
        scanner.pushEvent(ScannerEvent.FileScanned(name = "x.vgm"))
        scanner.pushEvent(ScannerEvent.GameFoundEvent(id = 1L, name = "Real Game", trackCount = 3, imageUrl = null))
        advanceTimeBy(BATCH_FLUSH_MS)

        val state = vm.state.first { it.events.isNotEmpty() }
        // The game change is the only Changes entry; the scanned file is not in the list.
        assertEquals(listOf("Real Game"), state.events.map { it.gameName })
        assertEquals("x.vgm", state.currentFile)
    }

    @Test
    fun `starting a new scan run clears the previous run's current file`() = rescanTest { vm, scanner ->
        scanner.pushState(ScannerState.Scanning(timeInSeconds = 1))
        scanner.pushEvent(ScannerEvent.FileScanned(name = "a.spc"))
        advanceTimeBy(BATCH_FLUSH_MS)
        assertEquals("a.spc", vm.state.value.currentFile)

        scanner.pushState(ScannerState.Complete(timeInSeconds = 5, gamesFound = 1, tracksFound = 1, tracksFailed = 0))
        advanceTimeBy(BATCH_FLUSH_MS)
        // A fresh Scanning state (after the previous run settled) drops the stale file name.
        scanner.pushState(ScannerState.Scanning(timeInSeconds = 0))
        assertNull(vm.state.first { it.currentFile == null }.currentFile)
    }

    @Test
    fun `event rows keep the kind as the only caption datum`() {
        val state = RescanStatusState(
            phase = ScanPhase.COMPLETE,
            events = listOf(
                ScanEventItem(1L, "Chrono Trigger", ScanEventKind.ADDED, 60, gameId = 1L, imageUrl = null),
                ScanEventItem(2L, "Mega Man 2", ScanEventKind.UPDATED, 18, gameId = 2L, imageUrl = null),
                ScanEventItem(3L, "Gone", ScanEventKind.REMOVED, 0, gameId = null, imageUrl = null),
            ),
        )
        val rows = state.toListItems(FakeStringProvider.ids()).filterIsInstance<ImageNameCaptionListModel>()

        assertEquals(
            listOf(
                ChipboxStringId.RESCAN_STATUS_EVENT_REMOVED.toString(),
                ChipboxStringId.RESCAN_STATUS_EVENT_UPDATED.toString(),
                ChipboxStringId.RESCAN_STATUS_EVENT_ADDED.toString(),
            ),
            rows.map { it.caption },
        )
        rows.forEach { row ->
            assertTrue("tracks" !in row.caption, "count must not be appended to the kind caption")
            assertTrue(" · " !in row.caption, "kind caption must not pack facts")
        }
    }

    @Test
    fun `current file renders as a Scanning row inside the Progress section`() {
        val state = RescanStatusState(phase = ScanPhase.SCANNING, currentFile = "chrono.spc")
        // The only image rows would be Changes entries; there are none, and the file shows as a
        // plain label/value row instead.
        val items = state.toListItems(FakeStringProvider.ids())
        assertTrue(items.none { it is ImageNameCaptionListModel })
        val scanningRow = items.filterIsInstance<LabelValueListModel>()
            .single { it.value == "chrono.spc" }
        assertEquals(ChipboxStringId.RESCAN_STATUS_LABEL_SCANNING.toString(), scanningRow.label)
    }

    @Test
    fun `a file failure still renders the failed path row`() {
        val state = RescanStatusState(phase = ScanPhase.FAILED, failedPath = "bad-folder/track.spc")
        val failedRow = state.toListItems(FakeStringProvider.ids())
            .filterIsInstance<LabelValueListModel>()
            .single { it.label == ChipboxStringId.RESCAN_STATUS_LABEL_FAILED_PATH.toString() }
        assertEquals("bad-folder/track.spc", failedRow.value)
    }

    @Test
    fun `a configuration failure renders a localized configuration error instead of a path`() {
        val state = RescanStatusState(
            phase = ScanPhase.FAILED,
            failureKind = ScanFailureKind.CONFIGURATION,
        )
        val rows = state.toListItems(FakeStringProvider.ids()).filterIsInstance<LabelValueListModel>()

        assertTrue(rows.none { it.label == ChipboxStringId.RESCAN_STATUS_LABEL_FAILED_PATH.toString() })
        val configRow = rows.single {
            it.label == ChipboxStringId.RESCAN_STATUS_LABEL_CONFIGURATION.toString()
        }
        assertEquals(ChipboxStringId.RESCAN_STATUS_CONFIGURATION_ERROR.toString(), configRow.value)
    }

    @Test
    fun `current file is hidden once scanning completes`() {
        val state = RescanStatusState(phase = ScanPhase.COMPLETE, currentFile = "stale.spc")
        assertTrue(state.toListItems(FakeStringProvider.ids()).none { it is LabelValueListModel && it.value == "stale.spc" })
    }

    @Test
    fun `GameClicked emits NavigateTo GameDetail with the supplied gameId`() = rescanTest { vm, _ ->
        val event = collectAndDispatch(vm, RescanStatusAction.GameClicked(gameId = 42L))
        assertTrue(event is ChipboxEvent.NavigateTo)
        assertEquals(GameDetail(42L), event.destination)
    }

    // ---- helpers ----

    private fun rescanTest(
        block: suspend TestScope.(RescanStatusViewModel, CountingScanner) -> Unit,
    ) = runTest(dispatcher) {
        val scanner = CountingScanner()
        val vm = RescanStatusViewModel(
            scanner = scanner,
            stringProvider = FakeStringProvider.ids(),
            hatchet = BluntHatchet(),
        )
        try {
            block(vm, scanner)
        } finally {
            vm.viewModelScope.coroutineContext[Job]?.cancel()
        }
    }

    private suspend fun CoroutineScope.collectAndDispatch(
        vm: RescanStatusViewModel,
        action: RescanStatusAction,
    ): SageEvent = async(start = CoroutineStart.UNDISPATCHED) { vm.events.first() }
        .also { vm.sendAction(action) }
        .await()

    private companion object {
        /** Mirrors the VM's private BATCH_INTERVAL_MS. One full tick triggers exactly one flush. */
        const val BATCH_FLUSH_MS = 1_000L
    }
}
