package net.sigmabeta.chipbox.player.common

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class LoopDetectorTest {

    @Test
    fun `finds a loop after an intro and the answer is final`() {
        val rate = 44_100
        val track = LoopTrack(
            rate,
            intro = pattern(secondsFrames(2.0, rate), rate, seed = 11),
            loop = pattern(secondsFrames(4.0, rate), rate, seed = 12),
            totalFrames = secondsFrames(54.0, rate),
        )
        val detector = LoopDetector(rate)

        feed(detector, track, bufferFrames = 1_000)

        val found = detector.result as? LoopDetection.Found ?: error("expected a loop, got ${detector.result}")
        assertEquals(2.0, found.loopStartSec, 0.1)
        assertEquals(4.0, found.loopLengthSec, 0.05)

        val other = pattern(secondsFrames(2.0, rate), rate, seed = 13)
        assertEquals(found, detector.onBuffer(other, other.size / SHORTS_PER_FRAME))
        assertEquals(found, detector.onSilentFrames(rate))
        assertEquals(found, detector.result)
    }

    @Test
    fun `a repeated phrase inside a longer loop gives the longer loop`() {
        val rate = 44_100
        val phrase = pattern(secondsFrames(3.0, rate), rate, seed = 21)
        val partB = pattern(secondsFrames(2.0, rate), rate, seed = 22)
        val partC = pattern(secondsFrames(2.0, rate), rate, seed = 23)
        val loop = ShortArray(phrase.size * 2 + partB.size + partC.size)
        phrase.copyInto(loop, 0)
        partB.copyInto(loop, phrase.size)
        phrase.copyInto(loop, phrase.size + partB.size)
        partC.copyInto(loop, phrase.size * 2 + partB.size)
        val track = LoopTrack(
            rate,
            intro = pattern(secondsFrames(2.0, rate), rate, seed = 24),
            loop = loop,
            totalFrames = secondsFrames(62.0, rate),
        )
        val detector = LoopDetector(rate)

        feed(detector, track, bufferFrames = 2_048)

        val found = detector.result as? LoopDetection.Found ?: error("expected a loop, got ${detector.result}")
        assertEquals(10.0, found.loopLengthSec, 0.05)
    }

    @Test
    fun `non-repeating audio gives no loop at 5 minutes and not before`() {
        val rate = 44_100
        val limit = 300L * rate
        val track = NonRepeatingTrack(rate, seed = 31, totalFrames = limit.toInt())
        val detector = LoopDetector(rate)

        val beforeLimit = limit - rate / 2
        assertEquals(LoopDetection.Searching, feedNonRepeating(detector, track, 0, beforeLimit.toInt(), 4_096))
        assertEquals(LoopDetection.NoLoop, feedNonRepeating(detector, track, beforeLimit.toInt(), limit.toInt(), 4_096))
        assertEquals(LoopDetection.NoLoop, feedNonRepeating(detector, track, 0, 4_096, 4_096))
    }

    @Test
    fun `a loop longer than 45 seconds is found`() {
        val rate = 44_100
        val track = LoopTrack(
            rate,
            intro = pattern(secondsFrames(1.0, rate), rate, seed = 41),
            loop = pattern(secondsFrames(46.0, rate), rate, seed = 42),
            totalFrames = secondsFrames(97.0, rate),
        )
        val detector = LoopDetector(rate)

        feed(detector, track, bufferFrames = 4_096)

        val found = detector.result as? LoopDetection.Found ?: error("expected a loop, got ${detector.result}")
        assertEquals(1.0, found.loopStartSec, 0.15)
        assertEquals(46.0, found.loopLengthSec, 0.1)
    }

    @Test
    fun `buffer size and silent-frame feeding do not change the answer at 32,000 Hz`() {
        val rate = 32_000
        val gapStart = secondsFrames(1.0, rate)
        val gapEnd = secondsFrames(1.5, rate)
        val track = LoopTrack(
            rate,
            intro = pattern(secondsFrames(2.0, rate), rate, seed = 51),
            loop = pattern(secondsFrames(3.0, rate), rate, seed = 52),
            totalFrames = secondsFrames(52.0, rate),
            gap = gapStart until gapEnd,
        )
        val smallBuffers = LoopDetector(rate)
        val largeBuffers = LoopDetector(rate)
        val silentFrames = LoopDetector(rate)

        feed(smallBuffers, track, bufferFrames = 512)
        feed(largeBuffers, track, bufferFrames = 4_096)
        feed(silentFrames, track, bufferFrames = 4_096, silentGapAsFrames = true)

        val found = smallBuffers.result as? LoopDetection.Found ?: error("expected a loop, got ${smallBuffers.result}")
        assertEquals(2.0, found.loopStartSec, 0.1)
        assertEquals(3.0, found.loopLengthSec, 0.05)
        assertEquals(found, largeBuffers.result)
        assertEquals(found, silentFrames.result)
    }

    @Test
    fun `finds the same loop at 65,536 Hz`() {
        val rate = 65_536
        val track = LoopTrack(
            rate,
            intro = pattern(secondsFrames(1.0, rate), rate, seed = 61),
            loop = pattern(secondsFrames(2.0, rate), rate, seed = 62),
            totalFrames = secondsFrames(50.0, rate),
        )
        val detector = LoopDetector(rate)

        feed(detector, track, bufferFrames = 2_048)

        val found = detector.result as? LoopDetection.Found ?: error("expected a loop, got ${detector.result}")
        assertEquals(1.0, found.loopStartSec, 0.15)
        assertEquals(2.0, found.loopLengthSec, 0.05)
    }

    private fun secondsFrames(seconds: Double, rate: Int): Int = (seconds * rate).toInt()

    private fun feed(
        detector: LoopDetector,
        track: LoopTrack,
        bufferFrames: Int,
        silentGapAsFrames: Boolean = false,
    ): LoopDetection {
        val buffer = ShortArray(bufferFrames * SHORTS_PER_FRAME)
        var frame = 0
        while (frame < track.totalFrames && detector.result === LoopDetection.Searching) {
            val inSilentGap = silentGapAsFrames && frame >= track.gapStart && frame < track.gapEndExclusive
            if (inSilentGap) {
                val n = minOf(bufferFrames, track.gapEndExclusive - frame)
                detector.onSilentFrames(n)
                frame += n
            } else {
                val segmentEnd = if (silentGapAsFrames && frame < track.gapStart) track.gapStart else track.totalFrames
                val n = minOf(bufferFrames, segmentEnd - frame)
                track.copyInto(frame, n, buffer)
                detector.onBuffer(buffer, n)
                frame += n
            }
        }
        return detector.result
    }

    private fun feedNonRepeating(
        detector: LoopDetector,
        track: NonRepeatingTrack,
        from: Int,
        to: Int,
        bufferFrames: Int,
    ): LoopDetection {
        val buffer = ShortArray(bufferFrames * SHORTS_PER_FRAME)
        var frame = from
        while (frame < to) {
            val n = minOf(bufferFrames, to - frame)
            track.fill(frame, n, buffer)
            val result = detector.onBuffer(buffer, n)
            frame += n
            if (result !== LoopDetection.Searching) return result
        }
        return detector.result
    }

    private fun pattern(frames: Int, sampleRate: Int, seed: Int): ShortArray {
        val rng = Random(seed)
        val out = ShortArray(frames * SHORTS_PER_FRAME)
        val segmentFrames = (sampleRate / 8).coerceAtLeast(1)
        var frame = 0
        while (frame < frames) {
            val length = minOf(segmentFrames, frames - frame)
            val hz = 70.0 + rng.nextDouble() * 9_000.0
            val toneShare = 0.4 + rng.nextDouble() * 0.5
            val noiseLevel = 0.15 + rng.nextDouble() * 0.45
            val amplitude = 0.15 + rng.nextDouble() * 0.55
            val phase = rng.nextDouble() * 2.0 * PI
            val pan = 0.35 + rng.nextDouble() * 0.3
            for (i in 0 until length) {
                val t = (frame + i).toDouble() / sampleRate
                val tone = sin(2.0 * PI * hz * t + phase)
                val noise = rng.nextDouble() * 2.0 - 1.0
                val v = amplitude * (toneShare * tone + (1.0 - toneShare) * noiseLevel * noise)
                out[(frame + i) * SHORTS_PER_FRAME] = toShort(v * pan)
                out[(frame + i) * SHORTS_PER_FRAME + 1] = toShort(v * (1.0 - pan))
            }
            frame += length
        }
        return out
    }

    private class LoopTrack(
        sampleRate: Int,
        private val intro: ShortArray,
        private val loop: ShortArray,
        val totalFrames: Int,
        private val gap: IntRange? = null,
    ) {
        private val introFrames = intro.size / SHORTS_PER_FRAME
        private val loopFrames = loop.size / SHORTS_PER_FRAME
        val gapStart: Int get() = gap?.first ?: totalFrames
        val gapEndExclusive: Int get() = gap?.last?.plus(1) ?: totalFrames

        init {
            require(loopFrames > 0 && sampleRate > 0)
        }

        fun copyInto(frameStart: Int, frames: Int, out: ShortArray) {
            for (i in 0 until frames) {
                val frame = frameStart + i
                if (gap != null && frame in gap) {
                    out[i * SHORTS_PER_FRAME] = 0
                    out[i * SHORTS_PER_FRAME + 1] = 0
                } else if (frame < introFrames) {
                    out[i * SHORTS_PER_FRAME] = intro[frame * SHORTS_PER_FRAME]
                    out[i * SHORTS_PER_FRAME + 1] = intro[frame * SHORTS_PER_FRAME + 1]
                } else {
                    val index = (frame - introFrames) % loopFrames
                    out[i * SHORTS_PER_FRAME] = loop[index * SHORTS_PER_FRAME]
                    out[i * SHORTS_PER_FRAME + 1] = loop[index * SHORTS_PER_FRAME + 1]
                }
            }
        }
    }

    private class NonRepeatingTrack(
        private val sampleRate: Int,
        seed: Int,
        val totalFrames: Int,
    ) {
        private val segmentFrames = (sampleRate / 8).coerceAtLeast(1)
        private val segments = (totalFrames + segmentFrames - 1) / segmentFrames
        private val hz = DoubleArray(segments)
        private val toneShare = DoubleArray(segments)
        private val noiseLevel = DoubleArray(segments)
        private val amplitude = DoubleArray(segments)
        private val phase = DoubleArray(segments)
        private val pan = DoubleArray(segments)

        init {
            val rng = Random(seed)
            for (s in 0 until segments) {
                hz[s] = 70.0 + rng.nextDouble() * 9_000.0
                toneShare[s] = 0.4 + rng.nextDouble() * 0.5
                noiseLevel[s] = 0.15 + rng.nextDouble() * 0.45
                amplitude[s] = 0.15 + rng.nextDouble() * 0.55
                phase[s] = rng.nextDouble() * 2.0 * PI
                pan[s] = 0.35 + rng.nextDouble() * 0.3
            }
        }

        fun fill(frameStart: Int, frames: Int, out: ShortArray) {
            for (i in 0 until frames) {
                val frame = frameStart + i
                val segment = frame / segmentFrames
                val local = frame - segment * segmentFrames
                val tone = sin(2.0 * PI * hz[segment] * local / sampleRate + phase[segment])
                val noiseMix = (1.0 - toneShare[segment]) * noiseLevel[segment]
                val left = amplitude[segment] * (toneShare[segment] * tone + noiseMix * noiseAt(frame * 2))
                val right = amplitude[segment] * (toneShare[segment] * tone + noiseMix * noiseAt(frame * 2 + 1))
                out[i * SHORTS_PER_FRAME] = toShort(left * pan[segment])
                out[i * SHORTS_PER_FRAME + 1] = toShort(right * (1.0 - pan[segment]))
            }
        }

        private fun noiseAt(index: Int): Double {
            var x = index * 0x45d9f3b + 0x1234567
            x = x xor (x ushr 16)
            x *= 0x45d9f3b
            x = x xor (x ushr 16)
            return (x and 0xFFFF) / 32768.0 - 1.0
        }
    }
}

private fun toShort(value: Double): Short =
    (value * Short.MAX_VALUE).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
