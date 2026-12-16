package net.sigmabeta.chipbox.player.cache.real

import net.sigmabeta.chipbox.contentsource.ContentSource
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.ChainFile
import net.sigmabeta.chipbox.models.Track

/**
 * Computes the cache key's source hash from a track's source bytes plus every chain file the
 * native emulator would resolve.
 *
 * Folding chain files into the hash is the difference between safe and unsafe caching: PSF/2SF
 * tracks resolve auxiliary `_lib.*` files at load time, and an updated lib file produces
 * different audio from byte-identical main bytes. Hashing only the main bytes would silently
 * return stale audio after a chain-file edit.
 *
 * FNV-1a 64-bit is used rather than SHA-1 / SHA-256 because hashing happens on the playback
 * hot path: a 100MB PSF would cost 200–400ms with SHA-256 but ~50ms with FNV-1a, which we can
 * afford at track-load time. Collision risk is acceptable for a content-addressed cache —
 * worst case is one wrong play before the user notices and re-imports.
 */
internal class PcmCacheHasher(
    private val contentSourceRegistry: ContentSourceRegistry,
) {
    /**
     * The key's source hash for [track] with [mainBytes]. [fetchChain] reads one chain file; the
     * default reads it from its content source, as staging does.
     */
    suspend fun hash(
        track: Track,
        mainBytes: ByteArray,
        fetchChain: suspend (ContentSource, ChainFile) -> ByteArray? = { source, chain -> source.openBytes(chain.uri) },
    ): String {
        var hash = FNV_OFFSET_BASIS
        hash = fnv1a64FoldYielding(hash, mainBytes)

        if (track.chainFiles.isNotEmpty()) {
            val source = contentSourceRegistry.get(track.source)
            val sortedChain = track.chainFiles.sortedBy { it.filename }
            for (chain in sortedChain) {
                hash = fold(hash, chain.filename.encodeToByteArray())
                val chainBytes = source?.let { fetchChain(it, chain) }
                if (chainBytes != null) {
                    hash = fnv1a64FoldYielding(hash, chainBytes)
                }
            }
        }

        return hash.toULong().toString(HASH_RADIX_HEX).padStart(HASH_HEX_WIDTH, HASH_PAD_CHAR)
    }

    private fun fold(seed: Long, bytes: ByteArray): Long = fnv1a64Fold(seed, bytes)

    companion object {
        // 64-bit FNV-1a offset basis (https://en.wikipedia.org/wiki/Fowler–Noll–Vo_hash_function).
        private const val FNV_OFFSET_BASIS = -3750763034362895579L // 0xCBF29CE484222325

        /** Radix for rendering the 64-bit hash as a hex string. */
        private const val HASH_RADIX_HEX = 16

        /** Zero-pad the hex hash to a fixed 16-char (64-bit) width. */
        private const val HASH_HEX_WIDTH = 16
        private const val HASH_PAD_CHAR = '0'
    }
}

/** 64-bit FNV-1a prime, 0x00000100_000001B3. */
internal const val FNV_PRIME = 1099511628211L

/** Mask isolating the low 8 bits of a byte promoted to Long. */
private const val BYTE_MASK = 0xFFL

/**
 * Folds [bytes] into the 64-bit FNV-1a state [seed]. Every platform must return exactly what
 * [fnv1a64FoldPortable] does: the result is part of the cache key. The browser's actual avoids
 * Kotlin/JS's software `Long` arithmetic, which made hashing a multi-megabyte `_lib` one long
 * main-thread task when a track was selected.
 */
internal expect fun fnv1a64Fold(seed: Long, bytes: ByteArray): Long

/**
 * [fnv1a64Fold], for the source bytes of a track being selected: the same result, but the browser's
 * actual folds a large input in slices and lets the page run between them, so hashing a 10 MB
 * `_lib` is not one long main-thread task. Cancellable between slices. The JVM's actual is
 * [fnv1a64Fold] itself.
 */
internal expect suspend fun fnv1a64FoldYielding(seed: Long, bytes: ByteArray): Long

/** FNV-1a over [bytes] with 64-bit `Long` arithmetic: the reference, and the JVM's actual. */
internal fun fnv1a64FoldPortable(seed: Long, bytes: ByteArray): Long {
    var hash = seed
    for (b in bytes) {
        hash = hash xor (b.toLong() and BYTE_MASK)
        hash *= FNV_PRIME
    }
    return hash
}
