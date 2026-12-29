package net.sigmabeta.chipbox.player.buffer.real

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.BufferDebugInfo
import net.sigmabeta.chipbox.player.buffer.BufferDebugSource
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.buffer.ProducerBufferManager
import net.sigmabeta.chipbox.player.buffer.real.RealBufferManager.Companion.BUFFER_LENGTH_MILLIS
import net.sigmabeta.chipbox.player.buffer.real.RealBufferManager.Companion.BUFFER_SIZE_BYTES_DEFAULT
import net.sigmabeta.chipbox.player.common.bytesToSamples
import net.sigmabeta.chipbox.player.common.clear
import net.sigmabeta.chipbox.player.common.framesToSamples
import net.sigmabeta.chipbox.player.common.millisToFrames
import net.sigmabeta.chipbox.player.common.samplesToBytes
import net.sigmabeta.sage.logging.Hatchet

/**
 * Production buffer manager. Backs the queue with two bounded coroutine [Channel]s — one of
 * empty arrays for the producer to fill, one of full [AudioBuffer]s for the consumer to drain.
 *
 * Only the empty arrays belong to a sample rate: [setSampleRate] replaces their [Pool]. The full
 * buffers go through one queue for the manager's lifetime, and each says its own rate. So what was
 * queued before a rate change is still played, in order, and [drain] and [reset] find everything there
 * is to discard in one place, however the rate changes meanwhile. The consumer never looks at the pool
 * to get its next buffer: one parked in [waitForNextAudioBuffer] stays parked through a [reset] and any
 * number of rate changes, until the next buffer comes.
 *
 * Pool size is chosen so that a pool holds [BUFFER_LENGTH_MILLIS] worth of audio at the active
 * sample rate, divided into [BUFFER_SIZE_BYTES_DEFAULT]-byte chunks. That gives the consumer
 * roughly half a second of headroom against producer hiccups.
 *
 * A pool takes back only the arrays it was made with, and without ever suspending. The consumer still
 * holds arrays of the old pool when the rate changes. One of those in the new pool would be one too many,
 * and the last to come back would find no room and park the consume loop.
 *
 * The single object implements both [ProducerBufferManager] and [ConsumerBufferManager]; each
 * side is injected with the narrower interface so neither can call operations meant for the
 * other.
 */
