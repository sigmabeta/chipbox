@file:OptIn(ExperimentalCoroutinesApi::class)

package net.sigmabeta.chipbox.player.speaker.real

import kotlin.math.roundToInt
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.resampler.Resampler
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.sage.audio.output.AudioOutput
import net.sigmabeta.sage.audio.output.AudioOutputError
import net.sigmabeta.sage.audio.output.AudioOutputErrorListener
import net.sigmabeta.sage.audio.output.AudioPerformanceMode
import net.sigmabeta.sage.audio.output.AudioRenderer
import net.sigmabeta.sage.audio.output.AudioSharingMode
import net.sigmabeta.sage.audio.output.AudioStreamFacts
import net.sigmabeta.sage.audio.output.AudioStreamOptions
import net.sigmabeta.sage.testing.RecordingHatchet

internal const val BUFFER_FRAMES = 500
internal const val BURST = 100
internal const val RING_FRAMES = 400
internal const val DEVICE_FRAMES = 200

internal const val TICK_MS = 10L
internal const val FRAMES_PER_TICK = 100

/** The queue is empty and the output still plays, in every test that uses it. */
internal const val MID_TAIL_MS = 60L

/** One buffer has left the speaker's queue, and the output still plays it. Between two ticks. */
internal const val IN_GAP_MS = 42L

/** Longer than all that a test queues takes to play. */
internal const val SETTLE_MS = 1_000L

/** Longer than the speaker waits for an output. */
internal const val LONG_PAUSE_MS = 10_000L
internal const val GIVE_UP_MS = 3_100L

/** How long a write waits, in real time, for an output that takes nothing. */
internal const val STALL_MS = 300L
internal const val SHORT_STALL_MS = 50L

/**
 * An [AudioOutputSpeaker] that runs its real consume loop in virtual time over a [PipeOutput], fed by [queue].
 */
internal class Rig(
    scope: TestScope,
    stopWhenDry: Boolean = false,
    resampler: Resampler? = null,
    countsFlushed: Boolean = false,
    // Room for everything a test queues, so that no write waits in real time.
    ringFrames: Int = 16_384,
    writeStallMs: Long = 2_000L,
    tickMs: Long = TICK_MS,
    framesPerTick: Int = FRAMES_PER_TICK,
    /** Of the outputs that are built from now on. */
    var burst: Int = BURST,
    // Whether the device takes its first audio while the speaker still waits for the start, as Android's does.
    fillsDeviceOnStart: Boolean = false,
    // The most frames that the speaker collects before a start.
    startFillFrames: Int = 0,
) {
    private val buffers = QueuedBuffers()

    val outputs = mutableListOf<PipeOutput>()
    val events = mutableListOf<SpeakerEvent>()
    val hatchet = RecordingHatchet()
    val silence get() = speaker.debugInfo().value.outputSilence
    val silenceLines get() = hatchet.formatted.filter { "in the music" in it }
    val dryCount get() = events.count { it is SpeakerEvent.Buffering }

    /** Called with each new output, before it is started. */
    var onOpen: (PipeOutput) -> Unit = {}

    /** Stop the speaker on an error, as the director does. */
    var stopOnError = false
    val queuedCount get() = buffers.count

    /** Called once, when the consume loop next takes a buffer that was waiting, before it gets it. */
    var onNextTake: (() -> Unit)? by buffers::onNextTake

    private var nextSample = 1
    private var nextFrame = 0L
    private var lastTrackId = 0L

    val speaker = AudioOutputSpeaker(
        bufferManager = buffers,
        hatchet = hatchet,
        resampler = resampler,
        outputSampleRateHz = 48_000,
        outputOptions = AudioStreamOptions(channelCount = AudioStreamOptions.STEREO),
        outputFactory = { rate, _, renderer ->
            PipeOutput(rate, renderer, countsFlushed, burst, fillsDeviceOnStart).also {
                outputs += it
                onOpen(it)
            }
        },
        dispatcher = StandardTestDispatcher(scope.testScheduler),
        ringCapacityFrames = ringFrames,
        maxStartFillFrames = startFillFrames,
        writeStallTimeoutNanos = writeStallMs * 1_000_000,
        timeSource = scope.testScheduler.timeSource,
    )

    init {
        // Samples are compared as they were queued.
        speaker.setFadeInEnabled(false)
        scope.backgroundScope.launch {
            while (true) {
                delay(tickMs)
                outputs.forEach { it.play(framesPerTick) }
            }
        }
        val unconfined = UnconfinedTestDispatcher(scope.testScheduler)
        scope.backgroundScope.launch(unconfined) {
            speaker.events().collect { event ->
                events += event
                // As the director does when the last track has been played out.
                val isDone = stopWhenDry && event is SpeakerEvent.Buffering
                if (isDone || (stopOnError && event is SpeakerEvent.Error)) scope.launch { speaker.stop() }
            }
        }
    }

    /** Queues [buffers] buffers and returns their left samples, each unlike any other and never silent. */
    fun queue(buffers: Int, trackId: Long = 1L, rate: Int = 44_100, frames: Int = BUFFER_FRAMES): List<Int> {
        if (trackId != lastTrackId) nextFrame = 0L
        lastTrackId = trackId
        return List(buffers) {
            val samples = List(frames) { nextSample++ % Short.MAX_VALUE + 1 }
            this.buffers.queue(buffer(samples, rate))
            samples
        }.flatten()
    }

    /** Hands the speaker a buffer at once, as when the consume loop runs beside the render thread. */
    fun deliver() = speaker.onAudioReceived(buffer(List(BUFFER_FRAMES) { 1 }, rate = 44_100))

    private fun buffer(samples: List<Int>, rate: Int) = AudioBuffer(
        trackId = lastTrackId,
        sampleRate = rate,
        frameIndex = nextFrame,
        data = ShortArray(samples.size * 2) { samples[it / 2].toShort() },
        fadeStartMs = 60_000L,
        fadeLengthMs = 0L,
    ).also { nextFrame += samples.size }
}

