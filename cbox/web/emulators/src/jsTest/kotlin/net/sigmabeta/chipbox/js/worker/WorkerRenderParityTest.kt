package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.cache.real.LiveRenderLauncher
import net.sigmabeta.chipbox.player.cache.real.MemoryFileSystem
import net.sigmabeta.chipbox.player.cache.real.RealPcmTrackSourceFactory
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.sage.logging.BasicHatchet
import okio.FileSystem
import okio.Path.Companion.toPath
import org.w3c.dom.Worker
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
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

    private sealed interface Segment {
        val frames: Int

        data class Tone(override val frames: Int, val amplitude: Double) : Segment

        data class Silence(override val frames: Int) : Segment
    }

    private data class Script(
        val segments: List<Segment>,
        val error: String? = null,
        val loadError: String? = null,
        val throwAfterFrames: Int? = null,
    )

    /** Scripted core output: the segments in order, then nothing (and the script's error, when set). */
    private class ScriptedEmulator(private val script: Script) : Emulator() {
        private var segment = 0
        private var offset = 0
        private var phase = 0L
        private var lastError: String? = null

        override val supportedFileExtensions = listOf(EXTENSION)
        override fun loadNativeLib() = Unit
        override fun loadTrackInternal(path: String) {
            lastError = script.loadError
        }
        override fun teardownInternal() = Unit
        override fun getLastError(): String? = lastError
        override fun getSampleRateInternal(): Int = RATE
        override fun setTrackNumber(number: Int) = Unit

        override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int {
            script.throwAfterFrames?.let { limit -> check(phase < limit) { "core crashed" } }
            var written = 0
            val segments = script.segments
            while (written < framesPerBuffer && segment < segments.size) {
                val current = segments[segment]
                val frames = minOf(framesPerBuffer - written, current.frames - offset)
                for (i in 0 until frames) {
                    val sample = when (current) {
                        is Segment.Tone -> (current.amplitude * sin(2 * PI * TONE_HZ * phase / RATE)).toInt().toShort()
                        is Segment.Silence -> 0
                    }
                    phase++
                    buffer[(written + i) * 2] = sample
                    buffer[(written + i) * 2 + 1] = (-sample).toShort()
                }
                written += frames
                offset += frames
                if (offset == current.frames) {
                    segment++
                    offset = 0
                }
            }
            if (written == 0 && script.error != null) lastError = script.error
            return written
        }
    }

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
            val cores = WorkerCores(fileSystem, knownCores = listOf(CORE), emulatorFor = { emulator })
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

    private class Outcome(val cacheFile: ByteArray?, val error: String?, val loudnessLufs: Double, val truePeakDbtp: Double)

    private fun assertParity(vararg scripts: Script, lengthMs: Long = 600_000L) = runTest(timeout = TEST_TIMEOUT) {
        // The cache writer runs on the real dispatcher (ioDispatcher), so the whole comparison
        // does, waiting in real time.
        withContext(Dispatchers.Default) {
            for (script in scripts) {
                val inProcess = play(script, lengthMs, launcher = null)
                for (chunkFrames in CHUNK_SIZES) {
                    val where = "$script, lengthMs=$lengthMs, chunkFrames=$chunkFrames"
                    val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
                    try {
                        val emulator = ScriptedEmulator(script)
                        val worker = InMemoryWorker(scope, emulator)
                        val client = EmulatorWorkerClient(
                            hatchet = BasicHatchet(),
                            createWorker = { worker.worker },
                            // Liveness and start timers never fire: the in-memory worker is healthy.
                            schedule = { _, _ -> },
                            now = { 0.0 },
                        )
                        val fileSystem = MemoryFileSystem { 0L }
                        val launcher = WorkerRenderLauncher(
                            client = client,
                            fileSystem = fileSystem,
                            hatchet = BasicHatchet(),
                            chunkFrames = chunkFrames,
                            coreName = { CORE },
                        )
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

    /** Plays [script] to its end through a fresh factory; [launcher] null means in process. */
    private suspend fun play(
        script: Script,
        lengthMs: Long,
        launcher: LiveRenderLauncher?,
        fileSystem: FileSystem = MemoryFileSystem { 0L },
        emulator: Emulator = ScriptedEmulator(script),
    ): Outcome {
        val factory = if (launcher == null) {
            RealPcmTrackSourceFactory(
                emulators = listOf(emulator),
                stagingDir = STAGING_DIR,
                pcmCacheDir = CACHE_DIR,
                fileSystem = fileSystem,
                contentSourceRegistry = ContentSourceRegistry(emptySet()),
                hatchet = BasicHatchet(),
                emulatorDispatcher = Dispatchers.Default,
            )
        } else {
            RealPcmTrackSourceFactory(
                emulators = listOf(emulator),
                stagingDir = STAGING_DIR,
                pcmCacheDir = CACHE_DIR,
                fileSystem = fileSystem,
                contentSourceRegistry = ContentSourceRegistry(emptySet()),
                hatchet = BasicHatchet(),
                renderLauncher = launcher,
            )
        }
        val source = factory.open(trackOf(lengthMs), byteArrayOf(1, 2, 3))
        drain(source)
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

    private fun trackOf(lengthMs: Long) = Track(
        id = 1L,
        path = "/library/parity.$EXTENSION",
        source = "test",
        title = "Parity Track",
        trackLengthMs = lengthMs,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        extension = EXTENSION,
        platform = Platform.OTHER,
    )

    private companion object {
        const val RATE = 44_100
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
