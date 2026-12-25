package net.sigmabeta.chipbox.player.common

/**
 * The failure text for a render whose core stopped producing frames, or null when the track ended
 * cleanly: [error] is the core's own error, [isOver] its declared end-of-track, and
 * [hasCommittedAudio] whether any audible frame was committed before it stopped.
 *
 * A stop with no core error, not declared over and with nothing committed yet is the shared
 * [NO_AUDIO_ERROR_MESSAGE] — a core that halts before its first audible frame must fail the track
 * instead of sealing an empty cache entry. A declared end or a stop after committed audio ends the
 * track normally.
 */
fun renderStopError(error: String?, isOver: Boolean, hasCommittedAudio: Boolean): String? = when {
    isOver -> null
    error != null -> error
    hasCommittedAudio -> null
    else -> NO_AUDIO_ERROR_MESSAGE
}
