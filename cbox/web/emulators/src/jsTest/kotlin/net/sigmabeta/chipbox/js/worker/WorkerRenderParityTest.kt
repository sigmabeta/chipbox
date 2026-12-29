package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.player.cache.PcmCacheFormat
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.cache.fake.ScriptedEmulator
import net.sigmabeta.chipbox.player.cache.fake.Segment
import net.sigmabeta.chipbox.player.cache.fake.SyntheticEmulator
import net.sigmabeta.chipbox.player.cache.fake.parityTrack
import net.sigmabeta.chipbox.player.cache.real.InProcessRenderLauncher
import net.sigmabeta.chipbox.player.cache.real.LiveRenderLauncher
import net.sigmabeta.chipbox.player.cache.real.LoopSearchStore
import net.sigmabeta.chipbox.player.cache.real.MemoryFileSystem
import net.sigmabeta.chipbox.player.cache.real.RealPcmTrackSourceFactory
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.emulators.RENDER_BUFFER_FRAMES
import net.sigmabeta.sage.logging.BasicHatchet
import okio.FileSystem
import okio.Path.Companion.toPath
import org.w3c.dom.Worker
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

/**
 * A worker render must leave the same cache file, and end the same way, as an in-process render.
 * Each scenario plays the same scripted emulator through the production [RealPcmTrackSourceFactory]
 * twice:
 *
 * - with [net.sigmabeta.chipbox.player.cache.real.InProcessRenderLauncher], as Android and desktop
 *   do;
 * - with the web app's [WorkerRenderLauncher] and [EmulatorWorkerClient], over an in-memory worker
 *   that runs the real [WorkerRenders] (render loop, credit, the `crashed` end) and passes every
 *   message both ways through the protocol's encode, a structured clone with its transfer list, and
 *   decode, as `postMessage` does;
 *
 * then compares the cache files' bytes (PCM, frame count and stored loudness), the error each
 * source reports, and the loudness it reports, at the production chunk size and at sizes that end
 * chunks mid-gap and flush twice in one buffer.
 *
 * With a loop search on, the saved answer and the length the play is shown with are compared too. The
 * loudness stored then is that of the last chunk before the end, so it is compared only where a chunk is
 * one buffer, as in process.
 */
class WorkerRenderParityTest {

    @Test
    fun anAudibleTrack() = assertParity(Script(listOf(Segment.Tone(5 * RATE + 17, 9_000.0))))

    @Test
    fun leadingSilenceUnderTheTimeout() = assertParity(
        Script(listOf(Segment.Silence(2 * RATE + 123), Segment.Tone(3 * RATE, 6_000.0))),
    )

    @Test
    fun midTrackGapsAreZeroFilled() = assertParity(
        Script(
            listOf(
                Segment.Tone(RATE, 12_000.0),
                Segment.Silence(3 * RATE + 777),
                Segment.Tone(RATE + 55, 3_000.0),
                Segment.Silence(1_000),
                Segment.Tone(2 * RATE, 5_000.0),
            ),
        ),
    )

    @Test
    fun trailingSilenceIsTrimmed() = assertParity(
        Script(listOf(Segment.Tone(2 * RATE + 1_000, 8_000.0), Segment.Silence(7 * RATE), Segment.Tone(RATE, 8_000.0))),
    )

    @Test
    fun anAllSilentTrackFailsWithTheNoAudioMessage() = assertParity(Script(listOf(Segment.Silence(8 * RATE))))

    @Test
    fun anEmulatorErrorEndsTheRender() = assertParity(Script(listOf(Segment.Tone(2 * RATE, 8_000.0)), error = "core exploded"))

    @Test
    fun theTracksLengthBudgetEndsTheRenderMidTone() =
        assertParity(Script(listOf(Segment.Tone(20 * RATE, 7_000.0))), lengthMs = 4_321L)

    @Test
    fun aRejectedLoadFailsTheSame() = assertParity(Script(listOf(Segment.Tone(RATE, 7_000.0)), loadError = "Wrong file type"))

    @Test
    fun anEmulatorThatThrowsMidRenderFailsTheSame() = assertParity(
        Script(listOf(Segment.Tone(4 * RATE, 7_000.0)), throwAfterFrames = 2 * RATE + 300),
    )

