package net.sigmabeta.chipbox.player.speaker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.sigmabeta.chipbox.player.buffer.AudioBuffer
import net.sigmabeta.chipbox.player.buffer.real.RealBufferManager
import net.sigmabeta.sage.logging.BluntHatchet

/** What the consume loop reports while the sink isn't ready for audio. */
@OptIn(ExperimentalCoroutinesApi::class)
class BaseSpeakerStartTest {

    @Test
    fun `waiting for the sink is reported once and before anything else`() = runTest {
        val speaker = newSpeaker(isReady = false)
        speaker.play()
        assertEquals(listOf<SpeakerEvent>(SpeakerEvent.Starting), speaker.events)

        speaker.isReady.value = true
        assertEquals(listOf(SpeakerEvent.Starting, SpeakerEvent.Buffering(0L)), speaker.events)
        speaker.release()
    }

    @Test
    fun `a sink that is ready is not reported as starting`() = runTest {
        val speaker = newSpeaker(isReady = true)
        speaker.play()

        assertEquals(listOf<SpeakerEvent>(SpeakerEvent.Buffering(0L)), speaker.events)
        speaker.release()
    }

    @Test
    fun `a wait that starts over after a pause is reported again`() = runTest {
        val speaker = newSpeaker(isReady = false)
        speaker.play()
        speaker.pause()
        speaker.play()

        assertEquals(listOf<SpeakerEvent>(SpeakerEvent.Starting, SpeakerEvent.Starting), speaker.events)
        speaker.release()
    }

    @Test
    fun `a sink that is blocked reports what was heard and not when it was last asked`() = runTest {
        val speaker = newSpeaker(isReady = false)
        speaker.positionMs = 1_500L
        speaker.isBlocked = true
        speaker.play()

        val error = SpeakerEvent.Error("blocked", SpeakerErrorCause.Blocked(positionMs = 1_500L))
        assertEquals(listOf(SpeakerEvent.Starting, error), speaker.events)
        speaker.release()
    }

    @Test
    fun `a sink that started over during the wait is waited for anew`() = runTest {
        val speaker = newSpeaker(isReady = false)
        speaker.startsOver = true
        speaker.play()
        assertEquals(listOf<SpeakerEvent>(SpeakerEvent.Starting, SpeakerEvent.Starting), speaker.events)

        speaker.isReady.value = true
        assertEquals(
            listOf(SpeakerEvent.Starting, SpeakerEvent.Starting, SpeakerEvent.Buffering(0L)),
            speaker.events,
        )
        speaker.release()
    }

    private fun TestScope.newSpeaker(isReady: Boolean): StartingSpeaker {
        val speaker = StartingSpeaker(MutableStateFlow(isReady), this)
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            speaker.events().collect { speaker.events += it }
        }
        return speaker
    }

    private class StartingSpeaker(
        val isReady: MutableStateFlow<Boolean>,
        scope: TestScope,
    ) : BaseSpeaker(
        RealBufferManager(BluntHatchet()),
        BluntHatchet(),
        UnconfinedTestDispatcher(scope.testScheduler),
        scope.testScheduler.timeSource,
    ) {
        val events = mutableListOf<SpeakerEvent>()

        override fun isSinkReady(): Boolean = isReady.value

        var positionMs = 0L
        var isBlocked = false

        /** The first wait ends without the sink being ready, as when a play replaces what was waited for. */
        var startsOver = false

        override suspend fun awaitSinkReady(): Boolean {
            if (startsOver) {
                startsOver = false
                return true
            }
            if (isBlocked) emitBlocked("blocked")
            return !isBlocked && isReady.first { it }
        }

        override fun readSinkPositionMs(): Long = positionMs

        override fun onAudioReceived(audio: AudioBuffer) = Unit

        override fun teardown() = Unit
    }
}
