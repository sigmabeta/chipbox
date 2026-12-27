package net.sigmabeta.chipbox.player.cache.fake

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import net.sigmabeta.chipbox.player.emulators.Emulator

/**
 * Endless audio for the loop detector: random tones, an eighth of a second each, at [rate] Hz. After a
 * 2 s intro they repeat every [loopSeconds], or never (within 400 s) when it is null.
 */
class SyntheticMusic(private val rate: Int, private val loopSeconds: Int?) {
    private val tones = Random(SEED).let { random ->
        List(LONGEST_SECONDS * TONES_PER_SECOND) {
            (MIN_HZ + random.nextDouble() * HZ_RANGE) to (MIN_AMPLITUDE + random.nextDouble() * AMPLITUDE_RANGE)
        }
    }

    fun sampleAt(frame: Long, gain: Double = 1.0): Short {
        val intro = 2L * rate
        val at = if (loopSeconds == null || frame < intro) frame else intro + (frame - intro) % (loopSeconds * rate)
        val (hz, amplitude) = tones[(at * TONES_PER_SECOND / rate).toInt()]
        return (gain * amplitude * sin(2 * PI * hz * at / rate)).toInt().toShort()
    }

    private companion object {
        const val SEED = 7
        const val LONGEST_SECONDS = 400
        const val TONES_PER_SECOND = 8
        const val MIN_HZ = 100.0
        const val HZ_RANGE = 3_000.0
        const val MIN_AMPLITUDE = 4_000.0
        const val AMPLITUDE_RANGE = 12_000.0
    }
}

/**
 * An [Emulator] that plays [SyntheticMusic] for as long as it is asked to, for tests that search for a
 * loop: silent during the seconds in [silentSeconds], at the constant level [HELD_LEVEL] during those in
 * [heldSeconds], and over at frame [endFrame]. There it stops, fails with [error], or with [throwsAtEnd]
 * throws.
 */
class SyntheticEmulator(
    private val rate: Int,
    loopSeconds: Int?,
    private val silentSeconds: IntRange = IntRange.EMPTY,
    private val heldSeconds: IntRange = IntRange.EMPTY,
    private val endFrame: Long = Long.MAX_VALUE,
    private val error: String? = null,
    private val throwsAtEnd: Boolean = false,
    extension: String = "bin",
) : Emulator() {
    private val music = SyntheticMusic(rate, loopSeconds)
    private var frame = 0L
    private var lastError: String? = null

    /** How many buffers were asked for since it was made. */
    var buffers = 0
        private set

    override val supportedFileExtensions = listOf(extension)
    override fun loadNativeLib() = Unit
    override fun loadTrackInternal(path: String) {
        frame = 0L
        lastError = null
    }
    override fun teardownInternal() = Unit
    override fun getLastError(): String? = lastError
    override fun getSampleRateInternal(): Int = rate

    override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int {
        buffers++
        val frames = minOf(framesPerBuffer.toLong(), endFrame - frame).toInt()
        if (frames == 0) {
            check(!throwsAtEnd) { "core crashed" }
            lastError = error
        }
        for (i in 0 until frames) {
            val sample = when ((frame / rate).toInt()) {
                in silentSeconds -> 0
                in heldSeconds -> HELD_LEVEL
                else -> music.sampleAt(frame)
            }
            buffer[i * 2] = sample
            buffer[i * 2 + 1] = sample
            frame++
        }
        return frames
    }

    companion object {
        /** Too loud to be digital silence. */
        const val HELD_LEVEL: Short = 125
    }
}
