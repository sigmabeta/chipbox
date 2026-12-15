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
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.PcmCacheKey
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.common.EbuR128
import net.sigmabeta.chipbox.player.common.NO_AUDIO_ERROR_MESSAGE
import net.sigmabeta.chipbox.player.common.SilenceDecision
import net.sigmabeta.chipbox.player.common.SilenceTracker
import net.sigmabeta.sage.logging.BluntHatchet
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath

/**
 * Proves the in-process render-ahead path writes exactly what it wrote before the commit rule was
 * extracted into `RenderCommitGate`: [referenceWriterLoop] is the cache writer's loop as it was
 * (silence rule, BS.1770 measurement and appends inline), and each scenario renders the same
 * scripted emulator output through it and through [CachingPcmSource], then compares the committed
 * PCM, the stored loudness and the outcome.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class CachingPcmSourceParityTest {

    private val fileSystem = FileSystem.SYSTEM
    private lateinit var workDir: File
    private lateinit var cacheDir: Path

    @BeforeTest
    fun setUp() {
        workDir = Files.createTempDirectory("caching-parity-").toFile()
        cacheDir = workDir.absolutePath.toPath()
    }

    @AfterTest
    fun tearDown() {
        workDir.deleteRecursively()
    }

    @Test
    fun `an audible track is committed and measured the same`() = assertParity(
        Segment.Tone(frames = 3 * RATE, amplitude = 9_000.0),
    )

    @Test
    fun `leading silence under the timeout is kept the same`() = assertParity(
        Segment.Silence(frames = 2 * RATE + 123),
        Segment.Tone(frames = 2 * RATE, amplitude = 6_000.0),
    )

    @Test
    fun `a mid-track gap is zero-filled the same`() = assertParity(
        Segment.Tone(frames = RATE, amplitude = 12_000.0),
        Segment.Silence(frames = 3 * RATE + 777),
        Segment.Tone(frames = RATE + 55, amplitude = 3_000.0),
    )

    @Test
    fun `trailing silence is trimmed the same`() = assertParity(
        Segment.Tone(frames = 2 * RATE + 1_000, amplitude = 8_000.0),
        Segment.Silence(frames = 7 * RATE),
        Segment.Tone(frames = RATE, amplitude = 8_000.0),
    )

    @Test
    fun `an all-silent track fails with the no-audio message the same`() = assertParity(
        Segment.Silence(frames = 8 * RATE),
    )

    @Test
    fun `an emulator error ends the render the same`() = assertParity(
        Segment.Tone(frames = 2 * RATE, amplitude = 8_000.0),
        error = "core exploded",
    )

    @Test
    fun `randomised tracks are committed and measured the same`() {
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

    /** Scripted emulator output: the segments in order, then end of track (or [error]). */
    private class ScriptedSource(
        private val segments: List<Segment>,
        private val error: String?,
    ) : PcmTrackSource {
        override val sampleRate: Int = RATE
        override val totalFrames: Long? = null
        private var segment = 0
        private var offset = 0
        private var phase = 0L
        private var over = false
        private var lastError: String? = null

        override val isOver: Boolean get() = over

        override suspend fun readFrames(buffer: ShortArray): Int {
            var written = 0
            val capacity = buffer.size / 2
            while (written < capacity && segment < segments.size) {
                val current = segments[segment]
                val frames = minOf(capacity - written, current.frames - offset)
                for (i in 0 until frames) {
                    val sample = when (current) {
                        is Segment.Tone -> (current.amplitude * sin(2 * PI * TONE_HZ * phase / RATE)).toInt().toShort()
                        is Segment.Silence -> 0
                    }
                    phase++
                    buffer[(written + i) * 2] = sample
                    buffer[(written + i) * 2 + 1] = sample
                }
                written += frames
                offset += frames
                if (offset == current.frames) {
                    segment++
                    offset = 0
                }
            }
            if (written == 0) {
                if (error != null) lastError = error else over = true
            }
            return written
        }

        override suspend fun seek(framePosition: Long) = throw UnsupportedOperationException()

        override fun getLastError(): String? = lastError

        override suspend fun close() = Unit
    }

    private data class Outcome(val pcm: List<Short>, val lufs: Double, val truePeak: Double, val error: String?)

    /** The cache writer's loop as it was before the extraction, writing into memory. */
    @Suppress("LoopWithTooManyJumpStatements") // Kept as the original loop was written.
    private suspend fun referenceWriterLoop(source: PcmTrackSource): Outcome {
        val pcm = ArrayList<Short>()
        val scratch = ShortArray(WRITER_BUFFER_FRAMES * 2)
        val silenceTracker = SilenceTracker(source.sampleRate)
        val measurer = EbuR128(source.sampleRate)
        var measuredLufs = Double.NaN
        var measuredTruePeakDbtp = Double.NEGATIVE_INFINITY
        var writerError: String? = null
        while (true) {
            val framesGenerated = source.readFrames(scratch)
            if (framesGenerated <= 0) {
                if (source.isOver) break
                val emuError = source.getLastError()
                if (emuError != null) {
                    writerError = emuError
                    break
                }
                break
            }
            when (val decision = silenceTracker.onBuffer(scratch, framesGenerated)) {
                is SilenceDecision.KeepPending -> Unit

                is SilenceDecision.NoAudio -> {
                    writerError = NO_AUDIO_ERROR_MESSAGE
                    break
                }

                is SilenceDecision.Ended -> break

                is SilenceDecision.Audible -> {
                    repeat((decision.pendingSilentFrames * 2).toInt()) { pcm.add(0) }
                    measurer.process(scratch, framesGenerated)
                    measuredLufs = measurer.integratedLoudness()
                    measuredTruePeakDbtp = measurer.truePeakDbtp()
                    for (i in 0 until framesGenerated * 2) pcm.add(scratch[i])
                }
            }
        }
        return Outcome(if (writerError == null) pcm else emptyList(), measuredLufs, measuredTruePeakDbtp, writerError)
    }

    private fun assertParity(vararg segments: Segment, error: String? = null) = runTest {
        val expected = referenceWriterLoop(ScriptedSource(segments.toList(), error))

        val writer = PcmCacheFile.openForWrite(
            fileSystem = fileSystem,
            cacheDir = cacheDir,
            key = key,
            sampleRate = RATE,
            trackId = 1L,
            trackLengthMs = 0L,
        )
        val source = CachingPcmSource(
            emulatorSource = ScriptedSource(segments.toList(), error),
            writer = writer,
            fileSystem = fileSystem,
            track = track,
            key = key,
            hatchet = BluntHatchet(),
            dispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val actualError = source.getLastError()
        source.close()

        val reader = PcmCacheFile.openForRead(fileSystem, cacheDir, key)
        val actual = if (reader == null) {
            Outcome(emptyList(), source.loudnessLufs, source.truePeakDbtp, actualError)
        } else {
            val shorts = ShortArray((reader.totalFrames * 2).toInt())
            reader.readFrames(shorts, 0L)
            val header = reader.header
            reader.close()
            Outcome(shorts.toList(), header.integratedLufs, header.truePeakDbtp, actualError)
        }

        val label = segments.joinToString()
        assertEquals(expected.error, actual.error, "outcome for $label")
        assertContentEquals(expected.pcm, actual.pcm, "committed PCM for $label")
        assertEquals(expected.lufs, actual.lufs, "integrated loudness for $label")
        assertEquals(expected.truePeak, actual.truePeak, "true peak for $label")
    }

    // A full-width hash: the header stores it padded to a fixed width, and a reader only accepts
    // a file whose stored hash equals the key's.
    private val key = PcmCacheKey(sourceHash = "0123456789abcdef", trackNumber = 0, renderVersion = 1)

    private val track = Track(
        id = 1L,
        path = "/library/parity.psf",
        source = "test",
        title = "Parity Track",
        trackLengthMs = 0L,
        trackNumber = 0,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        platform = Platform.OTHER,
    )

    private companion object {
        const val RATE = 48_000
        const val TONE_HZ = 441.0
        const val WRITER_BUFFER_FRAMES = 4096
        const val RANDOM_TRACKS = 25
        const val SEED = 20_261_215
    }
}
