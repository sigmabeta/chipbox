package net.sigmabeta.chipbox.player.cache.real

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import net.sigmabeta.chipbox.player.common.setTimeoutOnEventLoop
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The browser hashes a selected track's bytes in slices, letting the page run between them. The
 * result is the cache key, so the sliced fold must equal the 64-bit reference exactly, at and
 * around every slice boundary.
 */
class Fnv1aSlicedJsTest {

    @Test
    fun theSlicedFoldEqualsTheReferenceAroundTheSliceBoundaries() = runTest {
        val random = Random(SEED)
        val sizes = listOf(0, 1, SLICE - 1, SLICE, SLICE + 1, 2 * SLICE - 1, 2 * SLICE, 2 * SLICE + 1, 5 * SLICE + 7)
        for (size in sizes) {
            val seed = random.nextLong()
            val bytes = random.nextBytes(size)
            var pauses = 0
            val sliced = fnv1a64FoldInSlices(seed, bytes, SLICE) { pauses++ }
            assertEquals(fnv1a64FoldPortable(seed, bytes), sliced, "size $size")
            assertEquals(if (size == 0) 0 else (size - 1) / SLICE, pauses, "pauses between the slices of $size bytes")
        }
    }

    @Test
    fun theProductionFoldEqualsTheReferenceAroundAMegabyte() = runTest {
        val random = Random(SEED + 1)
        for (size in listOf(MEGABYTE - 1, MEGABYTE, MEGABYTE + 1, 2 * MEGABYTE + 3)) {
            val seed = random.nextLong()
            val bytes = random.nextBytes(size)
            assertEquals(fnv1a64FoldPortable(seed, bytes), fnv1a64FoldYielding(seed, bytes), "size $size")
        }
    }

    @Test
    fun aLargeFoldLetsAWaitingTaskRunBeforeItEnds() = runTest {
        withContext(Dispatchers.Default) {
            var timerRan = false
            setTimeoutOnEventLoop(0) { timerRan = true }
            fnv1a64FoldYielding(0L, ByteArray(2 * MEGABYTE + 1))
            assertTrue(timerRan, "a timer queued before the fold ran between its slices")
        }
    }

    private companion object {
        const val SEED = 1_216
        const val SLICE = 1_024
        const val MEGABYTE = 1 shl 20
    }
}
