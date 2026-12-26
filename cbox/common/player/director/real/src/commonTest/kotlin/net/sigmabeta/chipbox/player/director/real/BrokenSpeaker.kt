package net.sigmabeta.chipbox.player.director.real

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.ConsumerBufferManager
import net.sigmabeta.chipbox.player.speaker.BaseSpeaker
import net.sigmabeta.sage.logging.BluntHatchet

/** The real consume loop over an output that can't be opened: it fails on the first buffer it is given,
 *  as the device sinks do. */
internal class BrokenSpeaker(
    val buffers: QueuedBuffers,
    dispatcher: CoroutineDispatcher,
) : BaseSpeaker(buffers, BluntHatchet(), dispatcher) {
    override fun onAudioReceived(audio: AudioBuffer) = emitError("Audio output unavailable")

    override fun teardown() = Unit
}

/** The real consume loop over an output whose play head is at [positionMs]. */
internal class PlayingSpeaker(
    buffers: QueuedBuffers,
    dispatcher: CoroutineDispatcher,
    private val positionMs: Long,
) : BaseSpeaker(buffers, BluntHatchet(), dispatcher) {
    /** The track and first frame of each buffer that was played. */
    val played = mutableListOf<Pair<Long, Long>>()

    override fun onAudioReceived(audio: AudioBuffer) {
        played += audio.trackId to audio.frameIndex
    }

    override fun readSinkPositionMs(): Long = positionMs

    override fun teardown() = Unit
}

/** The real consume loop over an output that takes a while to start, as the browser's does. */
internal class SlowSpeaker(
    val buffers: QueuedBuffers,
    dispatcher: CoroutineDispatcher,
) : BaseSpeaker(buffers, BluntHatchet(), dispatcher) {
    private val isReady = MutableStateFlow<Boolean?>(null)
    var played = 0
        private set

    fun finishStarting() {
        isReady.value = true
    }

    fun failToStart() {
        isReady.value = false
        emitError("Audio output couldn't start")
    }

    override fun isSinkReady(): Boolean = isReady.value == true

    override suspend fun awaitSinkReady(): Boolean = isReady.filterNotNull().first()

    override fun hasAudioToPlay(): Boolean = played > 0

    override fun onAudioReceived(audio: AudioBuffer) {
        played++
    }

    override fun teardown() {
        if (isReady.value == false) isReady.value = null
    }
}

internal class QueuedBuffers : ConsumerBufferManager {
    private val full = Channel<AudioBuffer>(Channel.UNLIMITED)

    /** Holds the consume loop between writing a buffer and reporting it, as a write that blocks does:
     *  cancelling the loop doesn't end it. */
    var writing: CompletableDeferred<Unit>? = null

    suspend fun queue(trackId: Long, frameIndex: Long, sampleRate: Int = 44_100, frames: Int = 2) = full.send(
        AudioBuffer(trackId, sampleRate, frameIndex, ShortArray(frames * 2), fadeStartMs = 60_000L, fadeLengthMs = 0L),
    )

    override fun checkForNextAudioBuffer(): AudioBuffer? = full.tryReceive().getOrNull()

    override suspend fun waitForNextAudioBuffer(): AudioBuffer = full.receive()

    override suspend fun recycleShortArray(data: ShortArray) {
        withContext(NonCancellable) { writing?.await() }
    }

    override suspend fun drain() {
        while (full.tryReceive().isSuccess) {
            // draining
        }
    }
}
