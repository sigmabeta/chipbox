package net.sigmabeta.chipbox.player.speaker

/**
 * Things the [Speaker] reports back as it consumes the audio queue. Observed by the
 * [net.sigmabeta.chipbox.player.director.Director] to drive playback-state transitions.
 */
sealed class SpeakerEvent {
    /** The sink can't take audio yet, and the speaker waits for it. The generator falls silent meanwhile
     *  through no fault of its own, as nobody takes its buffers. The wait is over with the next event of
     *  any other kind. */
    data object Starting : SpeakerEvent()

    /** The sink failed for good, for the reason [cause]. [message] is diagnostic text for logs. */
    data class Error(
        val message: String,
        val cause: SpeakerErrorCause = SpeakerErrorCause.Failed,
    ) : SpeakerEvent()

    /** The speaker has crossed a track boundary: a buffer arrived whose `trackId` differs from the
     *  previous one, or that starts the same track over (a repeat, or the same track twice in a row).
     *  The director uses this to update displayed metadata and the queue's highlighted slot. */
    data class TrackChange(
        val trackId: Long
    ) : SpeakerEvent()

    /** The speaker has nothing to play: no buffer is queued, and the sink has played what it held.
     *  Indicates an underrun, the end of what was rendered, or the initial pre-roll before playback
     *  starts. [positionMs] is the speaker's play head at that moment. */
    data class Buffering(val positionMs: Long) : SpeakerEvent()

    /** A buffer was written to the sink. When that is what failed, [Error] comes first.
     *  [positionMs] is sampled right after the write, so consecutive Playing emissions
     *  carry monotonically advancing positions — this also keeps `distinctUntilChanged()` from
     *  collapsing them, so playback-state observers see live position updates instead of one
     *  stuck value.
     *
     *  [trackId] is the buffer's track, and [trackLengthMs] the length this play of it has, without the
     *  fade: a loop search can change that while the track plays, and the next play may have another.
     *  Null when unknown. */
    data class Playing(
        val positionMs: Long,
        val trackId: Long? = null,
        val trackLengthMs: Long? = null,
    ) : SpeakerEvent()
}
