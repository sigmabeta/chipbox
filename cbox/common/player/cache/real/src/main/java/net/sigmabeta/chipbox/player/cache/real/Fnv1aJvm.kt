package net.sigmabeta.chipbox.player.cache.real

internal actual fun fnv1a64Fold(seed: Long, bytes: ByteArray): Long = fnv1a64FoldPortable(seed, bytes)
