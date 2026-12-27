package net.sigmabeta.chipbox.player.common

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Version of the loop detector's algorithm. Raise it whenever a change can alter a detection
 * answer. 0 means "never searched" in stored track data, so it must never be 0.
 */
const val LOOP_DETECTOR_VERSION: Int = 1

/** How much audio [LoopDetector] takes before it answers [LoopDetection.NoLoop]. */
const val LOOP_SEARCH_LIMIT_SECONDS: Int = 300

/** What a search for a song's length says: [LoopDetector]'s verdict, or [LengthSearch]'s, which adds [Ended]. */
sealed interface LoopDetection {
    /** Not enough audio yet to decide. */
    data object Searching : LoopDetection

    /**
     * A loop was accepted: the repeating section starts at [loopStartSec], its period is
     * [loopLengthSec] seconds, and it was confirmed after [confirmSec] seconds of audio.
     */
    data class Found(
        val loopStartSec: Double,
        val loopLengthSec: Double,
        val confirmSec: Double,
    ) : LoopDetection

    /** The full 5 minutes were searched without accepting a loop. */
    data object NoLoop : LoopDetection

    /** The song ended by itself: its first [endFrame] frames, at least one, are all of it. */
    data class Ended(val endFrame: Long) : LoopDetection
}

/**
 * Finds a repeating section in a rendered stereo stream. The mono mix feeds a 2048-sample window
 * every 512 frames at 44,100 Hz; its FFT gives 32 log-spaced band levels in dB. For every lag,
 * the mean absolute dB difference between now and `lag` ago is averaged over one-second blocks
 * and `run[lag]` counts consecutive blocks at or under 4 dB. A lag is accepted when its run covers
 * `max(alpha * lag, 45 s)` (alpha is 1, so it must run for a full loop) and its mean difference
 * over the run is at most 0.35 times the difference at a typical (median) lag, so drones and
 * rests, which match everywhere, don't count.
 *
 * Feed rendered stereo 16-bit frames to [onBuffer] and run-of-silence frames to
 * [onSilentFrames]. [result] is [LoopDetection.Searching] until a loop is accepted or exactly
 * 5 minutes of audio have been fed, then it is final: further input does no work and never
 * changes it. The result does not depend on how the input is cut into buffers. Sound that is held
 * unchanged can be reported as a very short loop.
 *
 * Hop and window are defined in time, 512 and 2048 samples at 44,100 Hz, rounded to whole samples
 * at [sampleRate]. The FFT is the smallest power of two that holds the window, zero-padded, and
 * band energy is scaled by window/FFT length to keep levels against the dB floor rate-independent.
 *
 * Not thread-safe; one instance per render.
 */
class LoopDetector(private val sampleRate: Int) {
    init {
        require(sampleRate > 0) { "sampleRate must be positive: $sampleRate" }
    }

