package net.sigmabeta.chipbox.player.cache.real

import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/**
 * Endless audio for the loop detector: random tones, an eighth of a second each, at [rate] Hz. After a
 * 2 s intro they repeat every [loopSeconds], or never (within 400 s) when it is null.
 */
internal class SyntheticMusic(private val rate: Int, private val loopSeconds: Int?) {
    private val tones = Random(7).let { random ->
        List(400 * TONES_PER_SECOND) {
            (100.0 + random.nextDouble() * 3_000.0) to (4_000.0 + random.nextDouble() * 12_000.0)
        }
    }

    fun sampleAt(frame: Long, gain: Double = 1.0): Short {
        val intro = 2L * rate
        val at = if (loopSeconds == null || frame < intro) frame else intro + (frame - intro) % (loopSeconds * rate)
        val (hz, amplitude) = tones[(at * TONES_PER_SECOND / rate).toInt()]
        return (gain * amplitude * sin(2 * PI * hz * at / rate)).toInt().toShort()
    }

    private companion object {
        const val TONES_PER_SECOND = 8
    }
}
