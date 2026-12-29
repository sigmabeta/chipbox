package net.sigmabeta.chipbox.player.director.real

import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import net.sigmabeta.chipbox.contentsource.ContentSource
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.buffer.real.RealBufferManager
import net.sigmabeta.chipbox.player.cache.real.CommittedRender
import net.sigmabeta.chipbox.player.cache.real.InProcessRenderLauncher
import net.sigmabeta.chipbox.player.cache.real.LiveRenderLauncher
import net.sigmabeta.chipbox.player.cache.real.RenderStep
import net.sigmabeta.chipbox.player.common.LoopDetection
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.player.generator.Generator
import net.sigmabeta.chipbox.player.generator.real.RealGenerator
import net.sigmabeta.chipbox.player.speaker.BaseSpeaker
import net.sigmabeta.sage.logging.BluntHatchet
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toOkioPath

/** One buffer lasts exactly this long at [RATE]. */
internal const val BUFFER_MS = 125L
internal const val RATE = 16_384
internal const val FADE_MS = 6_000L
internal const val SAMPLE_STEP = 64

/** The amplitude [ScriptedRender] plays at. */
internal const val LOUD: Short = 10_000

/**
 * The director over the real generator, cache, buffers and consume loop, in virtual time. Track 1 has a
 * made-up length, so its first render is searched for a loop; tracks 2 and up have a real one of 10 s.
 *
 * [seekTakes] is how long the director hears nothing back from a seek in the generator, which goes on rendering.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class LoopSearchRig(
    private val scope: TestScope,
    core: Emulator = SilentCore,
    launcher: LiveRenderLauncher = ScriptedLauncher(),
    seekTakes: Duration = Duration.ZERO,
) {
    private val workDir = Files.createTempDirectory("live-length-").toFile()
    private val dispatcher = StandardTestDispatcher(scope.testScheduler)
    private val buffers = RealBufferManager(BluntHatchet())
    private val stored = mutableMapOf(
        1L to trackOf(1L, DEFAULT_LENGTH_MS).copy(
            extension = "psf",
            fadeLengthMs = FADE_MS,
            lengthSource = TrackLengthSource.DEFAULT,
            fileStamp = "10-20",
        ),
        2L to trackOf(2L, 10_000L).copy(extension = "psf", lengthSource = TrackLengthSource.FILE),
    )
    private val library = ScriptedLibrary().apply { onGetTrack = { stored[it] } }

    /** What was saved for track 1, in order. */
    val saves = mutableListOf<Long?>()

    /** Runs before a track's file is read, and can fail that. */
    var beforeOpen: suspend () -> Unit = {}

    val speaker = TimedSpeaker(buffers, dispatcher)

    private val generator = RealGenerator(
        repository = library,
        contentSourceRegistry = ContentSourceRegistry(setOf(PathAsContent { beforeOpen() })),
        bufferManager = buffers,
        emulators = listOf(core),
        stagingDir = workDir.toOkioPath() / "staging",
        pcmCacheDir = workDir.toOkioPath() / "pcm",
        fileSystem = FileSystem.SYSTEM,
        hatchet = BluntHatchet(),
        dispatcher = dispatcher,
        renderLauncher = launcher,
        loopSearchStore = { track, version, lengthMs ->
            saves += lengthMs
            stored[track.id] = track.copy(
                trackLengthMs = lengthMs ?: DEFAULT_LENGTH_MS,
                lengthSource = if (lengthMs == null) TrackLengthSource.DEFAULT else TrackLengthSource.DETECTED,
                loopDetectorVersion = version,
            )
            true
        },
    )

    val harness = DirectorHarness(
        scope,
        library = library,
        queueingDispatcher = dispatcher,
        wrapGenerator = {
            object : Generator by generator {
                override suspend fun seekOrRestart(positionMs: Long, chosenLengthMs: Long?): Long? =
                    generator.seekOrRestart(positionMs, chosenLengthMs).also { delay(seekTakes) }
            }
        },
        wrapSpeaker = { speaker },
    )

    /** The id and length of each track shown, in order. */
    val shown = mutableListOf<Pair<Long, Long>>()

    init {
        scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) {
            harness.director.metadataState().collect { if (it != null) shown += it.id to it.trackLengthMs }
        }
        // A track's length is in the library already when it was found on an earlier play.
        scope.runCurrent()
    }

    fun libraryLength(lengthMs: Long) {
        stored[1L] = stored.getValue(1L).copy(
            trackLengthMs = lengthMs,
            lengthSource = TrackLengthSource.DETECTED,
            loopDetectorVersion = Int.MAX_VALUE,
        )
    }

    fun request(request: SessionRequest) {
        harness.request(request)
        scope.runCurrent()
    }

    fun play(vararg ids: Long) = request(SessionRequest.Start(setlistSession(ids.toList())))

    suspend fun seek(to: Duration) = request(SessionRequest.Seek(to.inWholeMilliseconds))

    /** Lets playback run for [time]. */
    suspend fun run(time: Duration) {
        delay(time)
        scope.runCurrent()
    }

    fun release() {
        harness.release()
        generator.release()
        speaker.release()
        workDir.deleteRecursively()
    }
}

