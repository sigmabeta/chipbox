package net.sigmabeta.chipbox.js.wasm

import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int16Array
import org.khronos.webgl.get
import org.khronos.webgl.set
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The shared WASM heap staging path: reuse and growth of the staging buffer, re-reading the heap
 * view after a render, partial renders, clamping, caller-buffer offsets and error handling.
 */
class WasmPcmOutTest {

    @Test
    fun copiesProducedFramesIntoTheCallerBufferAtAnOffset() {
        val heap = FakeHeap()
        val out = ShortArray(12) { UNTOUCHED }
        val pcm = heap.pcm { ptr, frames ->
            heap.write(ptr, intArrayOf(11, 12, 13, 14, 15, 16))
            assertEquals(4, frames)
            3
        }
        assertEquals(3, pcm.play(4, out, outOffset = 2))
        assertContentEquals(
            shortArrayOf(UNTOUCHED, UNTOUCHED, 11, 12, 13, 14, 15, 16, UNTOUCHED, UNTOUCHED, UNTOUCHED, UNTOUCHED),
            out,
        )
        assertEquals(4 * 2 * Short.SIZE_BYTES, heap.lastMallocBytes)
    }

    @Test
    fun partialRenderLeavesTheRestOfTheBufferUntouched() {
        val heap = FakeHeap()
        val out = ShortArray(10) { UNTOUCHED }
        val pcm = heap.pcm { ptr, _ ->
            heap.write(ptr, intArrayOf(-1, -2, -3, -4))
            2
        }
        assertEquals(2, pcm.play(4, out))
        assertContentEquals(
            shortArrayOf(-1, -2, -3, -4, UNTOUCHED, UNTOUCHED, UNTOUCHED, UNTOUCHED, UNTOUCHED, UNTOUCHED),
            out,
        )
    }

    @Test
    fun producedSamplesAreClampedToTheRequestAndTheDestination() {
        val heap = FakeHeap()
        val overRequested = ShortArray(12) { UNTOUCHED }
        val overPcm = heap.pcm { ptr, _ ->
            heap.write(ptr, intArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10))
            5
        }
        assertEquals(2, overPcm.play(2, overRequested))
        assertEquals(shortArrayOf(1, 2, 3, 4).toList(), overRequested.take(4))
        assertTrue(overRequested.drop(4).all { it == UNTOUCHED })