/**
 * Keeps four bursts ([RING_FRAMES] frames) rendered ahead of a device that holds two more ([DEVICE_FRAMES]), as
 * SAGE's Android output does: a flush drops the first and not the second, and the frames dropped don't count as
 * played unless [countsFlushed], as on a desktop line. It renders nothing in a pause, and fills up when resumed.
 * Once its stream has failed it stays started, but neither plays nor renders until it is stopped and started again.
 */
internal class PipeOutput(
    override val sampleRate: Int,
    private val renderer: AudioRenderer,
    private val countsFlushed: Boolean,
    private val burst: Int = BURST,
    private val fillsDeviceOnStart: Boolean = false,
) : AudioOutput {
    private val ringFrames = burst * RING_FRAMES / BURST
    private val deviceFrames = burst * DEVICE_FRAMES / BURST

    /** The left sample of every frame played, silence included. */
    val heard = mutableListOf<Int>()
    val music get() = heard.filter { it != 0 }

    var isStarted = false
        private set
    var isStuck = false

    /** The stream failed, whether or not the listener was told yet. */
    private var isDead = false

    override var framesPlayed = 0L

    var underrunFrames: Long? = 0L

    /** Every frame rendered into the open stream, if it was never flushed. */
    val renderedFrames get() = heard.size + ring.size + device.size

    /** Frames of silence rendered, whether the speaker wrote them or left them out. */
    var silentFrames = 0
        private set

    /** Called by a [start], before and after the first fill. */
    var onStarting: () -> Unit = {}
    var onStarted: () -> Unit = {}

    /** Whether the platform refuses to open a stream, from now on. */
    var refusesToStart = false

    /** The frames that renders returned too few, but for the first fill, as SAGE counts them. */
    var shortFrames = 0L
        private set

    override val streamFacts get() = AudioStreamFacts(
        performanceMode = AudioPerformanceMode.None,
        sharingMode = AudioSharingMode.Shared,
        framesPerBurst = burst,
        latencyMillis = null,
        channelCount = 2,
        shortfallFrames = if (isStarted) shortFrames else 0L,
        underrunFrames = if (isStarted) underrunFrames else null,
    )

    var isPaused = false
        private set

    /** How many frames a [pause] still plays before it takes effect, with none rendered in their place. */
    var framesPlayedIntoPause = 0

    private var listener: AudioOutputErrorListener? = null
    private val ring = ArrayDeque<Int>()
    private val device = ArrayDeque<Int>()

    fun play(frames: Int) {
        if (!isStarted || isPaused) return
        if (isStuck || isDead) return
        fillDevice()
        repeat(frames) {
            heard += device.removeFirst()
            fillDevice()
        }
        framesPlayed += frames
    }

    /** The device goes away. Nobody is told before [disconnect]. */
    fun unplug() {
        isDead = true
    }

    fun disconnect() = die(AudioOutputError.Kind.Disconnected, "unplugged")

    fun fail() = die(AudioOutputError.Kind.StreamFailed, "boom")

    private fun die(kind: AudioOutputError.Kind, message: String) {
        isDead = true
        checkNotNull(listener).onError(AudioOutputError(kind, message))
    }

    private fun fillDevice() {
        while (device.size < deviceFrames) {
            device += ring.removeFirst()
            renderAhead()
        }
    }

    private fun renderAhead() {
        if (isDead) return
        while (ring.size + burst <= ringFrames) {
            val window = FloatArray(burst * 2)
            val rendered = renderer.render(window, burst)
            shortFrames += burst - rendered
            repeat(burst) { frame ->
                ring += if (frame < rendered) (window[frame * 2] * PcmRing.PCM_FULL_SCALE).roundToInt() else 0
                if (ring.last() == 0) silentFrames++
            }
        }
    }

    override fun start() {
        if (isStarted) return
        check(!refusesToStart) { "no device" }
        onStarting()
        isStarted = true
        renderAhead()
        if (fillsDeviceOnStart) fillDevice()
        onStarted()
        shortFrames = 0L
        underrunFrames = 0L
    }

    override fun stop() {
        isStarted = false
        isPaused = false
        isDead = false
        ring.clear()
        device.clear()
    }

    override fun pause() {
        if (!isStarted || isPaused) return
        isPaused = true
        if (isDead) return
        repeat(framesPlayedIntoPause) {
            device += ring.removeFirst()
            heard += device.removeFirst()
        }
        framesPlayed += framesPlayedIntoPause
    }

    override fun resume() {
        if (!isPaused) return
        isPaused = false
        renderAhead()
        if (fillsDeviceOnStart) fillDevice()
    }

    override fun flush() {
        if (!isStarted) return
        if (countsFlushed) framesPlayed += ring.size
        ring.clear()
        if (!isPaused) renderAhead()
    }

    override fun setErrorListener(listener: AudioOutputErrorListener?) {
        this.listener = listener
    }
}

