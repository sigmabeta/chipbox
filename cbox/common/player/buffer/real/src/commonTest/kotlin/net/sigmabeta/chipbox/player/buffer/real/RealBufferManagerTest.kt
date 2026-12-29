package net.sigmabeta.chipbox.player.buffer.real

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.sage.logging.BluntHatchet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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

        // Cold-start reset drops the pool while the consumer is parked.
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

    /** A consumer parked before a rate change gets the first buffer sent after it. */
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

    /** What was queued before a rate change is the end of the track before it, and is still to be heard. */
    @Test
    fun rateChange_keepsWhatWasQueued_inOrder() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        manager.produce(trackId = 1L, sampleRate = SAMPLE_RATE, count = 4)

        manager.setSampleRate(OTHER_SAMPLE_RATE)
        manager.produce(trackId = 2L, sampleRate = OTHER_SAMPLE_RATE, count = 2)

        assertEquals(6, manager.debugInfo().value.fullBuffersQueued)
        assertEquals(positions(1L, 4) + positions(2L, 2), manager.playAll())
        assertEquals(0, manager.debugInfo().value.fullBuffersQueued)
    }

    @Test
    fun twoQuickRateChanges_keepWhatWasQueued_inOrder() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        manager.produce(trackId = 1L, sampleRate = SAMPLE_RATE, count = 4)
        manager.setSampleRate(OTHER_SAMPLE_RATE)
        manager.produce(trackId = 2L, sampleRate = OTHER_SAMPLE_RATE, count = 1)

        manager.setSampleRate(SAMPLE_RATE)
        manager.produce(trackId = 3L, sampleRate = SAMPLE_RATE, count = 2)

        assertEquals(positions(1L, 4) + positions(2L, 1) + positions(3L, 2), manager.playAll())
        assertEquals(manager.debugInfo().value.capacity, manager.borrowAll())
    }

    /**
     * Tracks shorter than a pool never wait for an empty array when each has another rate. The queue
     * itself then holds the producer back, or it would run through the whole setlist.
     */
    @Test
    fun manyShortTracksOfAlternatingRates_holdTheProducerBack() = runTest {
        val manager = manager()
        var tracksSent = 0
        val producer = launch {
            repeat(100) { index ->
                val rate = if (index % 2 == 0) SAMPLE_RATE else OTHER_SAMPLE_RATE
                manager.setSampleRate(rate)
                manager.produce(trackId = index.toLong(), sampleRate = rate, count = 1)
                tracksSent++
            }
        }
        testScheduler.advanceUntilIdle()

        assertEquals(RealBufferManager.MAX_QUEUED_BUFFERS, tracksSent)
        assertEquals(List(100) { it.toLong() to 0L }, manager.playAll())
        producer.join()
    }

    @Test
    fun drain_afterARateChange_discardsOldAndNew() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        manager.produce(trackId = 1L, sampleRate = SAMPLE_RATE, count = 4)
        manager.setSampleRate(OTHER_SAMPLE_RATE)
        manager.produce(trackId = 2L, sampleRate = OTHER_SAMPLE_RATE, count = 2)

        withTimeout(TIMEOUT_MS) { manager.drain() }

        assertNull(manager.checkForNextAudioBuffer())
        assertEquals(0, manager.debugInfo().value.fullBuffersQueued)
        assertEquals(manager.debugInfo().value.capacity, manager.borrowAll())
    }

    @Test
    fun reset_afterARateChange_discardsOldAndNew() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        manager.produce(trackId = 1L, sampleRate = SAMPLE_RATE, count = 4)
        manager.setSampleRate(OTHER_SAMPLE_RATE)
        manager.produce(trackId = 2L, sampleRate = OTHER_SAMPLE_RATE, count = 2)

        manager.reset()
        manager.setSampleRate(OTHER_SAMPLE_RATE)

        assertNull(manager.checkForNextAudioBuffer())
        assertEquals(0, manager.debugInfo().value.fullBuffersQueued)
        assertEquals(manager.debugInfo().value.capacity, manager.borrowAll())
    }

    @Test
    fun discardBefore_dropsWhatIsQueuedAndWhatIsStillSentFromBeforeTheSeek() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        suspend fun send(trackId: Long, seek: Int) = manager.sendAudioBuffer(
            audioBuffer(trackId, SAMPLE_RATE).copy(data = manager.getNextEmptyBuffer(), seek = seek),
        )
        send(trackId = 1L, seek = 0)
        manager.discardBefore(1)
        send(trackId = 2L, seek = 0)
        send(trackId = 3L, seek = 1)

        val taken = manager.checkForNextAudioBuffer()
        assertEquals(3L, taken?.trackId)
        assertNull(manager.checkForNextAudioBuffer())
        manager.recycleShortArray(taken!!.data)
        assertEquals(0, manager.debugInfo().value.fullBuffersQueued)

        // The same for a consumer that is waiting already.
        val awaited = async { manager.waitForNextAudioBuffer() }
        testScheduler.runCurrent()
        send(trackId = 4L, seek = 0)
        testScheduler.runCurrent()
        send(trackId = 5L, seek = 1)
        val last = awaited.await()
        assertEquals(5L, last.trackId)
        manager.recycleShortArray(last.data)
        assertEquals(manager.debugInfo().value.capacity, manager.borrowAll())
    }

    @Test
    fun reset_letsAnotherProducerCountItsSeeksAfresh() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        manager.discardBefore(3)

        manager.reset()
        manager.setSampleRate(SAMPLE_RATE)
        manager.sendAudioBuffer(audioBuffer(trackId = 1L, sampleRate = SAMPLE_RATE))

        assertEquals(1L, manager.checkForNextAudioBuffer()?.trackId)
    }

    /** The director drains for a skip while the generator changes the rate for the next track. */
    @Test
    fun drain_racingARateChange_leavesNothingQueuedAndAWholePool() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        repeat(500) { index ->
            val oldRate = if (index % 2 == 0) SAMPLE_RATE else OTHER_SAMPLE_RATE
            val newRate = if (index % 2 == 0) OTHER_SAMPLE_RATE else SAMPLE_RATE
            manager.produce(trackId = 1L, sampleRate = oldRate, count = 5)

            withContext(Dispatchers.Default) {
                coroutineScope {
                    launch { manager.drain() }
                    launch { manager.setSampleRate(newRate) }
                }
            }

            assertNull(manager.checkForNextAudioBuffer())
            val info = manager.debugInfo().value
            assertEquals(newRate, info.sampleRate)
            assertEquals(0, info.fullBuffersQueued)
            assertEquals(info.capacity, info.emptyArraysAvailable)
        }
        assertEquals(manager.debugInfo().value.capacity, manager.borrowAll())
    }

    /** A pause can cancel the consumer when a buffer has been handed to it, but before it runs. */
    @Test
    fun cancelledConsumer_givesBackTheArrayItWasHanded() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        val capacity = manager.debugInfo().value.capacity

        repeat(capacity + 1) {
            val consumer = launch { manager.waitForNextAudioBuffer() }
            testScheduler.runCurrent()
            withTimeout(TIMEOUT_MS) { manager.produce(trackId = 1L, sampleRate = SAMPLE_RATE, count = 1) }

            consumer.cancelAndJoin()

            assertEquals(0, manager.debugInfo().value.fullBuffersQueued)
            assertEquals(capacity, manager.debugInfo().value.emptyArraysAvailable)
        }
        assertEquals(capacity, manager.borrowAll())
    }

    @Test
    fun cancelledProducer_givesBackTheArrayItWasWaitingToSend() = runTest {
        val manager = manager()
        manager.fillQueue()
        manager.setSampleRate(THIRD_SAMPLE_RATE)
        val producer = launch { manager.produce(trackId = 99L, sampleRate = THIRD_SAMPLE_RATE, count = 1) }
        testScheduler.runCurrent()

        producer.cancelAndJoin()

        val info = manager.debugInfo().value
        assertEquals(RealBufferManager.MAX_QUEUED_BUFFERS, info.fullBuffersQueued)
        assertEquals(info.capacity, info.emptyArraysAvailable)
        assertEquals(RealBufferManager.MAX_QUEUED_BUFFERS, manager.playAll().size)
        assertEquals(0, manager.debugInfo().value.fullBuffersQueued)
        assertEquals(info.capacity, manager.borrowAll())
    }

    /** Room came just before the cancellation, so the buffer is in the queue although send never returned. */
    @Test
    fun cancelledProducer_whoseBufferWasStillQueued_isCountedOnce() = runTest {
        val manager = manager()
        manager.fillQueue()
        manager.setSampleRate(THIRD_SAMPLE_RATE)
        val producer = launch { manager.produce(trackId = 99L, sampleRate = THIRD_SAMPLE_RATE, count = 1) }
        testScheduler.runCurrent()

        manager.checkForNextAudioBuffer()
        producer.cancelAndJoin()

        assertEquals(RealBufferManager.MAX_QUEUED_BUFFERS, manager.debugInfo().value.fullBuffersQueued)
        assertEquals(99L to 0L, manager.playAll().last())
        assertEquals(0, manager.debugInfo().value.fullBuffersQueued)
        assertEquals(manager.debugInfo().value.capacity, manager.borrowAll())
    }

    /** The consumer has been handed a buffer, but only gets to count it after the reset. */
    @Test
    fun reset_whileABufferIsBeingTaken_leavesTheCountRight() = runTest {
        val manager = manager()
        manager.setSampleRate(SAMPLE_RATE)
        val consumer = launch { manager.waitForNextAudioBuffer() }
        testScheduler.runCurrent()
        manager.produce(trackId = 1L, sampleRate = SAMPLE_RATE, count = 1)

        manager.reset()
        consumer.join()

        assertEquals(0, manager.debugInfo().value.fullBuffersQueued)
    }

    /** Fill the queue with one-buffer tracks of alternating rates. */
    private suspend fun RealBufferManager.fillQueue() = repeat(RealBufferManager.MAX_QUEUED_BUFFERS) { index ->
        val rate = if (index % 2 == 0) SAMPLE_RATE else OTHER_SAMPLE_RATE
        setSampleRate(rate)
        produce(trackId = index.toLong(), sampleRate = rate, count = 1)
    }

    private fun positions(trackId: Long, count: Int) = List(count) { trackId to it.toLong() }

    /** Take and give back buffers until none comes: the track and position of each. */
    private suspend fun RealBufferManager.playAll(): List<Pair<Long, Long>> {
        val heard = mutableListOf<Pair<Long, Long>>()
        while (true) {
            val buffer = withTimeoutOrNull(TIMEOUT_MS) { waitForNextAudioBuffer() } ?: return heard
            heard += buffer.trackId to buffer.frameIndex
            recycleShortArray(buffer.data)
        }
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
        const val THIRD_SAMPLE_RATE = 48_000
    }
}
