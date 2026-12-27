package net.sigmabeta.chipbox.player.cache.real

import java.io.File
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.cache.fake.ScriptedEmulator
import net.sigmabeta.chipbox.player.cache.fake.Segment
import net.sigmabeta.chipbox.player.cache.fake.SyntheticEmulator
import net.sigmabeta.chipbox.player.cache.fake.parityKey
import net.sigmabeta.chipbox.player.cache.fake.parityTrack
import net.sigmabeta.chipbox.player.common.LoopDetection
import net.sigmabeta.chipbox.player.common.NO_AUDIO_ERROR_MESSAGE
import net.sigmabeta.chipbox.player.emulators.ChunkedRender
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.sage.logging.BluntHatchet
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/**
 * The web worker's render must leave the same cache file as the in-process render. Each scenario
 * renders the same scripted emulator twice:
 *
 * - in process: [EmulatorPcmSource] → [InProcessCommittedRender] → [CachingPcmSource], as Android
 *   and desktop do;
 * - as the worker does: [ChunkedRender] (the worker's render loop, gate and chunk batching), each
 *   output mapped to a [RenderStep] the way the page's `WorkerCommittedRender` maps the worker's
 *   messages, → [CachingPcmSource];
 *
 * then compares the cache files' bytes, frame counts and stored loudness, and the outcome (the
 * error, or the trim), at the production chunk size and at sizes that make chunks end mid-gap and
 * flush twice in one buffer.
 *
 * With a loop search on, the steps themselves are compared: the audio, the answer and the frame it came
 * after, and the end.
 *
 * This is the JVM check of [ChunkedRender]'s decisions, over many random tracks. The page's real
 * mapping (`WorkerCommittedRender`), the protocol's encode and decode, the worker's render loop and
 * its `crashed` end are compared the same way under Node by `WorkerRenderParityTest` in
 * `:cbox:web:emulators`, which needs the browser-only code this JVM test cannot load.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class WorkerChunkParityTest {

    private val fileSystem = FileSystem.SYSTEM
    private lateinit var workDir: File

    @BeforeTest
    fun setUp() {
        workDir = Files.createTempDirectory("worker-chunk-parity-").toFile()
    }

    @AfterTest
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `an audible track`() = assertParity(Segment.Tone(frames = 5 * RATE + 17, amplitude = 9_000.0))

    @Test
    fun `leading silence under the timeout`() = assertParity(
        Segment.Silence(frames = 2 * RATE + 123),
        Segment.Tone(frames = 3 * RATE, amplitude = 6_000.0),
    )

    @Test
    fun `mid-track gaps are zero-filled`() = assertParity(
        Segment.Tone(frames = RATE, amplitude = 12_000.0),
        Segment.Silence(frames = 3 * RATE + 777),
        Segment.Tone(frames = RATE + 55, amplitude = 3_000.0),
        Segment.Silence(frames = 1_000),
        Segment.Tone(frames = 2 * RATE, amplitude = 5_000.0),
    )

    @Test
    fun `trailing silence is trimmed`() = assertParity(
        Segment.Tone(frames = 2 * RATE + 1_000, amplitude = 8_000.0),
        Segment.Silence(frames = 7 * RATE),
        Segment.Tone(frames = RATE, amplitude = 8_000.0),
    )

    @Test
    fun `an all-silent track fails with the no-audio message`() = assertParity(Segment.Silence(frames = 8 * RATE))

    @Test
    fun `held silence then a clean stop fails with the no-audio message`() =
        assertParity(Segment.Silence(frames = 1), expectedError = NO_AUDIO_ERROR_MESSAGE)

    @Test
    fun `an emulator error ends the render`() = assertParity(
        Segment.Tone(frames = 2 * RATE, amplitude = 8_000.0),
        error = "core exploded",
    )

    @Test
    fun `the track's length budget ends the render mid-tone`() = assertParity(
        Segment.Tone(frames = 20 * RATE, amplitude = 7_000.0),
        lengthMs = 4_321L,
    )

    @Test
    fun `a rejected load fails the same`() = assertParity(
        Segment.Tone(frames = RATE, amplitude = 7_000.0),
        loadError = "Wrong file type",
    )

    @Test
    fun `randomised tracks`() {
        val random = Random(SEED)
        repeat(RANDOM_TRACKS) {
            val segments = List(random.nextInt(1, 8)) {
                if (random.nextBoolean()) {
                    Segment.Tone(frames = random.nextInt(1, 3 * RATE), amplitude = random.nextDouble(200.0, 20_000.0))
                } else {
                    Segment.Silence(frames = random.nextInt(1, 7 * RATE))
                }
            }
            assertParity(*segments.toTypedArray())
            tearDown()
            setUp()
        }
    }

    @Test
    fun `a loop is found at the same frame`() {
        val steps = assertSearchParity(lengthMs = 305_000L) { SyntheticEmulator(SEARCH_RATE, loopSeconds = 4) }
        assertIs<LoopDetection.Found>(steps.detection)
        assertEquals(210.0 * SEARCH_RATE, steps.answeredAtFrame.toDouble(), 4_096.0, "held back for an ending")
        assertTrue(steps.answeredAtFrame < steps.pcm.size / 2, "the render goes on after the answer")
    }

    @Test
    fun `a silent gap before the loop counts the same`() {
        val steps = assertSearchParity(lengthMs = 305_000L) {
            SyntheticEmulator(SEARCH_RATE, loopSeconds = 4, silentSeconds = 20..23)
        }
        assertIs<LoopDetection.Found>(steps.detection)
    }

    @Test
    fun `no loop in 5 minutes is answered at the same frame`() {
        val steps = assertSearchParity(lengthMs = 305_000L) {
            SyntheticEmulator(SEARCH_RATE, loopSeconds = null, silentSeconds = 200..203)
        }
        assertEquals(LoopDetection.NoLoop, steps.detection)
        assertTrue(steps.answeredAtFrame < steps.pcm.size / 2, "the render goes on after the answer")
    }

    @Test
    fun `a track that ends or falls silent ends at the same frame with a loop before that or without`() {
        for (endSecond in listOf(30, 100)) {
            val cores = listOf(
                { SyntheticEmulator(SEARCH_RATE, loopSeconds = 4, endFrame = endSecond.toLong() * SEARCH_RATE) },
                { SyntheticEmulator(SEARCH_RATE, loopSeconds = 4, silentSeconds = endSecond..300) },
            )
            for (core in cores) {
                val steps = assertSearchParity(lengthMs = 305_000L, core = core)
                steps.assertEndedAt(endSecond)
                assertEquals(steps.pcm.size / 2, steps.answeredAtFrame)
            }
        }
    }

    @Test
    fun `a track that holds its last level ends where that began, silent afterwards or not`() {
        for (silent in listOf(IntRange.EMPTY, 103..300)) {
            val steps = assertSearchParity(lengthMs = 305_000L) {
                SyntheticEmulator(SEARCH_RATE, loopSeconds = 4, silentSeconds = silent, heldSeconds = 100..300)
            }
            steps.assertEndedAt(100)
        }
    }

    private fun Transcript.assertEndedAt(second: Int) {
        // The last samples of the music may be under the silence threshold.
        val end = assertIs<LoopDetection.Ended>(detection)
        assertEquals(second.toDouble() * SEARCH_RATE, end.endFrame.toDouble(), 2.0)
    }

    @Test
    fun `a failure or a crash reports the same frames before and after the answer`() {
        for (throwsAtEnd in listOf(false, true)) {
            for (endSecond in listOf(30L, 60L)) {
                val steps = assertSearchParity {
                    SyntheticEmulator(
                        rate = SEARCH_RATE,
                        loopSeconds = 4,
                        // Ends inside a held gap, whose frames were rendered but never committed.
                        silentSeconds = (endSecond.toInt() - 2)..endSecond.toInt(),
                        endFrame = endSecond * SEARCH_RATE + 300,
                        error = "core exploded",
                        throwsAtEnd = throwsAtEnd,
                    )
                }
                if (endSecond == 30L) assertNull(steps.detection) else assertIs<LoopDetection.Found>(steps.detection)
                val message = if (throwsAtEnd) "Writer crash: core crashed" else "core exploded"
                assertEquals("failed: $message after ${endSecond * SEARCH_RATE + 300}", steps.end)
            }
        }
    }

    @Test
    fun `a long gap is searched over several steps, so that the worker can yield`() {
        val core = SyntheticEmulator(SEARCH_RATE, null, silentSeconds = 5..8, endFrame = 12L * SEARCH_RATE)
        core.loadTrack(trackOf(100_000L))
        val render = ChunkedRender(core, chunkFrames = 65_536, searchForLoop = true)
        var steps = 0
        while (!render.ended) {
            render.step()
            steps++
        }
        // The gap is 7 whole buffers: one is searched in the step that rendered what follows it.
        assertEquals(core.buffers + 6, steps)
    }

    // ---- harness ----

    /** What a searching render sent, however it was cut into chunks. */
    private class Transcript(
        val pcm: ShortArray,
        val detection: LoopDetection?,
        val answeredAtFrame: Int,
        val end: String,
    )

    private suspend fun transcriptOf(render: CommittedRender): Transcript {
        val pcm = java.io.ByteArrayOutputStream()
        val out = java.io.DataOutputStream(pcm)
        var frames = 0
        var detection: LoopDetection? = null
        var answeredAtFrame = -1
        while (true) {
            when (val step = render.next()) {
                is RenderStep.Chunk -> {
                    repeat(step.zeroFramesBefore.toInt() * 2) { out.writeShort(0) }
                    for (i in 0 until step.frames * 2) out.writeShort(step.pcm[i].toInt())
                    frames += step.zeroFramesBefore.toInt() + step.frames
                }

                is RenderStep.LoopSearched -> {
                    assertNull(detection, "one answer only")
                    detection = step.detection
                    answeredAtFrame = frames
                }

                is RenderStep.Finished, is RenderStep.Failed -> {
                    val samples = ShortArray(frames * 2)
                    java.nio.ByteBuffer.wrap(pcm.toByteArray()).asShortBuffer().get(samples)
                    return Transcript(samples, detection, answeredAtFrame, describe(step))
                }
            }
        }
    }

    private fun describe(end: RenderStep): String = when (end) {
        is RenderStep.Failed -> "failed: ${end.message} after ${end.framesRendered}"
        is RenderStep.Finished -> "finished: ${end.loudnessLufs} ${end.truePeakDbtp} ${end.trimmed}"
        else -> error("not an end: $end")
    }

    /** Compares both renders of [core] with a loop search on; returns the in-process one's steps. */
    private fun assertSearchParity(lengthMs: Long = 100_000L, core: () -> Emulator): Transcript {
        lateinit var inProcess: Transcript
        runTest {
            val stagingDir = workDir.absolutePath.toPath() / "search-staging"
            fileSystem.createDirectories(stagingDir)
            val staged = stagingDir / "main.bin"
            fileSystem.write(staged) { writeUtf8("x") }
            val source = EmulatorPcmSource(
                emulator = core(),
                track = trackOf(lengthMs),
                stagedFile = staged,
                stagingTrackDir = stagingDir,
                fileSystem = fileSystem,
                hatchet = BluntHatchet(),
                emulatorDispatcher = UnconfinedTestDispatcher(testScheduler),
                measureLoudness = false,
            )
            inProcess = transcriptOf(InProcessCommittedRender(source, searchForLoop = true))
            for (chunkFrames in CHUNK_SIZES) {
                val emulator = core().apply { loadTrack(trackOf(lengthMs)) }
                val worker = transcriptOf(WorkerShapedRender(emulator, chunkFrames, searchForLoop = true))
                assertEquals(inProcess.detection, worker.detection, "answer, chunkFrames=$chunkFrames")
                assertEquals(inProcess.answeredAtFrame, worker.answeredAtFrame, "answered at, chunkFrames=$chunkFrames")
                assertEquals(inProcess.end, worker.end, "end, chunkFrames=$chunkFrames")
                assertContentEquals(inProcess.pcm, worker.pcm, "audio, chunkFrames=$chunkFrames")
            }
        }
        return inProcess
    }

    /** The worker's render as the page sees it: its outputs mapped as WorkerCommittedRender maps them. */
    private class WorkerShapedRender(
        emulator: Emulator,
        chunkFrames: Int,
        private val searchForLoop: Boolean = false,
    ) : CommittedRender {
        private val chunked = ChunkedRender(emulator, chunkFrames, searchForLoop)
        private var crash: String? = null
        private val queued = ArrayDeque<ChunkedRender.Output>()
        override val sampleRate: Int = emulator.getSampleRateInternal()
        override val totalFrames: Long? = null

        override suspend fun next(): RenderStep {
            while (queued.isEmpty()) {
                crash?.let { return RenderStep.Failed("Writer crash: $it", chunked.framesRendered) }
                queued.addAll(stepOrCrash())
            }
            return when (val output = queued.removeFirst()) {
                is ChunkedRender.Output.Chunk -> RenderStep.Chunk(
                    zeroFramesBefore = output.zeroFramesBefore,
                    pcm = output.pcm,
                    frames = output.frames,
                    loudnessLufs = output.loudnessLufs,
                    truePeakDbtp = output.truePeakDbtp,
                )

                is ChunkedRender.Output.LoopSearched -> RenderStep.LoopSearched(output.detection)

                is ChunkedRender.Output.End -> RenderStep.ofEnd(
                    output.error,
                    output.loudnessLufs,
                    output.truePeakDbtp,
                    output.trimmed?.droppedFrames,
                    output.trimmed?.silentFromFrame,
                    chunked.framesRendered,
                )
            }
        }

        private fun stepOrCrash(): List<ChunkedRender.Output> = try {
            chunked.step()
        } catch (failure: IllegalStateException) {
            if (!searchForLoop) throw failure
            crash = failure.message
            chunked.takePendingAfterFailure()
        }

        override fun getDiagnostics(): String? = chunked.diagnostics

        override suspend fun close() = Unit
    }

    private data class CacheResult(
        val bytes: ByteArray?,
        val frames: Long,
        val lufs: Double,
        val truePeak: Double,
        val error: String?,
    )

    private fun assertParity(
        vararg segments: Segment,
        error: String? = null,
        loadError: String? = null,
        lengthMs: Long = 600_000L,
        expectedError: String? = null,
    ) = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val track = trackOf(lengthMs)
        val label = "${segments.joinToString()} error=$error loadError=$loadError"

        val inProcess = run {
            val dir = workDir.absolutePath.toPath() / "in-process"
            val stagingDir = dir / "staging"
            fileSystem.createDirectories(stagingDir)
            val staged = stagingDir / "main.bin"
            fileSystem.write(staged) { writeUtf8("x") }
            val source = EmulatorPcmSource(
                emulator = scriptedEmulator(segments, error, loadError),
                track = track,
                stagedFile = staged,
                stagingTrackDir = stagingDir,
                fileSystem = fileSystem,
                hatchet = BluntHatchet(),
                emulatorDispatcher = dispatcher,
                measureLoudness = false,
            )
            cache(dir, InProcessCommittedRender(source), dispatcher)
        }

        for (chunkFrames in CHUNK_SIZES) {
            val emulator = scriptedEmulator(segments, error, loadError)
            emulator.loadTrack(track)
            val render = WorkerShapedRender(emulator, chunkFrames)
            val worker = cache(workDir.absolutePath.toPath() / "worker-$chunkFrames", render, dispatcher)
            val where = "$label, chunkFrames=$chunkFrames"
            if (expectedError != null) {
                assertEquals(expectedError, inProcess.error, "expected outcome for $label")
            }
            assertEquals(inProcess.error, worker.error, "outcome for $where")
            assertEquals(inProcess.frames, worker.frames, "frame count for $where")
            assertEquals(inProcess.bytes == null, worker.bytes == null, "a cache file exists for $where")
            if (inProcess.bytes != null) {
                assertContentEquals(inProcess.bytes, worker.bytes, "cache file bytes for $where")
            }
            assertEquals(inProcess.lufs, worker.lufs, "integrated loudness for $where")
            assertEquals(inProcess.truePeak, worker.truePeak, "true peak for $where")
        }
    }

    /** Writes [render] through a [CachingPcmSource] into [dir]; returns the sealed file and outcome. */
    private suspend fun cache(dir: Path, render: CommittedRender, dispatcher: CoroutineDispatcher): CacheResult {
        fileSystem.createDirectories(dir)
        val writer = PcmCacheFile.openForWrite(
            fileSystem = fileSystem,
            cacheDir = dir,
            key = key,
            sampleRate = RATE,
            trackId = 1L,
            trackLengthMs = 0L,
        )
        val source = CachingPcmSource(
            render = render,
            writer = writer,
            fileSystem = fileSystem,
            track = trackOf(0L),
            key = key,
            hatchet = BluntHatchet(),
            dispatcher = dispatcher,
        )
        val error = source.getLastError()
        source.close()
        val reader = PcmCacheFile.openForRead(fileSystem, dir, key)
            ?: return CacheResult(null, 0L, source.loudnessLufs, source.truePeakDbtp, error)
        val frames = reader.totalFrames
        val header = reader.header
        reader.close()
        val file = fileSystem.list(dir).single { it.name.endsWith(".pcm") }
        val bytes = fileSystem.read(file) { readByteArray() }
        return CacheResult(bytes, frames, header.integratedLufs, header.truePeakDbtp, error)
    }

    private fun scriptedEmulator(segments: Array<out Segment>, error: String?, loadError: String?) =
        ScriptedEmulator(
            segments = segments.toList(),
            error = error,
            loadError = loadError,
            throwAfterFrames = null,
            rate = RATE,
            toneHz = TONE_HZ,
            extension = "bin",
        )

    private val key = parityKey()

    private fun trackOf(lengthMs: Long) = parityTrack(lengthMs)

    private companion object {
        const val RATE = 44_100
        const val SEARCH_RATE = 8_000
        const val TONE_HZ = 441.0
        const val RANDOM_TRACKS = 20
        const val SEED = 20_261_216

        /** Production (65536), the minimum (one buffer, so a gap can flush twice per buffer) and an odd size. */
        val CHUNK_SIZES = listOf(65_536, 4_096, 6_000)
    }
}
