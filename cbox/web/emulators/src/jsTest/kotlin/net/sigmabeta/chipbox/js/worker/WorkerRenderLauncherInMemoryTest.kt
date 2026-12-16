package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.real.MemoryFileSystem
import net.sigmabeta.chipbox.player.cache.real.StagedTrack
import net.sigmabeta.chipbox.player.cache.real.StagedTrackFile
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.sage.logging.BasicHatchet
import okio.Path.Companion.toPath
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import org.w3c.dom.Worker
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [WorkerRenderLauncher.startInMemory] sends a track's files to the worker straight from the bytes
 * the factory handed it: a file the launcher may take is transferred without a copy, the caller's
 * bytes are copied and left intact, and nothing touches the page's file system.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class WorkerRenderLauncherInMemoryTest {

    @Test
    fun theFilesGoToTheWorkerAsTheyAreAndOnlyExclusiveOnesAreTransferred() = runTest {
        val worker = RecordingWorker()
        val launcher = launcher(worker)
        val main = byteArrayOf(1, 2, 3)
        val lib = ByteArray(LIB_SIZE) { (it * 7).toByte() }
        val libCopy = lib.copyOf()
        val staged = StagedTrack(
            mainFile = "main.minipsf",
            files = listOf(
                StagedTrackFile("main.minipsf", main, exclusive = false),
                StagedTrackFile("a.psflib", lib, exclusive = true),
            ),
        )

        val opened = launch {
            val error = assertFailsWith<EmulatorWorkerException> { launcher.startInMemory(Emulated(), track(), staged) }
            assertEquals("no core here", error.message)
        }
        runCurrent()

        val (message, transfer) = worker.posted.single { it.first.type == EmulatorWorkerProtocol.OPEN_RENDER }
        val request = EmulatorWorkerProtocol.decodeRequest(message) as EmulatorWorkerRequest.OpenRender
        assertEquals("main.minipsf", request.mainFile)
        assertEquals(listOf("main.minipsf", "a.psflib"), request.files.map { it.name })
        assertContentEquals(main, bytesOf(request.files[0].bytes))
        assertContentEquals(libCopy, bytesOf(request.files[1].bytes))

        val libBuffer = lib.unsafeCast<Int8Array>().buffer
        val mainBuffer = main.unsafeCast<Int8Array>().buffer
        assertEquals(2, transfer.size)
        assertTrue(transfer.any { it === libBuffer }, "the fetched lib is transferred, not copied")
        assertTrue(transfer.none { it === mainBuffer }, "the caller's main bytes are never transferred")

        worker.reply(EmulatorWorkerResponse.Failed(request.id, EmulatorWorkerProtocol.OPEN_RENDER, "no core here"))
        opened.join()
        assertTrue(pageFileSystem.list("/".toPath()).isEmpty(), "nothing was staged on the page")
    }

    @Test
    fun aBufferHandedOverTwiceIsTransferredOnce() = runTest {
        val worker = RecordingWorker()
        val launcher = launcher(worker)
        val lib = ByteArray(LIB_SIZE) { it.toByte() }
        val staged = StagedTrack(
            mainFile = "main.minipsf",
            files = listOf(
                StagedTrackFile("main.minipsf", byteArrayOf(1), exclusive = false),
                StagedTrackFile("a.psflib", lib, exclusive = true),
                StagedTrackFile("b.psflib", lib, exclusive = true),
            ),
        )

        val opened = launch {
            assertFailsWith<EmulatorWorkerException> { launcher.startInMemory(Emulated(), track(), staged) }
        }
        runCurrent()

        val (message, transfer) = worker.posted.single { it.first.type == EmulatorWorkerProtocol.OPEN_RENDER }
        val request = EmulatorWorkerProtocol.decodeRequest(message) as EmulatorWorkerRequest.OpenRender
        assertEquals(transfer.size, transfer.distinct().size, "a transfer list names each buffer once")
        assertContentEquals(bytesOf(request.files[1].bytes), bytesOf(request.files[2].bytes))

        worker.reply(EmulatorWorkerResponse.Failed(request.id, EmulatorWorkerProtocol.OPEN_RENDER, "stop"))
        opened.join()
    }

    private fun launcher(worker: RecordingWorker): WorkerRenderLauncher {
        val client = EmulatorWorkerClient(
            hatchet = BasicHatchet(),
            createWorker = { worker.worker },
            schedule = { _, _ -> },
            now = { 0.0 },
        )
        return WorkerRenderLauncher(client, pageFileSystem, BasicHatchet(), coreName = { "core" })
    }

    // The page's file system: this path never writes to it.
    private val pageFileSystem = MemoryFileSystem { 0L }

    private fun bytesOf(buffer: ArrayBuffer): ByteArray = Int8Array(buffer).unsafeCast<ByteArray>()

    private fun track() = Track(
        id = 1L,
        path = "/library/track.minipsf",
        source = "test",
        title = "Track",
        trackLengthMs = 0L,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        extension = "minipsf",
        platform = Platform.OTHER,
    )

    /** A worker that answers pings, records every post with its transfer list, and replies on demand. */
    private class RecordingWorker {
        val posted = mutableListOf<Pair<dynamic, Array<Any>>>()
        val worker: Worker

        init {
            val fake: dynamic = js("({})")
            worker = fake.unsafeCast<Worker>()
            fake.postMessage = { message: dynamic, transfer: Array<Any> ->
                posted.add(Pair(message, transfer))
                if (message.type == EmulatorWorkerProtocol.PING) {
                    val version = EmulatorWorkerProtocol.VERSION
                    reply(EmulatorWorkerResponse.Pong(message.id as Int, EmulatorWorkerProtocol.BUNDLE, version))
                }
            }
            fake.terminate = { }
        }

        fun reply(response: EmulatorWorkerResponse) {
            val event: dynamic = js("({})")
            event.data = EmulatorWorkerProtocol.encode(response).message
            worker.asDynamic().onmessage(event)
        }
    }

    private class Emulated : Emulator() {
        override val supportedFileExtensions = listOf("minipsf")
        override fun loadNativeLib() = Unit
        override fun loadTrackInternal(path: String) = Unit
        override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int = 0
        override fun teardownInternal() = Unit
        override fun getLastError(): String? = null
        override fun getSampleRateInternal(): Int = 44_100
    }

    private companion object {
        const val LIB_SIZE = 4_096
    }
}
