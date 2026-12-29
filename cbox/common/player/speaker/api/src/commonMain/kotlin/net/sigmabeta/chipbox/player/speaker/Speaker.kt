package net.sigmabeta.chipbox.player.speaker

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Consumer side of the playback pipeline. Pulls audio buffers from the upstream producer
 * (Generator → buffer manager → Speaker) and writes them to a sink.
 *
 * Production wiring (Android + JVM apps) goes through [BaseSpeaker], whose subclasses pick the
 * sink: [net.sigmabeta.chipbox.player.speaker.real.RealSpeaker] plays through SAGE's Oboe
 * output on Android, the JVM counterpart through SAGE's `SourceDataLine` output,
 * [net.sigmabeta.chipbox.player.speaker.file.FileSpeaker] writes to a WAV file, and
 * [net.sigmabeta.chipbox.player.speaker.text.TextSpeaker] writes a level diagram to stdout.
 * Tests can implement this interface directly to drive the
 * [net.sigmabeta.chipbox.player.director.Director] without dragging the rest of the pipeline in.
 */
interface Speaker {

    /** Hot event stream of [SpeakerEvent]s — buffering, playing, track-change, errors.
     *  Consumed by [net.sigmabeta.chipbox.player.director.Director]. */
    fun events(): SharedFlow<SpeakerEvent>

    /** Observational diagnostics for the debug PlaybackStatus screen. */
    fun debugInfo(): StateFlow<SpeakerDebugInfo>

    /**
     * Milliseconds played within the currently-loaded track, derived from the sink's play head.
     * Sinks that don't track a play head (test/file sinks) return 0.
     */
    fun currentPositionMs(): Long

    /** Cancel the speaker's owning coroutine scope. After [release] the speaker is unusable —
     *  call only at app shutdown. */
    fun release()

    /** Start the consume loop if it isn't already running. */
    fun play()

    /**
     * Open/unlock the audio sink from inside the user's play gesture, before any asynchronous
     * pipeline work starts.
     *
     * Only the browser needs this: its `AudioContext` must be created and `resume()`d while the
     * click handler is still on the stack (Safari otherwise keeps the context suspended and the
     * first playback is silent). Device sinks are ready synchronously and leave the default no-op.
     *
     * Called synchronously from [net.sigmabeta.chipbox.player.director.Director.request] for
     * play-starting requests — never from the consume loop, where the gesture is already gone.
     */
    fun prepareForPlayback() = Unit

    /** Cancel the consume loop without releasing the sink — the speaker can be resumed with
     *  [play]. */
    suspend fun pause()

    /** Cancel the consume loop, reset speaker state, and tear down the sink. */
    suspend fun stop()

    /** Cancel the consume loop, drain pending buffers, let [moveProducer] make the seek in the producer, flush
     *  the sink, and restart consumption. Nothing is consumed while the producer moves, so all of what it
     *  renders from the target on is played, and nothing of what was in flight before.
     *
     *  [moveProducer] returns whether the producer has moved. If not, this returns false as well, and leaves
     *  the consume loop stopped, with what the sink holds still in it.
     *
     *  What was reported of the audio before is delivered to a collector on
     *  the caller's single-threaded dispatcher before this returns, and nothing of the audio after. */
    suspend fun seek(moveProducer: suspend () -> Boolean = { true }): Boolean

    /** Like [seek], but for a forced *track* change: discards every buffer that isn't from
     *  [trackId] until the new track's first buffer arrives, then announces the change. */
    suspend fun switchTo(trackId: Long)

    /** Play [trackId], the track being heard, to its end, and discard whatever is queued after it, up to the
     *  next [switchTo], [seek] or [stop]. It doesn't interrupt what is played, and holds through a pause.
     *  [SpeakerEvent.Buffering] says when that end was reached. If the speaker is past the track already,
     *  which it has reported then, it plays nothing more; but when that is the same track starting over,
     *  it can't tell, and has to be told with [discardRest]. */
    fun playOutTrack(trackId: Long)

    /** The track of [playOutTrack] was over when that was called: discard all that is still queued, up to the
     *  same point. Does nothing without a [playOutTrack] before it. */
    fun discardRest()

    /** Duck output to 50% while [ducked] (transient OS audio-focus loss), restoring full
     *  volume when not. */
    fun setDucked(ducked: Boolean)

    /** Set an arbitrary master output volume; `1.0` leaves audio unchanged, `0.0` silences it,
     *  `1.5` boosts it by 50%. Independent of the fade-out and of ducking. */
    fun setVolume(scale: Double)

    /** Enable or disable loudness normalization. When disabled, tracks play at their raw measured
     *  loudness; when enabled, quiet tracks are raised and loud ones lowered toward a target. */
    fun setNormalizationEnabled(enabled: Boolean)

    /** Enable or disable the short fade-in at the start of each track (muffles loud glitchy noises
     *  some emulators emit on the first frames). When disabled, tracks start at full volume. */
    fun setFadeInEnabled(enabled: Boolean)

    /** Register an arbitrary, independently-keyed volume modification. */
    fun setVolumeModification(key: String, scale: Double)

    /** Remove a previously registered [setVolumeModification]. */
    fun clearVolumeModification(key: String)
}
