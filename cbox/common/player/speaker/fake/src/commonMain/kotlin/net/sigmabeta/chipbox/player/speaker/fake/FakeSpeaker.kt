package net.sigmabeta.chipbox.player.speaker.fake

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import net.sigmabeta.chipbox.player.speaker.Speaker
import net.sigmabeta.chipbox.player.speaker.SpeakerDebugInfo
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent

/**
 * Test [Speaker] — same shape as the test [net.sigmabeta.chipbox.player.generator.fake.FakeGenerator]:
 * events pushed by tests via [emit], every other method records the call. The other classes in
 * this module ([net.sigmabeta.chipbox.player.speaker.file.FileSpeaker],
 * [net.sigmabeta.chipbox.player.speaker.text.TextSpeaker]) are production-quality runtime sinks;
 * this one is a test-only stub that records what the Director called.
 *
 * [currentPositionMsValue] is settable so tests can verify the Director stamps the right
 * position on emitted [net.sigmabeta.chipbox.player.director.ChipboxPlaybackState]s.
 */
class FakeSpeaker : Speaker {

    private val eventSink = MutableSharedFlow<SpeakerEvent>(
        replay = 0,
        onBufferOverflow = BufferOverflow.SUSPEND,
        extraBufferCapacity = 16,
    )
    private val debugInfo = MutableStateFlow(SpeakerDebugInfo())

    var currentPositionMsValue: Long = 0L

    var playCalls: Int = 0
    var prepareCalls: Int = 0
    var pauseCalls: Int = 0
    var stopCalls: Int = 0

    /** Seeks that the producer made. */
    var seekCalls: Int = 0
    val switchToCalls = mutableListOf<Long>()
    val playOutTrackCalls = mutableListOf<Long>()
    var discardRestCalls: Int = 0
    var releaseCalls: Int = 0
    val setDuckedCalls = mutableListOf<Boolean>()
    val setVolumeCalls = mutableListOf<Double>()
    val setNormalizationEnabledCalls = mutableListOf<Boolean>()
    val setFadeInEnabledCalls = mutableListOf<Boolean>()

    /** Push [event] into the events flow that the Director subscribes to in its `init`. */
    suspend fun emit(event: SpeakerEvent) = eventSink.emit(event)

    override fun events() = eventSink.asSharedFlow()
    override fun debugInfo() = debugInfo.asStateFlow()
    override fun currentPositionMs(): Long = currentPositionMsValue
    override fun release() {
        releaseCalls++
    }
    override fun play() {
        playCalls++
    }
    override fun prepareForPlayback() {
        prepareCalls++
    }
    override suspend fun pause() {
        pauseCalls++
    }
    override suspend fun stop() {
        stopCalls++
    }
    override suspend fun seek(moveProducer: suspend () -> Boolean): Boolean =
        moveProducer().also { if (it) seekCalls++ }
    override suspend fun switchTo(trackId: Long) {
        switchToCalls += trackId
    }
    override fun playOutTrack(trackId: Long) {
        playOutTrackCalls += trackId
    }
    override fun discardRest() {
        discardRestCalls++
    }
    override fun setDucked(ducked: Boolean) {
        setDuckedCalls += ducked
    }
    override fun setVolume(scale: Double) {
        setVolumeCalls += scale
    }
    override fun setNormalizationEnabled(enabled: Boolean) {
        setNormalizationEnabledCalls += enabled
    }
    override fun setFadeInEnabled(enabled: Boolean) {
        setFadeInEnabledCalls += enabled
    }
    override fun setVolumeModification(key: String, scale: Double) = Unit
    override fun clearVolumeModification(key: String) = Unit
}
