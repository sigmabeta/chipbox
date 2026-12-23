package net.sigmabeta.chipbox.js.wasm

import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int16Array
import org.khronos.webgl.get
import org.khronos.webgl.set
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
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
        var renderedPtr = 0
        val pcm = heap.pcm { ptr, _ ->
            renderedPtr = ptr
            heap.write(ptr, intArrayOf(1, 2))
            1
        }
        val out = ShortArray(32) { UNTOUCHED }
        val expected = expectedOut(32, 1, 2)
        assertEquals(1, pcm.play(4, out))
        assertContentEquals(expected, out)
        assertEquals(1, heap.mallocCount)
        assertEquals(16, heap.lastMallocBytes)
        val firstPtr = heap.allocatedPtrs.single()
        assertEquals(firstPtr, renderedPtr)
        assertTrue(heap.freedPtrs.isEmpty())

        out.fill(UNTOUCHED)
        renderedPtr = 0
        assertEquals(1, pcm.play(4, out))
        assertContentEquals(expected, out)
        assertEquals(1, heap.mallocCount)
        assertEquals(0, heap.freeCount)
        assertEquals(firstPtr, renderedPtr)
        assertTrue(heap.freedPtrs.isEmpty())

        out.fill(UNTOUCHED)
        renderedPtr = 0
        assertEquals(1, pcm.play(8, out))
        assertContentEquals(expected, out)
        assertEquals(2, heap.mallocCount)
        assertEquals(1, heap.freeCount)
        assertEquals(32, heap.lastMallocBytes)
        assertEquals(listOf(firstPtr), heap.freedPtrs)
        val secondPtr = heap.allocatedPtrs.last()
        assertNotEquals(firstPtr, secondPtr)
        assertEquals(secondPtr, renderedPtr)

        out.fill(UNTOUCHED)
        renderedPtr = 0
        assertEquals(1, pcm.play(2, out))
        assertContentEquals(expected, out)
        assertEquals(2, heap.mallocCount)
        assertEquals(1, heap.freeCount)
        assertEquals(listOf(firstPtr), heap.freedPtrs)
        assertEquals(secondPtr, renderedPtr)
        assertEquals(listOf(firstPtr, secondPtr), heap.allocatedPtrs)
    }

    @Test
    fun releaseFreesTheStagingBufferSoTheNextPlayAllocatesAnew() {
        val heap = FakeHeap()
        val pcm = heap.pcm { ptr, _ ->
            heap.write(ptr, intArrayOf(1, 2))
            1
        }
        val out = ShortArray(4) { UNTOUCHED }
        val expected = expectedOut(4, 1, 2)
        assertEquals(1, pcm.play(2, out))
        assertContentEquals(expected, out)
        val firstPtr = heap.allocatedPtrs.single()
        assertTrue(heap.freedPtrs.isEmpty())

        pcm.release()
        assertEquals(1, heap.freeCount)
        assertEquals(listOf(firstPtr), heap.freedPtrs)

        out.fill(UNTOUCHED)
        assertEquals(1, pcm.play(2, out))
        assertContentEquals(expected, out)
        assertEquals(2, heap.mallocCount)
        assertEquals(1, heap.freeCount)
        val secondPtr = heap.allocatedPtrs.last()
        assertNotEquals(firstPtr, secondPtr)
        assertEquals(listOf(firstPtr), heap.freedPtrs)

        pcm.release()
        assertEquals(2, heap.freeCount)
        assertEquals(listOf(firstPtr, secondPtr), heap.freedPtrs)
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
    fun zeroFramesOrNoRoomSkipsRenderingAndOutOfRangeOffsetsAreRejected() {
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

    @Test
    fun readsFromASharedArrayBufferBackedHeapWhenTheRuntimeHasOne() {
        val shared: dynamic =
            js("typeof SharedArrayBuffer === 'undefined' ? null : new Int16Array(new SharedArrayBuffer(64 * 2))")
        if (shared == null) return
        val heap = shared.unsafeCast<Int16Array>()
        val pcm = WasmPcmOut(
            malloc = { 4 },
            free = { },
            heap16 = { heap },
            render = { ptr, _ ->
                val view = Int16Array(heap.buffer, ptr, 4)
                for (i in 0 until 4) view[i] = (71 + i).toShort()
                2
            },
            failIfError = { error("unexpected core error") },
        )
        val out = ShortArray(4) { UNTOUCHED }
        assertEquals(2, pcm.play(2, out))
        assertContentEquals(shortArrayOf(71, 72, 73, 74), out)
    }

    private class FakeHeap {
        var data = Int16Array(ArrayBuffer(64 * Short.SIZE_BYTES))
        var mallocCount = 0
        var freeCount = 0
        var lastMallocBytes = 0
        val allocatedPtrs = mutableListOf<Int>()
        val freedPtrs = mutableListOf<Int>()
        private var nextPtr = 4

        fun pcm(
            failIfError: () -> Unit = { error("unexpected core error") },
            render: (targetPtr: Int, frames: Int) -> Int,
        ) = WasmPcmOut(
            malloc = { bytes ->
                mallocCount++
                lastMallocBytes = bytes
                val ptr = nextPtr
                nextPtr += 32
                allocatedPtrs.add(ptr)
                ptr
            },
            free = { ptr ->
                freeCount++
                freedPtrs.add(ptr)
            },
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

    private companion object {
        const val UNTOUCHED: Short = 99

        fun expectedOut(size: Int, vararg prefix: Short) =
            ShortArray(size) { if (it < prefix.size) prefix[it] else UNTOUCHED }
    }
}