        val small = ShortArray(3) { UNTOUCHED }
        val smallPcm = heap.pcm { ptr, _ ->
            heap.write(ptr, intArrayOf(21, 22, 23, 24))
            2
        }
        assertEquals(1, smallPcm.play(2, small))
        assertContentEquals(shortArrayOf(21, 22, 23), small)
    }

    @Test
    fun reReadsTheHeapViewAfterMemoryGrowsDuringRender() {
        val heap = FakeHeap()
        val out = ShortArray(4)
        val pcm = heap.pcm { ptr, _ ->
            heap.growAndWrite(ptr, intArrayOf(100, 200, 300, 400))
            2
        }
        assertEquals(2, pcm.play(2, out))
        assertContentEquals(shortArrayOf(100, 200, 300, 400), out)
    }

    @Test
    fun reusesTheStagingBufferAndGrowsItOnDemand() {
        val heap = FakeHeap()
        var produced = 1
        val pcm = heap.pcm { ptr, _ ->
            heap.write(ptr, intArrayOf(1, 2))
            produced
        }
        val out = ShortArray(32)
        assertEquals(1, pcm.play(4, out))
        assertEquals(1, heap.mallocCount)
        assertEquals(16, heap.lastMallocBytes)

        assertEquals(1, pcm.play(4, out))
        assertEquals(1, heap.mallocCount)
        assertEquals(0, heap.freeCount)

        assertEquals(1, pcm.play(8, out))
        assertEquals(2, heap.mallocCount)
        assertEquals(1, heap.freeCount)
        assertEquals(32, heap.lastMallocBytes)

        assertEquals(1, pcm.play(2, out))
        assertEquals(2, heap.mallocCount)
        assertEquals(1, heap.freeCount)
    }

    @Test
    fun releaseFreesTheStagingBufferSoTheNextPlayAllocatesAnew() {
        val heap = FakeHeap()
        val pcm = heap.pcm { ptr, _ ->
            heap.write(ptr, intArrayOf(1, 2))
            1
        }
        val out = ShortArray(4)
        pcm.play(2, out)
        pcm.release()
        assertEquals(1, heap.freeCount)

        pcm.play(2, out)
        assertEquals(2, heap.mallocCount)
        assertEquals(1, heap.freeCount)
    }

    @Test
    fun noFramesRunsTheErrorCheckAndReturnsZero() {
        val heap = FakeHeap()
        var checks = 0
        val out = ShortArray(4) { UNTOUCHED }
        val pcm = heap.pcm(
            render = { _, _ -> 0 },
            failIfError = { checks++ },
        )
        assertEquals(0, pcm.play(2, out))
        assertEquals(1, checks)
        assertTrue(out.all { it == UNTOUCHED })

        val failing = heap.pcm(
            render = { _, _ -> 0 },
            failIfError = { error("core failed") },
        )
        val thrown = assertFailsWith<IllegalStateException> { failing.play(2, out) }
        assertEquals("core failed", thrown.message)
    }

    @Test
    fun zeroFramesOrNoRoomSkipsRenderingAndZeroOffsetsAreRejected() {
        val heap = FakeHeap()
        var rendered = 0
        val pcm = heap.pcm { ptr, _ ->
            rendered++
            heap.write(ptr, intArrayOf(1, 2))
            1
        }
        val out = ShortArray(4)
        assertEquals(0, pcm.play(0, out))
        assertEquals(0, heap.mallocCount)
        assertEquals(0, pcm.play(2, out, outOffset = 4))
        assertEquals(0, heap.mallocCount)
        assertEquals(0, rendered)
        assertFailsWith<IllegalArgumentException> { pcm.play(2, out, outOffset = -1) }
        assertFailsWith<IllegalArgumentException> { pcm.play(2, out, outOffset = 5) }
    }

    @Test
    fun respectsACallerBufferViewsOwnByteOffset() {
        val heap = FakeHeap()
        val backing = Int16Array(ArrayBuffer(8 * Short.SIZE_BYTES))
        val view = Int16Array(backing.buffer, 2 * Short.SIZE_BYTES, 4).unsafeCast<ShortArray>()
        val pcm = heap.pcm { ptr, _ ->
            heap.write(ptr, intArrayOf(31, 32, 33, 34))
            2
        }
        val backingOut = Int16Array(backing.buffer, 0, 8)
        assertEquals(2, pcm.play(2, view))
        assertContentEquals(
            listOf<Short>(0, 0, 31, 32, 33, 34, 0, 0).toShortArray(),
            ShortArray(8) { backingOut[it] },
        )
    }

    private class FakeHeap {
        var data = Int16Array(ArrayBuffer(64 * Short.SIZE_BYTES))
        val ptr = 4
        var mallocCount = 0
        var freeCount = 0
        var lastMallocBytes = 0

        fun pcm(
            failIfError: () -> Unit = { error("unexpected core error") },
            render: (targetPtr: Int, frames: Int) -> Int,
        ) = WasmPcmOut(
            malloc = { bytes ->
                mallocCount++
                lastMallocBytes = bytes
                ptr
            },
            free = { freeCount++ },
            heap16 = { data },
            render = render,
            failIfError = failIfError,
        )

        fun write(atPtr: Int, values: IntArray) {
            val view = Int16Array(data.buffer, atPtr, values.size)
            for (i in values.indices) view[i] = values[i].toShort()
        }

        fun growAndWrite(atPtr: Int, values: IntArray) {
            data = Int16Array(ArrayBuffer(128 * Short.SIZE_BYTES))
            write(atPtr, values)
        }
    }

    private fun IntArray.toShortArray() = ShortArray(size) { this[it].toShort() }

    private companion object {
        const val UNTOUCHED: Short = 99
    }
}
