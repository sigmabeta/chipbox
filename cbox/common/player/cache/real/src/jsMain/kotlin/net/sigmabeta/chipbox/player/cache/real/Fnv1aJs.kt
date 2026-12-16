package net.sigmabeta.chipbox.player.cache.real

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

internal actual fun fnv1a64Fold(seed: Long, bytes: ByteArray): Long {
    var high = (seed ushr WORD_BITS).toInt()
    var low = seed.toInt()
    for (b in bytes) {
        low = low xor (b.toInt() and BYTE_MASK)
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