    @Test
    fun randomisedTracks() = assertParity(*randomScripts())

    @Test
    fun aFoundLoopChangesTheShownLengthAndIsSaved() = searchTest {
        assertSearchParity(saves = 1, core = { SyntheticEmulator(SEARCH_RATE, loopSeconds = 4) }) { found ->
            val lengthMs = assertNotNull(found.playLengthMs)
            assertEquals(14_000.0, lengthMs.toDouble(), 100.0)
            assertEquals<List<Long?>>(listOf(lengthMs), found.saved)
            assertNotNull(found.cacheFile)
        }
    }

    @Test
    fun aGapBeforeTheLoopCountsTheSame() = searchTest {
        assertSearchParity(saves = 1, core = { SyntheticEmulator(SEARCH_RATE, loopSeconds = 4, silentSeconds = 10..13) }) {
            assertNotNull(it.saved.single())
        }
    }

    @Test
    fun noLoopKeepsTheDefaultLength() = searchTest {
        // One chunk size only: the detector has 5 minutes to go through each time.
        val chunkSizes = listOf(WorkerRenderLauncher.CHUNK_FRAMES)
        assertSearchParity(saves = 1, core = { SyntheticEmulator(SEARCH_RATE, loopSeconds = null) }, chunkSizes) {
            assertEquals(listOf(null), it.saved)
            assertEquals(DEFAULT_LENGTH_MS, it.playLengthMs)
        }
    }

    @Test
    fun aSongThatEndsIsAsLongAsItIsWithALoopBeforeTheEndOrWithout() = searchTest {
        val cores = mapOf(
            30 to { SyntheticEmulator(SEARCH_RATE, loopSeconds = 4, silentSeconds = 30..300) },
            100 to { SyntheticEmulator(SEARCH_RATE, loopSeconds = 4, silentSeconds = 100..300) },
            101 to { SyntheticEmulator(SEARCH_RATE, loopSeconds = 4, heldSeconds = 101..300) },
        )
        for ((endSecond, core) in cores) {
            assertSearchParity(saves = 1, core = core) {
                val lengthMs = assertNotNull(it.playLengthMs)
                assertEquals(endSecond * 1_000.0, lengthMs.toDouble(), 1.0)
                assertEquals<List<Long?>>(listOf(lengthMs), it.saved)
            }
        }
    }

    @Test
    fun aSearchingRenderThatFailsOrCrashesFailsTheSame() = searchTest {
        for (throwsAtEnd in listOf(false, true)) {
            fun failingAt(second: Long, loopSeconds: Int): () -> Emulator = {
                SyntheticEmulator(
                    rate = SEARCH_RATE,
                    loopSeconds = loopSeconds,
                    endFrame = second * SEARCH_RATE + 300,
                    error = "core exploded",
                    throwsAtEnd = throwsAtEnd,
                )
            }
            val message = if (throwsAtEnd) "Writer crash: core crashed" else "core exploded"
            // Before the answer the play lost audio it needed.
            assertSearchParity(saves = 0, core = failingAt(30L, loopSeconds = 4)) {
                assertEquals(message, it.error)
                assertNull(it.cacheFile)
            }
            // After it, but short of the length found plus the fade, 2:08: the play lost audio too.
            assertSearchParity(saves = 0, core = failingAt(125L, loopSeconds = 60)) {
                assertEquals(message, it.error)
                assertNull(it.cacheFile)
            }
            // Past the end of what the file needs, nobody notices, though the loop was still held back.
            assertSearchParity(saves = 1, core = failingAt(60L, loopSeconds = 4)) {
                assertNull(it.error)
                assertNotNull(it.saved.single())
                assertNotNull(it.cacheFile)
            }
        }
    }

    private fun randomScripts(): Array<Script> {
        val random = Random(SEED)
        return Array(RANDOM_TRACKS) {
            Script(
                List(random.nextInt(1, 6)) {
                    if (random.nextBoolean()) {
                        Segment.Tone(random.nextInt(1, 3 * RATE), random.nextDouble(200.0, 20_000.0))
                    } else {
                        Segment.Silence(random.nextInt(1, 7 * RATE))
                    }
                },
            )
        }
    }

    // ---- harness ----

    private data class Script(
        val segments: List<Segment>,
        val error: String? = null,
        val loadError: String? = null,
        val throwAfterFrames: Int? = null,
    )

