package net.sigmabeta.chipbox.player.speaker

/**
 * Things the [Speaker] reports back as it consumes the audio queue. Observed by the
 * [net.sigmabeta.chipbox.player.director.Director] to drive playback-state transitions.
 */
sealed class SpeakerEvent {
    /** The sink reported a fatal write error. */
    data class Error(
        val message: String
    ) : SpeakerEvent()

    /** The speaker has crossed a track boundary: a buffer arrived whose `trackId` differs from the
     *  previous one, or that starts the same track over (a repeat, or the same track twice in a row).
     *  The director uses this to update displayed metadata and the queue's highlighted slot. */
    data class TrackChange(
        val trackId: Long
    ) : SpeakerEvent()

    /** The queue was empty when the speaker tried to pull. Indicates an underrun (or the
     *  initial pre-roll before playback starts). [positionMs] is the speaker's play head at
     *  the moment of the underrun. */
    data class Buffering(val positionMs: Long) : SpeakerEvent()

    /** A buffer was written to the sink. When that is what failed, [Error] comes first.
     *  [positionMs] is sampled right after the write, so consecutive Playing emissions
     *  carry monotonically advancing positions — this also keeps `distinctUntilChanged()` from
     *  collapsing them, so playback-state observers see live position updates instead of one
     *  stuck value. */
    data class Playing(val positionMs: Long) : SpeakerEvent()
}
