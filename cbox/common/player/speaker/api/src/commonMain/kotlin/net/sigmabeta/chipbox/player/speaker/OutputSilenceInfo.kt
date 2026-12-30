package net.sigmabeta.chipbox.player.speaker

/**
 * The silence an audio output played in the middle of the music, in output frames, since it was opened.
 * Silence that is meant to be there is left out: after the end, while paused, during a seek, and while
 * the speaker reports [SpeakerEvent.Buffering].
 */
data class OutputSilenceInfo(
    /** Frames the speaker had no audio for in time. */
    val shortfallFrames: Long,
    /** Frames the platform played as silence because audio reached it late, or null where it can't tell. */
    val underrunFrames: Long?,
)
