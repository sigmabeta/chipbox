package net.sigmabeta.chipbox.scanner

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.scanner.state.ScannerEvent
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.sage.library.scan.LibraryScanPhase
import net.sigmabeta.sage.library.scan.LibraryScanProgress
import net.sigmabeta.sage.library.scan.progress
import kotlin.test.Test
import kotlin.test.assertEquals

/** What a scan reports says which scan it was, however the scan was started. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanIdTest {
    @Test
    fun `each scan has its own id on every state and event`() = idTest { scanner, states, events ->
        repeat(2) {
            scanner.startScan()
            scanner.finishScan()
        }

        assertEquals(listOf(1L, 1L, 2L, 2L), states.map { it.scanId })
        assertEquals(listOf(1L, 2L), events.map { it.scanId })
    }

    /** Settings and a screen's own button can both start one. Neither may go by a number the other has used. */
    @Test
    fun `two scans started at once have ids of their own`() = idTest { scanner, states, _ ->
        scanner.startScan()
        scanner.startScan()
        scanner.finishScan()
        scanner.finishScan()

        assertEquals(
            listOf(
                1L to ScannerState.Scanning::class,
                1L to ScannerState.Complete::class,
                2L to ScannerState.Scanning::class,
                2L to ScannerState.Complete::class,
            ),
            states.map { it.scanId to it.value::class },
        )
    }

    @Test
    fun `a scan requested during another leaves a screen on Complete`() = idTest { scanner, _, _ ->
        val progress = mutableListOf<LibraryScanProgress>()
        backgroundScope.launch { scanner.asLibraryScanner().progress(refreshMillis = 0L).toList(progress) }

        scanner.startScan()
        assertEquals(1L to LibraryScanPhase.SCANNING, progress.last().let { it.scanId to it.phase })
        scanner.startScan()
        scanner.finishScan()
        assertEquals(2L to LibraryScanPhase.SCANNING, progress.last().let { it.scanId to it.phase })
        scanner.finishScan()

        assertEquals(2L to LibraryScanPhase.COMPLETE, progress.last().let { it.scanId to it.phase })
    }

    /** It would list the last change twice. */
    @Test
    fun `a new collector gets the last event once`() = idTest { scanner, _, _ ->
        scanner.startScan()

        val late = mutableListOf<InScan<ScannerEvent>>()
        backgroundScope.launch { scanner.eventsByScan().toList(late) }
        runCurrent()

        assertEquals(1, late.size)
    }

    private fun idTest(
        block: suspend TestScope.(ReportingScanner, List<InScan<ScannerState>>, List<InScan<ScannerEvent>>) -> Unit,
    ) = runTest(UnconfinedTestDispatcher()) {
        val scanner = ReportingScanner(UnconfinedTestDispatcher(testScheduler))
        val states = mutableListOf<InScan<ScannerState>>()
        val events = mutableListOf<InScan<ScannerEvent>>()
        backgroundScope.launch { scanner.statesByScan().toList(states) }
        backgroundScope.launch { scanner.eventsByScan().toList(events) }
        runCurrent()
        // Before the first scan there is only the state that says so.
        states.clear()
        block(scanner, states, events)
    }
}

/** Reports a start, a game and an end, with the end held back until the test asks for it. */
private class ReportingScanner(dispatcher: CoroutineDispatcher) : Scanner(dispatcher) {
    private var gate = CompletableDeferred<Unit>()

    override suspend fun CoroutineScope.scan() {
        emitState(ScannerState.Scanning())
        emitEvent(ScannerEvent.GameRemoved("Pilotwings"))
        gate.await()
        emitState(ScannerState.Complete(timeInSeconds = 1, gamesFound = 0, tracksFound = 0, tracksFailed = 0))
    }

    fun finishScan() {
        val ended = gate
        gate = CompletableDeferred()
        ended.complete(Unit)
    }
}
