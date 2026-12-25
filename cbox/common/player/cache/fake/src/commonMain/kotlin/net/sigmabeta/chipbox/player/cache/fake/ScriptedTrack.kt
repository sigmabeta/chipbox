package net.sigmabeta.chipbox.player.cache.fake

import kotlin.math.PI
import kotlin.math.sin
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.cache.PcmCacheKey
import net.sigmabeta.chipbox.player.cache.PcmTrackSource
import net.sigmabeta.chipbox.player.emulators.Emulator

/**
 * Shared fixture for the render/cache parity tests: scripted tone/silence segments played through
 * the in-process cache writer, the worker's chunked render and the page's worker client, so every
 * comparison uses the same input data.
 */
sealed interface Segment {
    val frames: Int

    data class Tone(override val frames: Int, val amplitude: Double) : Segment

    data class Silence(override val frames: Int) : Segment
}

/** One sample of a [Segment.Tone] at [phase], matching the scripted cores' sine output. */
fun scriptedToneSample(amplitude: Double, phase: Long, rate: Int, toneHz: Double): Short =
    (amplitude * sin(2 * PI * toneHz * phase / rate)).toInt().toShort()

/** Scripted [PcmTrackSource]: the segments in order (mono), then end of track or [error]. */
class ScriptedSource(
    private val segments: List<Segment>,
    private val error: String?,
    private val rate: Int,
    private val toneHz: Double,
) : PcmTrackSource {
    override val sampleRate: Int = rate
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
                    is Segment.Tone -> scriptedToneSample(current.amplitude, phase, rate, toneHz)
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

/** Scripted [Emulator]: the segments in order (anti-phase stereo), then nothing or [error]. */
class ScriptedEmulator(
    private val segments: List<Segment>,
    private val error: String?,
    private val loadError: String?,
    private val throwAfterFrames: Int?,
    private val rate: Int,
    private val toneHz: Double,
    private val extension: String,
) : Emulator() {
    private var segment = 0
    private var offset = 0
    private var phase = 0L
    private var lastError: String? = null

    override val supportedFileExtensions = listOf(extension)
    override fun loadNativeLib() = Unit
    override fun loadTrackInternal(path: String) {
        lastError = loadError
    }
    override fun teardownInternal() = Unit
    override fun getLastError(): String? = lastError
    override fun getSampleRateInternal(): Int = rate
    override fun setTrackNumber(number: Int) = Unit

    override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int {
        throwAfterFrames?.let { limit -> check(phase < limit) { "core crashed" } }
        var written = 0
        while (written < framesPerBuffer && segment < segments.size) {
            val current = segments[segment]
            val frames = minOf(framesPerBuffer - written, current.frames - offset)
            for (i in 0 until frames) {
                val sample = when (current) {
                    is Segment.Tone -> scriptedToneSample(current.amplitude, phase, rate, toneHz)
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

/** The parity track: id 1, test source, no fade, [lengthMs] long. */
fun parityTrack(
    lengthMs: Long,
    path: String = "/library/parity.bin",
    extension: String = "",
): Track = Track(
    id = 1L,
    path = path,
    source = "test",
    title = "Parity Track",
    trackLengthMs = lengthMs,
    trackNumber = 0,
    fadeLengthMs = 0L,
    game = null,
    artists = null,
    extension = extension,
    platform = Platform.OTHER,
)

// A full-width hash: the header stores it padded to a fixed width, and a reader only accepts
// a file whose stored hash equals the key's.
fun parityKey(): PcmCacheKey = PcmCacheKey(sourceHash = "0123456789abcdef", trackNumber = 0, renderVersion = 1)
