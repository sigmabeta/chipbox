package net.sigmabeta.chipbox.player.common

/**
 * Why playback failed, as a category the user can be told about. The UI turns a reason into text
 * through the string resources (the mapping lives beside the director's playback state), so the
 * player itself never carries user-facing wording.
 */
enum class PlaybackErrorReason {
    /** The track couldn't be loaded or its emulator failed while rendering it. */
    TRACK_FAILED,

    /** The track stayed silent past the shared silence timeout; see [NO_AUDIO_ERROR_MESSAGE]. */
    NO_AUDIO,

    /** Audio stopped flowing and the director's stall guard gave up on the track. */
    STALLED,

    /** The audio output (the platform sink) failed. */
    AUDIO_OUTPUT_FAILED,

    /** Several tracks in a row failed, so the director stopped the session. */
    TOO_MANY_FAILURES,

    /** The playing track's metadata couldn't be read. */
    METADATA_UNAVAILABLE,

    /** The session or its setlist went missing mid-playback. */
    INVALID_SESSION,

    /** A session started with nothing it could play. */
    NO_TRACK_TO_PLAY,
}

/**
 * A playback failure: the user-facing [reason], plus [detail], the diagnostic text (emulator
 * output, exception messages, counts) kept for logs, telemetry and debug surfaces. Show the
 * reason to the user, never the detail.
 */
data class PlaybackError(
    val reason: PlaybackErrorReason,
    val detail: String,
)