    private fun scriptedEmulator(script: Script) = ScriptedEmulator(
        segments = script.segments,
        error = script.error,
        loadError = script.loadError,
        throwAfterFrames = script.throwAfterFrames,
        rate = RATE,
        toneHz = TONE_HZ,
        extension = EXTENSION,
    )

    /**
     * A dedicated worker in this thread: the real [WorkerRenders], with requests and responses
     * delivered asynchronously as structured clones that move their transfer lists.
     */
    private class InMemoryWorker(private val scope: CoroutineScope, emulator: Emulator) {
        val worker: Worker
        private val fileSystem = MemoryFileSystem { 0L }
        private val renders: WorkerRenders

        init {
            val fake: dynamic = js("({})")
            worker = fake.unsafeCast<Worker>()
            val cores = WorkerCores(
                fileSystem,
                loadDispatcher = Dispatchers.Default,
                knownCores = listOf(CORE),
                emulatorFor = { emulator },
            )
            renders = WorkerRenders(fileSystem, cores, ::reply)
            fake.postMessage = { message: Any, transfer: Array<Any> ->
                val data = clone(message, transfer)
                scope.launch { handle(EmulatorWorkerProtocol.decodeRequest(data)) }
            }
            fake.terminate = { }
        }

        private fun reply(response: EmulatorWorkerResponse) {
            val encoded = EmulatorWorkerProtocol.encode(response)
            val data = clone(encoded.message, encoded.transfer)
            scope.launch {
                val event: dynamic = js("({})")
                event.data = data
                worker.asDynamic().onmessage(event)
            }
        }

        private fun handle(request: EmulatorWorkerRequest) {
            when (request) {
                is EmulatorWorkerRequest.Ping ->
                    reply(EmulatorWorkerResponse.Pong(request.id, EmulatorWorkerProtocol.BUNDLE, EmulatorWorkerProtocol.VERSION))

                is EmulatorWorkerRequest.LoadCore -> reply(EmulatorWorkerResponse.CoreLoaded(request.id, request.core, 0.0))

                is EmulatorWorkerRequest.OpenRender -> if (renders.register(request)) scope.launch { renders.run(request) }

                is EmulatorWorkerRequest.RenderAck -> renders.ack(request)

                is EmulatorWorkerRequest.CloseRender -> renders.close(request)

                else -> error("The parity worker does not handle $request")
            }
        }

        private fun clone(message: Any, transfer: Array<Any>): Any? {
            val options: dynamic = js("({})")
            options.transfer = transfer
            return structuredClone(message, options)
        }
    }

    private class Outcome(
        val cacheFile: ByteArray?,
        val error: String?,
        val loudnessLufs: Double,
        val truePeakDbtp: Double,
        val playLengthMs: Long? = null,
        val saved: List<Long?> = emptyList(),
    )

    /**
     * Compares both renders of [core] with a loop search on, over a track with a made-up length, and gives
     * each outcome to [check]. [saves] is how many answers are saved.
     */
    private suspend fun TestScope.assertSearchParity(
        saves: Int,
        core: () -> Emulator,
        chunkSizes: List<Int> = CHUNK_SIZES,
        check: (Outcome) -> Unit,
    ) {
        val inProcess = playSearching(core(), launcher = null, saves = saves, dispatcher = StandardTestDispatcher(testScheduler))
        check(inProcess)
        for (chunkFrames in chunkSizes) {
            val where = "chunkFrames=$chunkFrames"
            val dispatcher = StandardTestDispatcher(testScheduler)
            val scope = CoroutineScope(dispatcher + SupervisorJob())
            try {
                val emulator = core()
                val launcher = launcherOver(InMemoryWorker(scope, emulator), chunkFrames)
                val viaWorker = playSearching(emulator, launcher, saves, dispatcher)
                check(viaWorker)
                assertEquals(inProcess.error, viaWorker.error, "outcome, $where")
                assertEquals(inProcess.playLengthMs, viaWorker.playLengthMs, "shown length, $where")
                assertEquals(inProcess.saved, viaWorker.saved, "saved, $where")
                val hasSameLoudness = chunkFrames == RENDER_BUFFER_FRAMES
                assertContentEquals(
                    inProcess.cacheFile?.comparable(hasSameLoudness),
                    viaWorker.cacheFile?.comparable(hasSameLoudness),
                    "cache file, $where",
                )
            } finally {
                scope.cancel()
            }
        }
    }

