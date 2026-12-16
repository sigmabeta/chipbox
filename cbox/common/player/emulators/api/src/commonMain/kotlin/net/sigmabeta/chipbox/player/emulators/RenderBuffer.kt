package net.sigmabeta.chipbox.player.emulators

/**
 * Frames per emulator core call: the in-process cache writer, the worker's chunked render and the
 * worker's render-probe all read and write buffers of this many frames, so they stay in step.
 */
const val RENDER_BUFFER_FRAMES = 4096
