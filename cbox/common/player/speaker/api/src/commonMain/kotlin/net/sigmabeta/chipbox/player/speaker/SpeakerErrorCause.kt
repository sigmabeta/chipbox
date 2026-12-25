package net.sigmabeta.chipbox.player.speaker

/** Why a [SpeakerEvent.Error] ended playback, as far as it matters to how play goes on after it. */
sealed interface SpeakerErrorCause {
    /** The output broke, or couldn't be opened. */
    data object Failed : SpeakerErrorCause

    /** Nothing is broken, but the platform doesn't let the output play until the user asks again: a
     *  browser that keeps the page's audio suspended. [positionMs] is how much of the current track was
     *  heard, read before the sink is torn down. */
    data class Blocked(val positionMs: Long) : SpeakerErrorCause
}