    private val hop = (HOP_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
    private val win = (WINDOW_SECONDS * sampleRate).roundToInt().coerceAtLeast(1)
    private val fftLen = run {
        var n = 1
        while (n < win) n = n shl 1
        n
    }
    private val powerNorm = (FULL_SCALE_SINE_POWER / (win.toDouble() * win)).toFloat() // full-scale sine ~ 0 dB
    private val padNorm = (win.toDouble() / fftLen).toFloat()
    private val hopSec = hop.toDouble() / sampleRate
    private val blockHops = (1.0 / hopSec).toInt().coerceAtLeast(1)
    private val blockSec = blockHops * hopSec
    private val minLag = (MIN_LAG_SEC / hopSec).toInt()
    private val cap = ((MAX_SECONDS + 2) / hopSec).toInt()
    private val maxFrames = MAX_SECONDS.toLong() * sampleRate
    private val history = Array(BANDS) { FloatArray(cap) } // newest first: hop t is at cap - 1 - t
    private val acc = FloatArray(cap + 1)
    private val run = IntArray(cap + 1)
    private val cum = FloatArray(cap + 1)
    private val medianPrefix = DoubleArray(MAX_SECONDS + MEDIAN_PREFIX_SLACK_SECONDS)
    private val sample = FloatArray(MEDIAN_SAMPLES)
    private var hops = 0
    private var blocks = 0
    private var fedFrames = 0L

    private val window = FloatArray(win) { (HALF - HALF * cos(2 * PI * it / win)).toFloat() }
    private val ring = FloatArray(win)
    private var ringPos = 0
    private var sinceHop = 0
    private val re = FloatArray(fftLen)
    private val im = FloatArray(fftLen)
    private val cosT = FloatArray(fftLen / 2) { cos(2 * PI * it / fftLen).toFloat() }
    private val sinT = FloatArray(fftLen / 2) { -sin(2 * PI * it / fftLen).toFloat() }
    private val bandOf = IntArray(fftLen / 2 + 1) { bin ->
        val hz = bin.toDouble() * sampleRate / fftLen
        if (hz < LOW_HZ || hz >= HIGH_HZ) -1 else (BANDS * log10(hz / LOW_HZ) / log10(HIGH_HZ / LOW_HZ)).toInt()
    }
    private val energy = FloatArray(BANDS)

    /** Current verdict; final once it is no longer [LoopDetection.Searching]. */
    var result: LoopDetection = LoopDetection.Searching
        private set

    /** Feed the first [frameCount] interleaved stereo frames of [buffer]. */
    fun onBuffer(buffer: ShortArray, frameCount: Int): LoopDetection {
        if (result === LoopDetection.Searching && frameCount > 0) {
            val frames = minOf(frameCount.toLong(), maxFrames - fedFrames).toInt()
            var i = 0
            while (i < frames && result === LoopDetection.Searching) {
                ring[ringPos] = (buffer[2 * i] + buffer[2 * i + 1]) * SCALE
                ringPos++
                if (ringPos == win) ringPos = 0
                if (++sinceHop == hop) {
                    sinceHop = 0
                    onHop()
                }
                i++
            }
            fedFrames += i
            if (result === LoopDetection.Searching && fedFrames == maxFrames) result = LoopDetection.NoLoop
        }
        return result
    }

    /** Feed [frameCount] silent stereo frames, as if from a zero-filled buffer. */
    fun onSilentFrames(frameCount: Int): LoopDetection {
        if (result === LoopDetection.Searching && frameCount > 0) {
            val frames = minOf(frameCount.toLong(), maxFrames - fedFrames).toInt()
            var i = 0
            while (i < frames && result === LoopDetection.Searching) {
                ring[ringPos] = 0f
                ringPos++
                if (ringPos == win) ringPos = 0
                if (++sinceHop == hop) {
                    sinceHop = 0
                    onHop()
                }
                i++
            }
            fedFrames += i
            if (result === LoopDetection.Searching && fedFrames == maxFrames) result = LoopDetection.NoLoop
        }
        return result
    }

    private fun onHop() {
        var p = ringPos
        for (i in 0 until win) {
            re[i] = ring[p] * window[i]
            im[i] = 0f
            p++
            if (p == win) p = 0
        }
        for (i in win until fftLen) {
            re[i] = 0f
            im[i] = 0f
        }
        fft()
        energy.fill(0f)
        for (bin in bandOf.indices) {
            val b = bandOf[bin]
            if (b >= 0) energy[b] += re[bin] * re[bin] + im[bin] * im[bin]
        }
        val t = hops++
        val base = cap - 1 - t
        for (b in 0 until BANDS) {
            val x = LOG_TO_DB * log10(energy[b] * padNorm * powerNorm + FLOOR)
            val row = history[b]
            row[base] = x
            accumulate(row, base, x, t)
        }
        if (hops % blockHops == 0) onBlock(t)
    }

    // Kept tiny so the JIT vectorises it: this loop is nearly the whole cost of the detector.
    private fun accumulate(row: FloatArray, base: Int, x: Float, t: Int) {
        val d = acc
        for (lag in minLag..t) d[lag] += abs(row[base + lag] - x)
    }

    private fun onBlock(t: Int) {
        val blockStart = t - blockHops + 1
        val scale = 1f / (BANDS * blockHops)
        medianPrefix[blocks + 1] = medianPrefix[blocks] + medianDistance(blockStart) * scale
        blocks++
        val r = run
        val c = cum
        for (lag in minLag..blockStart) {
            val d = acc[lag] * scale
            if (d <= THETA_DB) {
                r[lag]++
                c[lag] += d
            } else {
                r[lag] = 0
                c[lag] = 0f
            }
        }
        if (result === LoopDetection.Searching) confirm(t, blockStart)
        acc.fill(0f, 0, t + 1)
    }

    private fun medianDistance(blockStart: Int): Float {
        val span = blockStart - minLag
        if (span < MEDIAN_SAMPLES) return 0f
        for (k in 0 until MEDIAN_SAMPLES) sample[k] = acc[minLag + (span.toLong() * k / MEDIAN_SAMPLES).toInt()]
        sample.sort()
        return sample[MEDIAN_SAMPLES / 2]
    }

    private fun ratio(lag: Int): Double {
        val median = medianPrefix[blocks] - medianPrefix[blocks - run[lag]]
        return if (median <= 0.0) Double.MAX_VALUE else cum[lag] / median
    }

    private fun confirm(t: Int, maxLag: Int) {
        for (lag in minLag..maxLag) {
            val held = run[lag] * blockSec
            if (held < HOLD_SEC) continue
            if (ratio(lag) <= RHO && held >= HOLD_SEC && held >= ALPHA * lag * hopSec) {
                result = hitFor(lag, t)
                return
            }
        }
    }

    private fun hitFor(lag: Int, t: Int): LoopDetection.Found {
        val runStart = t + 1 - run[lag] * blockHops
        // Neighbouring lags match almost as well, so settle on the best one, then interpolate.
        var best = lag
        for (l in maxOf(minLag, lag - NEAR)..minOf(runStart, lag + NEAR)) {
            if (meanOver(l, runStart, t) < meanOver(best, runStart, t)) best = l
        }
        val mid = meanOver(best, runStart, t)
        val below = meanOver(best - 1, runStart, t)
        val above = if (best + 1 <= runStart) meanOver(best + 1, runStart, t) else below
        val peak = maxOf(below, above) - mid
        val offset = if (peak <= 0.0) 0.0 else HALF * (below - above) / peak
        var s = runStart
        while (s - 1 - best >= 0 && meanOver(best, s - 1, minOf(t, s + BACK_HOPS), 1) <= THETA_DB) s--
        return LoopDetection.Found(
            loopStartSec = (s - best) * hopSec,
            loopLengthSec = (best + offset) * hopSec,
            confirmSec = (t + 1) * hopSec,
        )
    }

    private fun meanOver(lag: Int, from: Int, to: Int, step: Int = maxOf(1, (to - from) / REFINE_HOPS)): Double {
        var sum = 0.0
        var n = 0
        var t = from
        while (t <= to) {
            sum += distance(t, lag)
            n++
            t += step
        }
        return sum / n
    }

    private fun distance(t: Int, lag: Int): Float {
        val base = cap - 1 - t
        var sum = 0f
        for (b in 0 until BANDS) sum += abs(history[b][base] - history[b][base + lag])
        return sum / BANDS
    }

    private fun fft() {
        var j = 0
        for (i in 1 until fftLen) {
            var bit = fftLen shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val x = re[i]
                re[i] = re[j]
                re[j] = x
            }
        }
        var len = 2
        while (len <= fftLen) {
            val half = len / 2
            val step = fftLen / len
            for (i in 0 until fftLen step len) {
                for (k in 0 until half) {
                    val wr = cosT[k * step]
                    val wi = sinT[k * step]
                    val a = i + k
                    val b = a + half
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    re[b] = re[a] - xr
                    im[b] = im[a] - xi
                    re[a] += xr
                    im[a] += xi
                }
            }
            len = len shl 1
        }
    }

    private companion object {
        const val MAX_SECONDS = LOOP_SEARCH_LIMIT_SECONDS
        const val HOP_SECONDS = 512.0 / 44_100.0
        const val WINDOW_SECONDS = 2048.0 / 44_100.0
        const val THETA_DB = 4f
        const val RHO = 0.35f
        const val HOLD_SEC = 45f
        const val ALPHA = 1f
        const val BANDS = 32
        const val MIN_LAG_SEC = 1.0
        const val LOW_HZ = 60.0
        const val HIGH_HZ = 12000.0
        const val SCALE = 1f / 65536f
        const val FULL_SCALE_SINE_POWER = 16.0
        const val HALF = 0.5
        const val LOG_TO_DB = 10f
        const val MEDIAN_PREFIX_SLACK_SECONDS = 8
        const val MEDIAN_SAMPLES = 101
        const val NEAR = 4
        const val BACK_HOPS = 8
        const val REFINE_HOPS = 400
        val FLOOR = 10.0.pow(-7.5).toFloat()
    }
}