/** The real consume loop over an output that takes as long as its audio lasts. */
internal class TimedSpeaker(
    buffers: ConsumerBufferManager,
    dispatcher: CoroutineDispatcher,
) : BaseSpeaker(buffers, BluntHatchet(), dispatcher) {
    /** What was played: the start of a buffer in its track, where it was to fade, and with the fade applied one
     *  sample of every [SAMPLE_STEP] frames. */
    class Played(val trackId: Long, val startMs: Long, val fadeStartMs: Long, val samples: ShortArray)

    val played = mutableListOf<Played>()
    private var positionMs = 0L

    /** Always off, whatever the setting, so that the end of a track is the only fade there is. */
    override fun setFadeInEnabled(enabled: Boolean) = super.setFadeInEnabled(false)

    override fun onAudioReceived(audio: AudioBuffer) {
        val startMs = audio.frameIndex * 1_000L / RATE
        val samples = ShortArray(audio.data.size / 2 / SAMPLE_STEP) { audio.data[it * SAMPLE_STEP * 2] }
        played += Played(audio.trackId, startMs, audio.fadeStartMs, samples)
        positionMs = startMs
    }

    override suspend fun awaitSinkCapacity() = delay(BUFFER_MS.milliseconds)

    override fun readSinkPositionMs(): Long = positionMs

    override fun teardown() {
        positionMs = 0L
    }
}

/** Renders track 1 as [first] says, and every other track, or a later render, whole but for the last
 *  [silentSeconds], which are silent and so not rendered. */
internal class ScriptedLauncher(
    val first: ScriptedRender = ScriptedRender(),
    private val silentSeconds: Int = 0,
) : LiveRenderLauncher {
    override val searchesForLoops = true

    override suspend fun prepare(emulator: Emulator) = Unit

    override suspend fun start(emulator: Emulator, track: Track, stagedFile: Path, stagingTrackDir: Path) =
        ScriptedRender().apply {
            audio(untilSecond = ((track.trackLengthMs + track.fadeLengthMs) / 1_000L).toInt() - silentSeconds)
            send(RenderStep.Finished(Double.NaN, Double.NEGATIVE_INFINITY))
        }

    override suspend fun start(
        emulator: Emulator,
        track: Track,
        stagedFile: Path,
        stagingTrackDir: Path,
        searchForLoop: Boolean,
    ): CommittedRender = if (searchForLoop) first else start(emulator, track, stagedFile, stagingTrackDir)
}

private val LOUD_SECOND = ShortArray(2 * RATE) { LOUD }

