package net.sigmabeta.chipbox.abrender

import java.util.concurrent.CyclicBarrier
import kotlin.concurrent.thread
import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import net.sigmabeta.chipbox.player.emulators.Emulator

/** Rounds of the instance check when none are asked for. */
const val DEFAULT_INSTANCE_ROUNDS = 3

/** Rendered seconds per song of the instance check when none are asked for. */
const val DEFAULT_INSTANCE_SECONDS = 10

/** A song for [InstanceCheck], played by a new emulator from [factory] every time it is rendered. */
class InstanceSong(val factory: EmulatorFactory, val path: String, val trackNumber: Int, val name: String)

/**
 * Proves that emulators are independent of each other. It renders songs alone, then side by side, and
 * compares the PCM.
 *
 * Every render uses a new emulator and asks for buffers of uneven sizes. A core's PCM may depend on
 * those sizes, so a song is only ever compared with itself rendered with the same sizes.
 *
 * Both functions return the problems found; none means the songs passed. A song that fails to load,
 * renders nothing or is silent is a problem too, because it proves nothing.
 */
class InstanceCheck(private val seconds: Int, private val rounds: Int) {

    /**
     * Compares [a] and [b] rendered alone with them interleaved on one thread and then rendered on
     * two threads, [rounds] times. In the interleaved rounds one song loads while the other is
     * playing and is torn down before it ends; the songs take turns at that.
     */
    fun checkPair(a: InstanceSong, b: InstanceSong): List<String> {
        val first = Player(a, slot = 0)
        val second = Player(b, slot = 1)
        val players = listOf(first, second)
        val (solo, soloProblems) = renderAlone(players)
        val sameSong = a.path == b.path && a.trackNumber == b.trackNumber
        val problems = soloProblems.ifEmpty {
            listOf("${a.name} and ${b.name} render the same PCM, so a mix-up would not show")
                .filter { !sameSong && solo[0].hash == solo[1].hash }
        }
        if (problems.isNotEmpty()) return problems

        return (1..rounds).flatMap { round ->
            val outer = if (round % 2 == 1) 0 else 1
            val interleaved = interleave(players[outer], players[1 - outer])
                .let { if (outer == 0) it else it.reversed() }
            mismatches("interleaved, round $round", players, solo, interleaved) +
                mismatches("concurrent, round $round", players, solo, renderConcurrently(players))
        }
    }

    /** Compares each of [songs] rendered alone with all of them rendered at once, a thread each. */
    fun checkTogether(songs: List<InstanceSong>): List<String> {
        val players = songs.mapIndexed { slot, song -> Player(song, slot) }
        val (solo, problems) = renderAlone(players)
        if (problems.isNotEmpty()) return problems
        return (1..rounds).flatMap { round ->
            mismatches("${songs.size} at once, round $round", players, solo, renderConcurrently(players))
        }
    }

    /** Renders each player alone, twice: a core that remembers an earlier song fails here. */
    private fun renderAlone(players: List<Player>): Pair<List<Render>, List<String>> {
        val solo = players.map { it.renderAll() }
        val problems = players.zip(solo).mapNotNull { (player, render) ->
            when {
                render.error != null -> "${player.song.name} alone: ${render.error}"
                render.frames == 0L -> "${player.song.name} alone: no audio produced"
                render.silent -> "${player.song.name} alone: silent for $seconds s"
                else -> null
            }
        }
        if (problems.isNotEmpty()) return solo to problems
        return solo to mismatches("alone, second time", players, solo, players.map { it.renderAll() })
    }

    /**
     * Renders both on this thread: [outer] starts and gets one buffer for every two of [inner]'s, so
     * [inner] is loaded and torn down between [outer]'s buffers.
     */
    private fun interleave(outer: Player, inner: Player): List<Render> {
        val outerRun = outer.start()
        repeat(LEAD_BUFFERS) { outerRun.step() }
        val innerRun = inner.start()
        while (!innerRun.done) {
            innerRun.step()
            innerRun.step()
            outerRun.step()
        }
        val innerRender = innerRun.finish()
        while (!outerRun.done) outerRun.step()
        return listOf(outerRun.finish(), innerRender)
    }

    private fun renderConcurrently(players: List<Player>): List<Render> {
        val results = arrayOfNulls<Render>(players.size)
        val start = CyclicBarrier(players.size)
        val threads = players.mapIndexed { index, player ->
            thread(name = "instance-check-$index") {
                start.await()
                results[index] = player.renderAll()
            }
        }
        threads.forEach { it.join() }
        return results.map { it ?: Render(0, 0, silent = true, error = "the render thread died") }
    }

    private fun mismatches(
        how: String,
        players: List<Player>,
        expected: List<Render>,
        actual: List<Render>,
    ): List<String> = players.indices.mapNotNull { i ->
        val want = expected[i]
        val got = actual[i]
        when {
            got.error != null -> "${players[i].song.name} $how: ${got.error}"
            got.frames != want.frames -> "${players[i].song.name} $how: ${got.frames} frames, not ${want.frames}"
            got.hash != want.hash -> "${players[i].song.name} $how: the PCM differs from the solo render"
            else -> null
        }
    }

    private class Render(val hash: Long, val frames: Long, val silent: Boolean, val error: String?)

    /** Renders [song] the same way every time; [slot] shifts its buffer sizes from the others'. */
    private inner class Player(val song: InstanceSong, private val slot: Int) {
        fun start() = Run(song, slot)

        fun renderAll(): Render {
            val run = start()
            while (!run.done) run.step()
            return run.finish()
        }
    }

    /** One render in progress. Exceptions become the render's error, so the other one can finish. */
    private inner class Run(song: InstanceSong, private var nextSize: Int) {
        private val emulator: Emulator = song.factory.create()
        private val buffer = ShortArray(BUFFER_SIZES.max() * SHORTS_PER_FRAME)
        private val stats = SignalStats()
        private var targetFrames = 0L
        private var frames = 0L
        private var error: String? = null

        var done = false
            private set

        init {
            guarded {
                emulator.loadNativeLib()
                emulator.setTrackNumber(song.trackNumber)
                emulator.loadTrackInternal(song.path)
                error = emulator.getLastError()
                targetFrames = seconds.toLong() * emulator.getSampleRateInternal()
                done = error != null || targetFrames <= 0
            }
        }

        /** Renders one buffer, or nothing when the render is over. */
        fun step() {
            if (done) return
            guarded {
                val size = BUFFER_SIZES[nextSize++ % BUFFER_SIZES.size]
                val wanted = minOf(size.toLong(), targetFrames - frames).toInt()
                val produced = emulator.generateBufferInternal(buffer, wanted)
                if (produced > 0) {
                    stats.process(buffer, produced)
                    frames += produced
                } else {
                    error = emulator.getLastError()
                }
                done = produced <= 0 || frames >= targetFrames
            }
        }

        fun finish(): Render {
            guarded { emulator.teardownInternal() }
            return Render(stats.pcmHash(), frames, stats.peakDbfs() == Double.NEGATIVE_INFINITY, error)
        }

        @Suppress("TooGenericExceptionCaught") // Any failure is a finding about this song.
        private fun guarded(block: () -> Unit) {
            try {
                block()
            } catch (t: Throwable) {
                error = error ?: "exception: ${t.message ?: t.javaClass.simpleName}"
                done = true
            }
        }
    }

    private companion object {
        /** Frames per render call. Uneven, so two renders drift out of step. */
        val BUFFER_SIZES = listOf(4096, 1021, 2048 + 7, 333, 3001)

        /** Buffers the outer song renders before the inner one loads. */
        const val LEAD_BUFFERS = 3
    }
}
