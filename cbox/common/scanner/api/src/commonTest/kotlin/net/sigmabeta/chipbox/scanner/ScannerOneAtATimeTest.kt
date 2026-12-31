package net.sigmabeta.chipbox.scanner

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Any screen can ask for a scan at any time, but only one runs at once. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScannerOneAtATimeTest {
    @Test
    fun `a scan requested during another runs after it and knows a folder added meanwhile`() = scannerTest { scanner ->
        scanner.folders = listOf("SNES")
        scanner.startScan()
        runCurrent()

        scanner.folders = listOf("SNES", "NES")
        scanner.startScan()
        runCurrent()
        assertEquals(listOf(listOf("SNES")), scanner.scanned, "the second scan waits")

        scanner.finishScan()
        runCurrent()
        assertEquals(listOf(listOf("SNES"), listOf("SNES", "NES")), scanner.scanned)
    }

    @Test
    fun `two scans requested at once do not overlap`() = scannerTest { scanner ->
        scanner.startScan()
        scanner.startScan()
        runCurrent()

        assertEquals(1, scanner.running)
    }

    /** The scan that is waiting reads the library when it starts, so one is enough for every request before that. */
    @Test
    fun `several requests during a scan run one more`() = scannerTest { scanner ->
        scanner.startScan()
        runCurrent()

        repeat(3) { scanner.startScan() }
        repeat(4) {
            scanner.finishScan()
            runCurrent()
        }

        assertEquals(2, scanner.scanned.size)
    }

    @Test
    fun `a scan that fails does not hold up the next`() = scannerTest { scanner ->
        scanner.startScan()
        runCurrent()
        scanner.startScan()

        scanner.failScan()
        runCurrent()

        assertEquals(2, scanner.scanned.size)
        assertEquals(1, scanner.running)
    }

    @Test
    fun `a scan has not ended while work it launched still runs`() = scannerTest { scanner ->
        scanner.launchesItsWork = true
        scanner.startScan()
        runCurrent()

        scanner.startScan()
        runCurrent()

        assertEquals(1, scanner.running)
    }

    private fun scannerTest(block: TestScope.(GatedScanner) -> Unit) = runTest {
        block(GatedScanner(StandardTestDispatcher(testScheduler)))
    }
}

/** Notes the [folders] it finds when a scan starts, and scans until the test ends it. */
private class GatedScanner(dispatcher: CoroutineDispatcher) : Scanner(dispatcher) {
    var folders = emptyList<String>()
    var launchesItsWork = false
    val scanned = mutableListOf<List<String>>()
    var running = 0

    private var gate = CompletableDeferred<Unit>()

    override suspend fun CoroutineScope.scan() {
        if (launchesItsWork) {
            val _ = launch { work() }
        } else {
            work()
        }
    }

    private suspend fun work() {
        scanned += folders
        running++
        try {
            gate.await()
        } finally {
            running--
        }
    }

    fun finishScan() {
        val ended = gate
        gate = CompletableDeferred()
        ended.complete(Unit)
    }

    fun failScan() {
        val ended = gate
        gate = CompletableDeferred()
        ended.completeExceptionally(IllegalStateException("The card was pulled out"))
    }
}
