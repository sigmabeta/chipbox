package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.cache.fake.SyntheticEmulator
import net.sigmabeta.chipbox.player.cache.real.MemoryFileSystem
import net.sigmabeta.chipbox.player.common.LoopDetection
import org.khronos.webgl.ArrayBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Credit and close, for a worker render that searches for a loop. */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkerRendersLoopSearchTest {

    private val posted = mutableListOf<EmulatorWorkerResponse>()
    private val fileSystem = MemoryFileSystem { 0L }
    private val renders = WorkerRenders(
        fileSystem = fileSystem,
        cores = WorkerCores(
            fileSystem,
            loadDispatcher = Dispatchers.Unconfined,
            knownCores = listOf(CORE),
            emulatorFor = { SyntheticEmulator(RATE, loopSeconds = 4) },
        ),
        post = { posted += it },
    )

    @Test
    fun theAnswerCostsNoCreditAndTheRenderGoesOnUntilItIsClosed() = runTest {
        open()
        assertEquals(WINDOW, chunks(), "no more than the window without credit")

        var acknowledged = 0
        while (posted.none { it is EmulatorWorkerResponse.RenderLoopSearched }) {
            renders.ack(EmulatorWorkerRequest.RenderAck(0, RENDER, 1))
            acknowledged++
            runCurrent()
            assertTrue(chunks() <= acknowledged + WINDOW)
        }
        runCurrent()

        val answer = posted.filterIsInstance<EmulatorWorkerResponse.RenderLoopSearched>().single()
        assertIs<LoopDetection.Found>(answer.detection)
        assertEquals(acknowledged + WINDOW, chunks(), "every credit was spent on a chunk")

        close()
        assertIs<EmulatorWorkerResponse.RenderClosed>(posted.last())
    }

    @Test
    fun aCloseWhileSearchingStopsTheRenderWithoutAnAnswer() = runTest {
        open()
        close()

        assertIs<EmulatorWorkerResponse.RenderClosed>(posted.last())
        assertEquals(WINDOW, chunks())
        assertTrue(posted.none { it is EmulatorWorkerResponse.RenderLoopSearched || it is EmulatorWorkerResponse.RenderEnd })
    }

    @Test
    fun aCloseWhileTheSongMayStillEndStopsTheRenderWithoutAnAnswer() = runTest {
        open()
        // Chunks of 2 s: the loop is known after a minute, and held back until 3:30.
        renders.ack(EmulatorWorkerRequest.RenderAck(0, RENDER, 50))
        runCurrent()
        assertEquals(50 + WINDOW, chunks())
        close()

        assertIs<EmulatorWorkerResponse.RenderClosed>(posted.last())
        assertTrue(posted.none { it is EmulatorWorkerResponse.RenderLoopSearched || it is EmulatorWorkerResponse.RenderEnd })
    }

    private fun TestScope.open() {
        val request = EmulatorWorkerRequest.OpenRender(
            id = 1,
            render = RENDER,
            core = CORE,
            mainFile = "main.bin",
            files = listOf(StagedFile("main.bin", ArrayBuffer(1))),
            trackNumber = 0,
            trackLengthMs = 305_000L,
            fadeLengthMs = 0L,
            title = "Track",
            chunkFrames = 16_384,
            window = WINDOW,
            searchForLoop = true,
        )
        assertTrue(renders.register(request))
        backgroundScope.launch { renders.run(request) }
        runCurrent()
    }

    private fun TestScope.close() {
        renders.close(EmulatorWorkerRequest.CloseRender(CLOSE_ID, RENDER))
        runCurrent()
    }

    private fun chunks() = posted.count { it is EmulatorWorkerResponse.RenderChunk }

    private companion object {
        const val RATE = 8_000
        const val CORE = "search"
        const val RENDER = 3
        const val WINDOW = 2
        const val CLOSE_ID = 9
    }
}
