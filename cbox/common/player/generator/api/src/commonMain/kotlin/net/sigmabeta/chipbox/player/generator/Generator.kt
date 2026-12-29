package net.sigmabeta.chipbox.player.generator

import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Producer side of the playback pipeline. Resolves a track id to bytes via the configured
 * repository + content-source registry, decodes it to PCM, and pushes the result into a
 * downstream buffer manager for a [net.sigmabeta.chipbox.player.speaker.Speaker] to consume.
 *
 * Production wiring (Android + JVM apps) goes through [BaseGenerator], whose two subclasses
 * pick the decoding path: [net.sigmabeta.chipbox.player.generator.real.RealGenerator] dispatches
 * across the available native emulators with a render-ahead cache;
 * [net.sigmabeta.chipbox.player.generator.fake.SynthGenerator] uses an in-process synth. Tests
 * can implement this interface directly to drive the
 * [net.sigmabeta.chipbox.player.director.Director] without dragging the rest of the pipeline in.
 *
 * ### Threading
 * The generation loop runs on a single coroutine ([BaseGenerator] uses its constructor's
 * `dispatcher`). [play], [pause], [stop], and [seek] manipulate that job; calls from any
 * thread are safe but non-atomic with respect to each other.
 *
 * ### Track transitions
 * [startTrack] queues the next track id and starts the loop if it isn't running. When a track
 * ends naturally, the loop emits [GeneratorEvent.TrackChange] and waits for the next id from
 * the director.
 */
interface Generator {

    /** Hot event stream of [GeneratorEvent]s — loading, emitting buffers, errors, track-change
     *  requests. Consumed by [net.sigmabeta.chipbox.player.director.Director]. */
    fun events(): SharedFlow<GeneratorEvent>

    /** Observational diagnostics for the debug PlaybackStatus screen. */
    fun debugInfo(): StateFlow<GeneratorDebugInfo>

    /** Cancel the generator's owning coroutine scope. After [release] the generator is unusable
     *  — call only at app shutdown. */
    fun release()

    /** Queue [trackId] as the next track. If the loop isn't running, start it; the queued id
     *  is consumed at the next buffer boundary. Suspends only until the channel send succeeds. */
    suspend fun startTrack(trackId: Long)

    /** Start the generation loop if it isn't already running. Safe to call repeatedly. */
    fun play()

    /** Cancel the generation loop without tearing down the current track state. The loop can
     *  be resumed with [play] or [startTrack]. */
    fun pause()

    /** Cancel the generation loop and tear down the current track. */
    suspend fun stop()

    /** Reposition playback within the current track to [positionMs]. Takes effect at the next
     *  buffer boundary, and nothing rendered before is handed to the speaker any more; the caller makes this
     *  call from [net.sigmabeta.chipbox.player.speaker.Speaker.seek], which sees to what the speaker
     *  already has. False when it comes too late: the track had ended, which was reported
     *  ([GeneratorEvent.TrackChange]) or is about to be, and the loop produces nothing more of it. */
    suspend fun seek(positionMs: Long): Boolean

    /**
     * Like [seek], for a position chosen when the track was shown as [chosenLengthMs] long, without the
     * fade: when the track is over at [positionMs] only because it is shorter by now, it starts from its
     * beginning instead. A position at or past the end shown then is still the end, and so is one in a track that
     * has the same length but less audio. Null when the length isn't known, which never restarts;
     * [REACHED_POSITION] for a position the track has been played to, so that it must be shorter now if it is over
     * there. A position before the end shown that is past the last sound only because the length includes the
     * silence the track opens with goes on that much earlier. Returns the position it goes on from, or null when
     * this comes too late.
     */
    suspend fun seekOrRestart(positionMs: Long, chosenLengthMs: Long?): Long? = positionMs.takeIf { seek(positionMs) }

    companion object {
        /** The length for [seekOrRestart] of a track that was longer than any it can have now. */
        const val REACHED_POSITION = Long.MAX_VALUE
    }
}
