package net.sigmabeta.chipbox.player.cache.real

import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.PcmCacheKey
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

    // ---- harness ----

    private sealed interface Segment {
        val frames: Int

        data class Tone(override val frames: Int, val amplitude: Double) : Segment

        data class Silence(override val frames: Int) : Segment
    }

    /** Scripted core output: the segments in order, then nothing (and [error], when set). */
    private class ScriptedEmulator(
        private val segments: List<Segment>,
        private val error: String?,
        private val loadError: String?,
    ) : Emulator() {
        private var segment = 0
        private var offset = 0
        private var phase = 0L
        private var lastError: String? = null

        override val supportedFileExtensions = listOf("bin")
        override fun loadNativeLib() = Unit
        override fun loadTrackInternal(path: String) {
            lastError = loadError
        }
        override fun teardownInternal() = Unit
        override fun getLastError(): String? = lastError
        override fun getSampleRateInternal(): Int = RATE
        override fun setTrackNumber(number: Int) = Unit

        override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int {
            var written = 0
            while (written < framesPerBuffer && segment < segments.size) {
                val current = segments[segment]
                val frames = minOf(framesPerBuffer - written, current.frames - offset)
                for (i in 0 until frames) {
                    val sample = when (current) {
                        is Segment.Tone -> tone(current.amplitude, phase)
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
            if (written == 0 && error != null) lastError = error
            return written
        }
    }

    /** The worker's render as the page sees it: its outputs mapped as WorkerCommittedRender maps them. */
    private class WorkerShapedRender(emulator: Emulator, chunkFrames: Int) : CommittedRender {
        private val chunked = ChunkedRender(emulator, chunkFrames)
        private val queued = ArrayDeque<ChunkedRender.Output>()
        override val sampleRate: Int = emulator.getSampleRateInternal()
        override val totalFrames: Long? = null

        override suspend fun next(): RenderStep {
            while (queued.isEmpty()) queued.addAll(chunked.step())
            return when (val output = queued.removeFirst()) {
                is ChunkedRender.Output.Chunk -> RenderStep.Chunk(
                    zeroFramesBefore = output.zeroFramesBefore,
                    pcm = output.pcm,
                    frames = output.frames,
                    loudnessLufs = output.loudnessLufs,
                    truePeakDbtp = output.truePeakDbtp,
                )

                is ChunkedRender.Output.End -> RenderStep.ofEnd(
                    output.error,
                    output.loudnessLufs,
                    output.truePeakDbtp,
                    output.trimmed?.droppedFrames,
                    output.trimmed?.silentFromFrame,
                )
            }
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
                emulator = ScriptedEmulator(segments.toList(), error, loadError),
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
            val emulator = ScriptedEmulator(segments.toList(), error, loadError)
            emulator.loadTrack(track)
            val render = WorkerShapedRender(emulator, chunkFrames)
            val worker = cache(workDir.absolutePath.toPath() / "worker-$chunkFrames", render, dispatcher)
            val where = "$label, chunkFrames=$chunkFrames"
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

    // A full-width hash: the header stores it padded to a fixed width, and a reader only accepts
    // a file whose stored hash equals the key's.
    private val key = PcmCacheKey(sourceHash = "0123456789abcdef", trackNumber = 0, renderVersion = 1)

    private fun trackOf(lengthMs: Long) = Track(
        id = 1L,
        path = "/library/parity.bin",
        source = "test",
        title = "Parity Track",
        trackLengthMs = lengthMs,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )

    private companion object {
        fun tone(amplitude: Double, phase: Long): Short =
            (amplitude * sin(2 * PI * TONE_HZ * phase / RATE)).toInt().toShort()

        const val RATE = 44_100
        const val TONE_HZ = 441.0
        const val RANDOM_TRACKS = 20
        const val SEED = 20_261_216

        /** Production (65536), the minimum (one buffer, so a gap can flush twice per buffer) and an odd size. */
        val CHUNK_SIZES = listOf(65_536, 4_096, 6_000)
    }
}