    /**
     * Runs [block] on the test scheduler, so the search's timeouts measure virtual time and a slow
     * machine or a busy runner cannot make a loop search time out while it is doing CPU work.
     */
    private fun searchTest(block: suspend TestScope.() -> Unit) =
        runTest(timeout = TEST_TIMEOUT, testBody = block)

    /** This cache file, with the header's two loudness fields blanked unless [withLoudness]. */
    private fun ByteArray.comparable(withLoudness: Boolean): ByteArray =
        if (withLoudness) this else copyOf().also { it.fill(0, LOUDNESS_OFFSET, LOUDNESS_OFFSET + 2 * Double.SIZE_BYTES) }

    /** Plays a track that is searched for its loop, starting to read only once its cache file is written. */
    private suspend fun playSearching(
        emulator: Emulator,
        launcher: LiveRenderLauncher?,
        saves: Int,
        dispatcher: CoroutineDispatcher,
    ): Outcome {
        val saved = mutableListOf<Long?>()
        val savedTracks = mutableListOf<Track>()
        val fileSystem = MemoryFileSystem { 0L }
        val store = LoopSearchStore { track, _, lengthMs ->
            // The track as opened: not the render's copy, which has the search's budget as its length.
            savedTracks.add(track)
            saved.add(lengthMs)
        }
        val source = factory(emulator, launcher, fileSystem, store, dispatcher).open(searchableTrack, byteArrayOf(1, 2, 3))
        withTimeout(DRAIN_TIMEOUT_MS) { while (!isWritten(fileSystem)) delay(1) }
        drain(source)
        val outcome = outcomeOf(source, fileSystem)
        withTimeout(DRAIN_TIMEOUT_MS) { while (saved.size < saves) delay(1) }
        assertEquals(saves, saved.size)
        assertEquals(List(saves) { searchableTrack }, savedTracks)
        return Outcome(
            cacheFile = outcome.cacheFile,
            error = outcome.error,
            loudnessLufs = outcome.loudnessLufs,
            truePeakDbtp = outcome.truePeakDbtp,
            playLengthMs = source.playLengthMs,
            saved = saved,
        )
    }

    /** Whether the cache writer has sealed its file, or dropped it. */
    private fun isWritten(fileSystem: FileSystem): Boolean {
        val file = fileSystem.list(CACHE_DIR).singleOrNull() ?: return true
        return fileSystem.read(file) {
            skip(COMPLETION_OFFSET)
            readIntLe()
        } == PcmCacheFormat.COMPLETION_COMPLETE
    }

    private fun assertParity(vararg scripts: Script, lengthMs: Long = 600_000L) = runTest(timeout = TEST_TIMEOUT) {
        // The cache writer runs on a real dispatcher (Default, as the web graph's disk dispatcher
        // is), so the whole comparison does, waiting in real time.
        withContext(Dispatchers.Default) {
            for (script in scripts) {
                val inProcess = play(script, lengthMs, launcher = null)
                for (chunkFrames in CHUNK_SIZES) {
                    val where = "$script, lengthMs=$lengthMs, chunkFrames=$chunkFrames"
                    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
                    try {
                        val emulator = scriptedEmulator(script)
                        val worker = InMemoryWorker(scope, emulator)
                        val fileSystem = MemoryFileSystem { 0L }
                        val launcher = launcherOver(worker, chunkFrames)
                        val viaWorker = play(script, lengthMs, launcher, fileSystem, emulator)
                        assertEquals(inProcess.error, viaWorker.error, "outcome for $where")
                        assertEquals(inProcess.cacheFile == null, viaWorker.cacheFile == null, "a cache file exists for $where")
                        if (inProcess.cacheFile != null) {
                            assertContentEquals(inProcess.cacheFile, viaWorker.cacheFile, "cache file bytes for $where")
                        }
                        assertEquals(inProcess.loudnessLufs, viaWorker.loudnessLufs, "reported loudness for $where")
                        assertEquals(inProcess.truePeakDbtp, viaWorker.truePeakDbtp, "reported true peak for $where")
                    } finally {
                        scope.cancel()
                    }
                }
            }
        }
    }