/** Hands every frame through, whatever the rates, and says it converted. */
internal class CopyingResampler : Resampler {
    override fun process(
        input: ShortArray,
        inputFrames: Int,
        inputRate: Int,
        outputRate: Int,
        output: ShortArray,
    ): Int {
        input.copyInto(output, endIndex = inputFrames * 2)
        return inputFrames
    }

    override fun maxOutputFrames(inputFrames: Int, inputRate: Int, outputRate: Int): Int = inputFrames

    override fun reset() = Unit
}

private class QueuedBuffers : ConsumerBufferManager {
    private val full = Channel<AudioBuffer>(Channel.UNLIMITED)

    var count = 0
        private set

    fun queue(buffer: AudioBuffer) {
        check(full.trySend(buffer).isSuccess)
        count++
    }

    var onNextTake: (() -> Unit)? = null

    override fun checkForNextAudioBuffer(): AudioBuffer? = full.tryReceive().getOrNull()?.also {
        count--
        val callback = onNextTake
        onNextTake = null
        callback?.invoke()
    }

    override suspend fun waitForNextAudioBuffer(): AudioBuffer = full.receive().also { count-- }

    override suspend fun recycleShortArray(data: ShortArray) = Unit

    override suspend fun drain() {
        while (full.tryReceive().isSuccess) count--
    }
}