@OptIn(ExperimentalAtomicApi::class)
class RealBufferManager(
    private val hatchet: Hatchet,
) : ProducerBufferManager,
    ConsumerBufferManager,
    BufferDebugSource {
    /** The full buffers of every rate, in playing order. Never closed or replaced. A buffer that a
     *  cancelled consumer had been handed, or that a cancelled producer was waiting to send, is
     *  discarded, so that its array isn't lost to the pool. */
    private val full = Channel<AudioBuffer>(MAX_QUEUED_BUFFERS, onUndeliveredElement = { buffer ->
        discard(buffer)
        publishDebug()
    })

    /** The arrays for the current rate, or null before the first [setSampleRate] and after a [reset].
     *  Written by the producer only. */
    @Volatile
    private var pool: Pool? = null

    /** Buffers of an earlier [AudioBuffer.seek] are discarded when their turn comes ([discardBefore]). */
    @Volatile
    private var oldestSeek = 0

    private class Pool(
        val sampleRate: Int,
        val capacity: Int,
    ) {
        private val arrays = List(capacity) { ShortArray(BUFFER_SIZE_BYTES_DEFAULT.bytesToSamples()) }

        val empty = Channel<ShortArray>(capacity)

        val emptyCount = AtomicInt(capacity)

        init {
            arrays.forEach { empty.trySend(it) }
        }

        /** Put [array] back for reuse, zeroed, or leave it to GC if it isn't one of this pool's. */
        fun takeBack(array: ShortArray) {
            if (arrays.none { it === array }) return
            array.clear()
            if (empty.trySend(array).isSuccess) {
                val _ = emptyCount.fetchAndAdd(1)
            }
        }
    }

    /** Counts a buffer from just before it is sent until it is taken or discarded. A cancelled send may
     *  have queued its buffer or not; counting it first makes that no difference. */
    private val fullCount = AtomicInt(0)

    private val drainCount = AtomicInt(0)

    private val debugInfoMutable = MutableStateFlow(BufferDebugInfo())

    override fun debugInfo(): StateFlow<BufferDebugInfo> = debugInfoMutable.asStateFlow()

    private fun publishDebug() {
        // Counts again if the other side published meanwhile, so that no older count replaces a newer one.
        debugInfoMutable.update {
            val current = pool
            BufferDebugInfo(
                sampleRate = current?.sampleRate,
                capacity = current?.capacity ?: 0,
                fullBuffersQueued = fullCount.load(),
                emptyArraysAvailable = current?.emptyCount?.load() ?: 0,
                drainCount = drainCount.load(),
            )
        }
    }

    // TODO Inject a scope and do this setup in init() with a static sample rate,
    //      then make buffers nonnull.
    override suspend fun setSampleRate(sampleRate: Int) {
        val old = pool
        val previousRate = old?.sampleRate
        if (sampleRate == previousRate) {
            hatchet.d("setSampleRate($sampleRate Hz) — unchanged, no swap.")
            return
        }

        val bufferCount = BUFFER_LENGTH_MILLIS
                .millisToFrames(sampleRate)
                .framesToSamples()
                .samplesToBytes()
                .div(BUFFER_SIZE_BYTES_DEFAULT)

        pool = Pool(sampleRate, bufferCount)
        // Nobody should be waiting for an array of the old pool; if anyone is, fail rather than hang.
        old?.empty?.close()
        publishDebug()

        hatchet.i(
            "setSampleRate: $previousRate Hz -> $sampleRate Hz " +
                "(bufferCount=$bufferCount, queued=${fullCount.load()})."
        )
    }

    override suspend fun reset() {
        // Drop the pool, and the rate with it, so the next setSampleRate builds a whole pool
        // unconditionally, and discard what an earlier session left in the queue. See the doc on
        // ProducerBufferManager.reset for why a surviving-process pool goes stale.
        val old = pool
        pool = null
        oldestSeek = 0
        old?.empty?.close()
        while (true) {
            discard(full.tryReceive().getOrNull() ?: break)
        }
        publishDebug()
        hatchet.d("reset(): pool and queue discarded; next setSampleRate rebuilds.")
    }

    override suspend fun sendAudioBuffer(audioBuffer: AudioBuffer) {
        val _ = fullCount.fetchAndAdd(1)
        full.send(audioBuffer)
        publishDebug()
    }

    override fun discardBefore(seek: Int) {
        oldestSeek = seek
    }

    override fun checkForNextAudioBuffer(): AudioBuffer? {
        while (true) {
            val buffer = full.tryReceive().getOrNull() ?: return null
            if (take(buffer)) return buffer
        }
    }

    override suspend fun waitForNextAudioBuffer(): AudioBuffer {
        while (true) {
            val buffer = full.receive()
            if (take(buffer)) return buffer
        }
    }

    /** Whether [buffer], which left the queue, is to be played. If not, it was discarded. */
    private fun take(buffer: AudioBuffer): Boolean {
        val isStale = buffer.seek < oldestSeek
        if (isStale) {
            discard(buffer)
        } else {
            val _ = fullCount.fetchAndAdd(-1)
        }
        publishDebug()
        return !isStale
    }

    override suspend fun recycleShortArray(data: ShortArray) {
        pool?.takeBack(data)
        publishDebug()
    }

    override suspend fun drain() {
        // drain() exists only to discard queued audio so a seek/skip starts clean; it must
        // never suspend. setSampleRate may run concurrently (the generator's loadNextTrack races
        // the director's drain): the queue is the same one before and after, and an array that
        // doesn't belong to the pool of the moment is dropped.
        hatchet.d("drain: entering.")
        var drained = 0
        while (true) {
            val buffer = full.tryReceive().getOrNull() ?: break
            drained++
            discard(buffer)
            if (drained % DRAIN_LOG_INTERVAL == 0) {
                hatchet.d("drain: $drained buffer(s) so far.")
            }
        }
        val _ = drainCount.fetchAndAdd(1)
        publishDebug()
        hatchet.d("drain: discarded $drained buffer(s).")
    }

    /** Let go of a [buffer] that left the queue unplayed. Never suspends or throws. */
    private fun discard(buffer: AudioBuffer) {
        val _ = fullCount.fetchAndAdd(-1)
        pool?.takeBack(buffer.data)
    }

    override suspend fun getNextEmptyBuffer(): ShortArray {
        val current = pool ?: throw IllegalStateException("Set up buffers first!")
        val array = current.empty.receive()
        val _ = current.emptyCount.fetchAndAdd(-1)
        publishDebug()
        return array
    }

    companion object {
        const val BUFFER_SIZE_BYTES_DEFAULT = 8192

        /**
         * Most buffers queued at once, over all rates. A pool and the end of the track before it fit. It is
         * there for tracks shorter than a pool whose rates alternate: each gets new arrays, so the pool
         * alone would let the producer run through a whole setlist. About 1.5 s at 44.1 kHz, well within
         * the time the director allows the producer without progress.
         */
        internal const val MAX_QUEUED_BUFFERS = 32

        private const val BUFFER_LENGTH_MILLIS = 500.0

        private const val DRAIN_LOG_INTERVAL = 4
    }
}