    private fun launcherOver(worker: InMemoryWorker, chunkFrames: Int) = WorkerRenderLauncher(
        client = EmulatorWorkerClient(
            hatchet = BasicHatchet(),
            createWorker = { worker.worker },
            // Liveness and start timers never fire: the in-memory worker is healthy.
            schedule = { _, _ -> {} },
            now = { 0.0 },
        ),
        hatchet = BasicHatchet(),
        chunkFrames = chunkFrames,
        coreName = { CORE },
    )

    /** Plays [script] to its end through a fresh factory; [launcher] null means in process. */
    private suspend fun play(
        script: Script,
        lengthMs: Long,
        launcher: LiveRenderLauncher?,
        fileSystem: FileSystem = MemoryFileSystem { 0L },
        emulator: Emulator = scriptedEmulator(script),
    ): Outcome {
        val source = factory(emulator, launcher, fileSystem, store = null).open(trackOf(lengthMs), byteArrayOf(1, 2, 3))
        drain(source)
        return outcomeOf(source, fileSystem)
    }

    private fun factory(
        emulator: Emulator,
        launcher: LiveRenderLauncher?,
        fileSystem: FileSystem,
        store: LoopSearchStore?,
        dispatcher: CoroutineDispatcher = Dispatchers.Default,
    ): RealPcmTrackSourceFactory {
        val hatchet = BasicHatchet()
        return RealPcmTrackSourceFactory(
            emulators = listOf(emulator),
            stagingDir = STAGING_DIR,
            pcmCacheDir = CACHE_DIR,
            fileSystem = fileSystem,
            contentSourceRegistry = ContentSourceRegistry(emptySet()),
            hatchet = hatchet,
            diskDispatcher = dispatcher,
            emulatorDispatcher = dispatcher,
            renderLauncher = launcher ?: InProcessRenderLauncher(fileSystem, hatchet, dispatcher),
            loopSearchStore = store,
        )
    }

    /** What [source] ended with, and the cache file it leaves when it is closed. */
    private suspend fun outcomeOf(source: PcmTrackSource, fileSystem: FileSystem): Outcome {
        val error = source.getLastError()
        val loudnessLufs = source.loudnessLufs
        val truePeakDbtp = source.truePeakDbtp
        source.close()
        val file = fileSystem.list(CACHE_DIR).singleOrNull { it.name.endsWith(".pcm") }
        return Outcome(file?.let { fileSystem.read(it) { readByteArray() } }, error, loudnessLufs, truePeakDbtp)
    }

    /** Reads [source] until it is over or reports an error. */
    private suspend fun drain(source: PcmTrackSource) = withTimeout(DRAIN_TIMEOUT_MS) {
        val buffer = ShortArray(4_096 * 2)
        while (true) {
            if (source.readFrames(buffer) > 0) continue
            if (source.isOver || source.getLastError() != null) break
            delay(1)
        }
    }

    private val searchableTrack: Track = trackOf(DEFAULT_LENGTH_MS)
        .copy(trackNumber = 3, fadeLengthMs = 6_000L, lengthSource = TrackLengthSource.DEFAULT, fileStamp = "10-20")

    private fun trackOf(lengthMs: Long) = parityTrack(lengthMs, extension = EXTENSION)

    private companion object {
        const val RATE = 44_100
        const val SEARCH_RATE = 8_000

        /** Where the cache file's header has its completion flag, and its loudness and true peak. */
        const val COMPLETION_OFFSET = 24L
        const val LOUDNESS_OFFSET = 64
        const val TONE_HZ = 441.0
        const val RANDOM_TRACKS = 6
        const val SEED = 20_261_216
        const val CORE = "parity"
        const val EXTENSION = "bin"
        const val DRAIN_TIMEOUT_MS = 30_000L
        val TEST_TIMEOUT = 5.minutes
        val STAGING_DIR = "/staging".toPath()
        val CACHE_DIR = "/cache".toPath()

        /** Production (65536), the minimum (one buffer, so a gap can flush twice per buffer) and an odd size. */
        val CHUNK_SIZES = listOf(WorkerRenderLauncher.CHUNK_FRAMES, 4_096, 6_000)
    }
}

private external fun structuredClone(value: Any?, options: dynamic): Any?
