package net.sigmabeta.chipbox.player.common

/**
 * How long the playback stack waits for something to go right before assuming it won't — the one
 * "this is how long we're willing to put up with funny business" knob.
 *
 * Two concerns share it:
 *  - the director's stall guard (the generator making no progress — no audio produced and, during
 *    a render-ahead wait, no advancing watermark), and
 *  - the shared [SilenceTracker] silence rule: this much continuous digital silence means the
 *    track has no more audio — abort with [NO_AUDIO_ERROR_MESSAGE] if no audible frame has
 *    played yet, or end the track at the start of the silent run once audio has started. The
 *    generator, the cache writer and perfbench's uncached drain all use it.
 *
 * Practically it's the same patience, so they share one number and can't drift apart.
 */
const val STALL_TIMEOUT_MS = 5_000L
