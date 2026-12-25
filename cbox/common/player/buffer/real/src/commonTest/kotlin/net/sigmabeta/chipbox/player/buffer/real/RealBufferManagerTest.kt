package net.sigmabeta.chipbox.player.buffer.real

import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.test.Test
import kotlin.test.assertEquals

class RealBufferManagerTest {
    private fun manager() = RealBufferManager(BluntHatchet())

    private fun audioBuffer(trackId: Long, sampleRate: Int) = AudioBuffer(
        trackId = trackId,
        sampleRate = sampleRate,
        frameIndex = 0L,
        data = ShortArray(RealBufferManager.BUFFER_SIZE_BYTES_DEFAULT / 2),
        fadeStartMs = 0L,
        fadeLengthMs = 0L,
    )

    /**
     * Regression for the "Set up buffers first!" crash: a consumer parked in
     * [RealBufferManager.waitForNextAudioBuffer] when [RealBufferManager.reset] nulls the pool
     * (a cold start in a surviving process) must ride out the transiently-null pool and resume
     * once the generator's [RealBufferManager.setSampleRate] rebuilds it — not throw.
     */
    @Test
    fun waitForNextAudioBuffer_awaitsRebuiltPool_afterResetWhileParked() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)

        // Park a consumer with no buffer queued: it falls through to waitForNextAudioBuffer.
        val received = async { manager.waitForNextAudioBuffer() }
        yield()

        // Cold-start reset closes the channel the consumer is parked on and nulls the pool.
        manager.reset()
        yield()

        // The generator rebuilds the pool and emits; the parked consumer must pick this up.
        manager.setSampleRate(SAMPLE_RATE)
        manager.sendAudioBuffer(audioBuffer(trackId = 7L, sampleRate = SAMPLE_RATE))

        assertEquals(7L, received.await().trackId)
    }

    /**
     * A consumer that awaits before any pool exists at all must suspend, then deliver the first
     * buffer once [RealBufferManager.setSampleRate] sets the pool up.
     */
    @Test
    fun waitForNextAudioBuffer_awaitsInitialPoolSetup() = runTest {
        val manager = manager()

        val received = async { manager.waitForNextAudioBuffer() }
        yield()

        manager.setSampleRate(SAMPLE_RATE)
        manager.sendAudioBuffer(audioBuffer(trackId = 3L, sampleRate = SAMPLE_RATE))

        assertEquals(3L, received.await().trackId)
    }

    /** A plain rate swap still wakes a parked consumer onto the new channel. */
    @Test
    fun waitForNextAudioBuffer_followsRateSwap() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)

        val received = async { manager.waitForNextAudioBuffer() }
        yield()

        manager.setSampleRate(OTHER_SAMPLE_RATE)
        manager.sendAudioBuffer(audioBuffer(trackId = 11L, sampleRate = OTHER_SAMPLE_RATE))

        assertEquals(11L, received.await().trackId)
    }

    /**
     * The consume loop gave back one array of the old pool after a rate change, and the new pool then had
     * one too many: the last array to come back at the end of the track had no room, and waited for it
     * on a channel that the next rate change abandoned.
     */
    @Test
    fun recycleShortArray_neverParksTheConsumer_whenAnOldArrayComesBackAfterARateChange() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        manager.produce(trackId = 1L, sampleRate = SAMPLE_RATE, count = 1)
        val held = manager.waitForNextAudioBuffer()

        manager.setSampleRate(OTHER_SAMPLE_RATE)
        val capacity = manager.debugInfo().value.capacity
        manager.produce(trackId = 2L, sampleRate = OTHER_SAMPLE_RATE, count = capacity)
        val heard = mutableListOf<Long>()
        val consumer = launch {
            manager.recycleShortArray(held.data)
            repeat(capacity + 1) {
                val buffer = manager.waitForNextAudioBuffer()
                heard += buffer.trackId
                manager.recycleShortArray(buffer.data)
            }
        }
        testScheduler.advanceUntilIdle()

        manager.setSampleRate(SAMPLE_RATE)
        manager.produce(trackId = 3L, sampleRate = SAMPLE_RATE, count = 1)

        withTimeout(TIMEOUT_MS) { consumer.join() }
        assertEquals(List(capacity) { 2L } + 3L, heard)
    }

    /** However many rate changes the consumer holds an array across, no pool gets more than its own. */
    @Test
    fun recycleShortArray_neverGrowsAPool_overManyRateChanges() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)

        repeat(20) { index ->
            val old = manager.getNextEmptyBuffer()
            manager.setSampleRate(if (index % 2 == 0) OTHER_SAMPLE_RATE else SAMPLE_RATE)
            val capacity = manager.debugInfo().value.capacity
            val borrowed = manager.getNextEmptyBuffer()

            manager.recycleShortArray(old)

            assertEquals(capacity - 1, manager.debugInfo().value.emptyArraysAvailable)
            manager.recycleShortArray(borrowed)
            assertEquals(capacity, manager.debugInfo().value.emptyArraysAvailable)
        }

        assertEquals(manager.debugInfo().value.capacity, manager.borrowAll())
    }

    @Test
    fun recycleShortArray_dropsTheArray_afterReset() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        val old = manager.getNextEmptyBuffer()

        manager.reset()
        manager.recycleShortArray(old)

        assertEquals(0, manager.debugInfo().value.emptyArraysAvailable)
    }

    /** Borrow, fill and send [count] buffers, as the generator does. */
    private suspend fun RealBufferManager.produce(trackId: Long, sampleRate: Int, count: Int) =
        repeat(count) { index ->
            sendAudioBuffer(
                audioBuffer(trackId, sampleRate).copy(
                    frameIndex = index.toLong(),
                    data = getNextEmptyBuffer(),
                ),
            )
        }

    /** Borrow every array there is, and return how many that was. */
    private suspend fun RealBufferManager.borrowAll(): Int {
        var count = 0
        while (withTimeoutOrNull(TIMEOUT_MS) { getNextEmptyBuffer() } != null) count++
        return count
    }

    private companion object {
        const val TIMEOUT_MS = 1_000L
        const val SAMPLE_RATE = 44_100
        const val OTHER_SAMPLE_RATE = 32_000
    }
}
