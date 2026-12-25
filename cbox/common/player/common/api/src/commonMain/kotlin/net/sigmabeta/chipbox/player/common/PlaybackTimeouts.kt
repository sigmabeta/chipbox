package net.sigmabeta.chipbox.player.common

/**
 * How long the playback stack waits for something to go right before assuming it won't — the one
 * "this is how long we're willing to put up with funny business" knob.
 *
 * Two concerns share it:
 *  - the director's stall guard (the generator making no progress — no audio produced and, during
 *    a render-ahead wait, no advancing watermark) once it has the track open; opening one may take
 *    longer, and
 *  - the shared [SilenceTracker] silence rule: this much continuous digital silence means the
 *    track has no more audio — abort with [NO_AUDIO_ERROR_MESSAGE] if no audible frame has
 *    played yet, or end the track once audio has started. A caller trims by dropping whole held
 *    silent buffers, so the last audible buffer is written whole: the track ends at the last
 *    audible buffer's end, keeping up to one writer buffer (4096 frames, ~93 ms at 44.1 kHz) of
 *    the silent run. The cache writer applies all of it, the generator its leading abort.
 *
 * Practically it's the same patience, so they share one number and can't drift apart.
 */
const val STALL_TIMEOUT_MS = 5_000L

/**
 * How long an audio output may take to start (the browser loads its worklet over the network) before the
 * speaker reports that it failed. The director doesn't hold the silence against the track meanwhile, and
 * waits [STALL_TIMEOUT_MS] longer than this before it reports the failure itself.
 */
const val OUTPUT_START_TIMEOUT_MS = 12_000L
