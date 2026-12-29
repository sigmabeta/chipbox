package net.sigmabeta.chipbox.utils

import kotlinx.coroutines.CoroutineDispatcher

/**
 * Single dedicated thread that every native-emulator call of playback is confined to.
 *
 * An app graph shares one emulator object per core between tracks, and an object has no internal
 * locking and may be driven by one thread at a time. So its `loadTrack` / `generateBuffer` /
 * `teardown` must never overlap across threads — a teardown that frees the core while another
 * track's render-ahead writer is mid-`generateBuffer` is a use-after-free that crashes the native
 * core (seen as SIGSEGV in the GBA/USF cores during rapid track skips). Routing all of them through
 * this one dispatcher serialises them, which is also the single-threaded access the
 * [net.sigmabeta.chipbox.player.emulators.Emulator] contract already assumes. A thread of its own
 * (not [CoroutineDispatcher.limitedParallelism]`(1)` over a pool) so that long native calls take no
 * pool thread. JS has a single event-loop thread already, so no confinement.
 *
 * App-local on purpose: SAGE's injected `SageDispatchers` (which carries disk, computation and main
 * work) has no slot for a confinement thread.
 */
expect val emulatorDispatcher: CoroutineDispatcher