/** A render at a constant amplitude that goes on when the test says so. */
internal class ScriptedRender : CommittedRender {
    private val steps = Channel<RenderStep>(Channel.UNLIMITED)
    private var second = 0
    private var silentFrames = 0L
    override val sampleRate = RATE
    override val totalFrames: Long? = null

    /** The first [seconds] are silent. */
    fun silentStart(seconds: Int) {
        second = seconds
        silentFrames = seconds.toLong() * RATE
    }

    fun audio(untilSecond: Int) {
        while (second < untilSecond) {
            second++
            // Without a measured loudness the speaker leaves the level alone.
            send(RenderStep.Chunk(silentFrames, LOUD_SECOND, RATE, Double.NaN, Double.NEGATIVE_INFINITY))
            silentFrames = 0L
        }
    }

    fun answer(detection: LoopDetection) = send(RenderStep.LoopSearched(detection))

    fun send(step: RenderStep) = check(steps.trySend(step).isSuccess)

    override suspend fun next(): RenderStep = steps.receive()

    override fun getDiagnostics(): String? = null

    override suspend fun close() = Unit
}

/** The real in-process render and detector, held back after [holdAt] of audio until [goOn]. */
internal class HeldLauncher(
    private val holdAt: Duration,
    private val inProcess: InProcessRenderLauncher =
        InProcessRenderLauncher(FileSystem.SYSTEM, BluntHatchet(), Dispatchers.Unconfined),
) : LiveRenderLauncher by inProcess {
    val goOn = CompletableDeferred<Unit>()

    override suspend fun start(
        emulator: Emulator,
        track: Track,
        stagedFile: Path,
        stagingTrackDir: Path,
        searchForLoop: Boolean,
    ): CommittedRender {
        val render = inProcess.start(emulator, track, stagedFile, stagingTrackDir, searchForLoop)
        return object : CommittedRender by render {
            private var frames = 0L

            override suspend fun next(): RenderStep {
                if (frames >= holdAt.inWholeSeconds * RATE) goOn.await()
                return render.next().also { if (it is RenderStep.Chunk) frames += it.frames }
            }
        }
    }
}

/** Never plays: [ScriptedLauncher] renders in its place. */
internal object SilentCore : TestCore() {
    override fun sampleAt(frame: Long): Short = 0
}

/** Random tones, an eighth of a second each: 2 s of intro, then a loop of 4 s. */
internal class LoopingCore : TestCore() {
    private val tones = Random(7).let { random ->
        List(6 * TONES_PER_SECOND) {
            (100.0 + random.nextDouble() * 3_000.0) to (4_000.0 + random.nextDouble() * 12_000.0)
        }
    }

    override fun sampleAt(frame: Long): Short {
        val at = if (frame < 2L * RATE) frame else 2L * RATE + (frame - 2L * RATE) % (4L * RATE)
        val (hz, amplitude) = tones[(at * TONES_PER_SECOND / RATE).toInt()]
        return (amplitude * sin(2 * PI * hz * at / RATE)).toInt().toShort()
    }

    private companion object {
        const val TONES_PER_SECOND = 8
    }
}

internal abstract class TestCore : Emulator() {
    private var frame = 0L

    protected abstract fun sampleAt(frame: Long): Short

    override val supportedFileExtensions = listOf("psf")

    override fun loadNativeLib() = Unit

    override fun loadTrackInternal(path: String) {
        frame = 0L
    }

    override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int {
        for (i in 0 until framesPerBuffer) {
            val sample = sampleAt(frame++)
            buffer[i * 2] = sample
            buffer[i * 2 + 1] = sample
        }
        return framesPerBuffer
    }

    override fun teardownInternal() = Unit

    override fun getLastError(): String? = null

    override fun getSampleRateInternal() = RATE
}

private class PathAsContent(private val beforeOpen: suspend () -> Unit) : ContentSource {
    override val sourceId = "test"
    override suspend fun openBytes(identifier: String): ByteArray {
        beforeOpen()
        return identifier.encodeToByteArray()
    }
}

internal val Int.s: Duration get() = seconds
