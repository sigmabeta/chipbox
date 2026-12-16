package net.sigmabeta.chipbox.player.cache.real

import kotlinx.coroutines.suspendCancellableCoroutine
import net.sigmabeta.chipbox.player.common.clearTimeoutOnEventLoop
import net.sigmabeta.chipbox.player.common.setTimeoutOnEventLoop
import kotlin.coroutines.resume

// Kotlin/JS has no 64-bit integer: every Long multiply is a call into a software routine, which
// cost about 27 ms per MB hashed. This keeps the state as two 32-bit halves and multiplies by the
// FNV prime (0x100 high, 0x1B3 low) with Int arithmetic, which JavaScript runs natively, for the
// same result (about 2 ms per MB).

private const val PRIME_LOW = 0x1B3
private const val PRIME_HIGH_SHIFT = 8 // the prime's high half is 0x100
private const val HALF_BITS = 16
private const val HALF_MASK = 0xFFFF
private const val BYTE_MASK = 0xFF
private const val WORD_BITS = 32
private const val WORD_MASK = 0xFFFFFFFFL

internal actual fun fnv1a64Fold(seed: Long, bytes: ByteArray): Long = foldRange(seed, bytes, 0, bytes.size)

/**
 * Selecting a track hashes its whole `_lib` (10-12 MB) on the page's main thread. At ~2.5 ms per MB
 * that is one 25-30 ms task; in 1 MB slices it is ~3 ms tasks with the page free in between.
 */
private const val HASH_SLICE_BYTES = 1 shl 20

internal actual suspend fun fnv1a64FoldYielding(seed: Long, bytes: ByteArray): Long =
    fnv1a64FoldInSlices(seed, bytes, HASH_SLICE_BYTES, ::yieldToEventLoop)

/** Folds [bytes] [sliceBytes] at a time, calling [pause] between slices (never before the first). */
internal suspend fun fnv1a64FoldInSlices(
    seed: Long,
    bytes: ByteArray,
    sliceBytes: Int,
    pause: suspend () -> Unit,
): Long {
    var hash = seed
    var from = 0
    while (from < bytes.size) {
        if (from > 0) pause()
        val to = if (bytes.size - from > sliceBytes) from + sliceBytes else bytes.size
        hash = foldRange(hash, bytes, from, to)
        from = to
    }
    return hash
}

/**
 * Suspends until the event loop's next task, so the browser can run input, timers and a frame. A
 * timer task rather than a coroutine dispatch: kotlinx-coroutines runs a batch of dispatched
 * continuations inside one task, which would not let the page in.
 */
private suspend fun yieldToEventLoop() = suspendCancellableCoroutine { continuation ->
    val handle = setTimeoutOnEventLoop(0) { continuation.resume(Unit) }
    continuation.invokeOnCancellation { clearTimeoutOnEventLoop(handle) }
}

private fun foldRange(seed: Long, bytes: ByteArray, from: Int, to: Int): Long {
    var high = (seed ushr WORD_BITS).toInt()
    var low = seed.toInt()
    for (i in from until to) {
        low = low xor (bytes[i].toInt() and BYTE_MASK)
        // (high:low) * (0x100:0x1B3) mod 2^64. low * 0x1B3 spans 41 bits: form it from 16-bit
        // halves so its high part carries into the new high word.
        val lowProduct = (low and HALF_MASK) * PRIME_LOW
        val highProduct = (low ushr HALF_BITS) * PRIME_LOW
        val middle = (lowProduct ushr HALF_BITS) + (highProduct and HALF_MASK)
        val newLow = (lowProduct and HALF_MASK) or (middle shl HALF_BITS)
        val carry = (middle ushr HALF_BITS) + (highProduct ushr HALF_BITS)
        high = high * PRIME_LOW + (low shl PRIME_HIGH_SHIFT) + carry
        low = newLow
    }
    return (high.toLong() shl WORD_BITS) or (low.toLong() and WORD_MASK)
}
