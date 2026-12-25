package net.sigmabeta.chipbox.player.director

import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.strings.api.ChipboxStringId

/** The user-facing text for a playback failure [reason]; every surface that shows one uses this. */
fun playbackErrorStringId(reason: PlaybackErrorReason): ChipboxStringId = when (reason) {
    PlaybackErrorReason.TRACK_FAILED -> ChipboxStringId.PLAYBACK_ERROR_TRACK_FAILED
    PlaybackErrorReason.NO_AUDIO -> ChipboxStringId.PLAYBACK_ERROR_NO_AUDIO
    PlaybackErrorReason.STALLED -> ChipboxStringId.PLAYBACK_ERROR_STALLED
    PlaybackErrorReason.AUDIO_OUTPUT_FAILED -> ChipboxStringId.PLAYBACK_ERROR_AUDIO_OUTPUT_FAILED
    PlaybackErrorReason.TOO_MANY_FAILURES -> ChipboxStringId.PLAYBACK_ERROR_TOO_MANY_FAILURES
    PlaybackErrorReason.METADATA_UNAVAILABLE -> ChipboxStringId.PLAYBACK_ERROR_METADATA_UNAVAILABLE
    PlaybackErrorReason.INVALID_SESSION -> ChipboxStringId.PLAYBACK_ERROR_INVALID_SESSION
    PlaybackErrorReason.NO_TRACK_TO_PLAY -> ChipboxStringId.PLAYBACK_ERROR_NO_TRACK_TO_PLAY
}
