package net.sigmabeta.chipbox.js.wasm

import net.sigmabeta.chipbox.player.common.SHORTS_PER_FRAME
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int16Array

/**
 * Shared WASM-heap PCM output path for the emulator cores: one reusable staging buffer, filled by
 * the core's `render` export and bulk-copied straight into the caller's interleaved stereo 16-bit
 * buffer.
 *
 * The staging buffer is allocated on first use and reused across [play] calls, sized to the
 * largest frame request seen since the last release and grown on demand (freeing the old buffer
 * and allocating a larger one), so playback performs no `_malloc`/`_free` on the audio path and
 * no temporary `ShortArray`. Each core releases it on every `loadTrack` and `teardown`. [play]
 * re-derives the source view from [heap16] after every render: Emscripten memory growth keeps the
 * staging pointer (a byte offset) valid but replaces the heap's `ArrayBuffer`, so a cached view
 * would go stale. [release] frees the staging pointer and resets its capacity, so a reload can
 * never reuse freed memory.
 */
internal class WasmPcmOut(
    private val malloc: (bytes: Int) -> Int,
    private val free: (ptr: Int) -> Unit,
    private val heap16: () -> Int16Array,
    private val render: (targetPtr: Int, frames: Int) -> Int,
    private val failIfError: () -> Unit,
) {
    /** Staging pointer in the WASM heap (0 = none) and its capacity in frames. */
    private var pcmPtr = 0
    private var pcmFrames = 0

    /**
     * Render up to [frames] frames through [render] into the staging buffer and copy the produced
     * interleaved stereo samples into [out], starting at [outOffset] samples. Never writes past
     * [out] and leaves everything outside the produced samples untouched, preserving the
     * short-render contract of the native core. Returns the number of frames copied.
     *
     * A core that produces no frames (end of track, or an error) runs [failIfError] and returns 0.
     */
    fun play(frames: Int, out: ShortArray, outOffset: Int = 0): Int {
        require(outOffset in 0..out.size) { "outOffset $outOffset outside 0..${out.size}" }
        if (frames <= 0 || outOffset == out.size) return 0
        ensureCapacity(frames)

        val produced = render(pcmPtr, frames)
        if (produced <= 0) {
            failIfError()
            return 0
        }
        val samples = minOf(minOf(produced, frames) * SHORTS_PER_FRAME, out.size - outOffset)
        copyInto(out, outOffset, samples)
        return samples / SHORTS_PER_FRAME
    }

    /** Free the staging buffer; the next [play] allocates afresh. */
    fun release() {
        if (pcmPtr != 0) {
            free(pcmPtr)
            pcmPtr = 0
        }
        pcmFrames = 0
    }

    private fun ensureCapacity(frames: Int) {
        if (frames <= pcmFrames) return

        val bytes = frames.toLong() * SHORTS_PER_FRAME * Short.SIZE_BYTES
        if (bytes > Int.MAX_VALUE) error("PCM staging request too large: $frames frames")

        release()
        val ptr = malloc(bytes.toInt())
        if (ptr == 0) error("WASM heap exhausted: failed to allocate $bytes bytes for PCM output")
        pcmPtr = ptr
        pcmFrames = frames
    }

    /**
     * One WASM-heap → JS-heap copy. [out] is a Kotlin ShortArray, i.e. an Int16Array at the JS
     * level, so a typed-array `set` is a bulk copy — no temporary array, no element loop. The
     * source view is re-derived from [heap16] here, after the render, so memory growth during the
     * render cannot leave it pointing at the old `ArrayBuffer`.
     */
    private fun copyInto(out: ShortArray, outOffset: Int, samples: Int) {
        val dest = out.unsafeCast<Int16ArrayShim>()
        Int16Array(dest.buffer, dest.byteOffset + outOffset * Short.SIZE_BYTES, samples)
            .set(Int16Array(heap16().buffer, pcmPtr, samples))
    }
}

/**
 * Lets a Kotlin `ShortArray` be reinterpreted as the `Int16Array` that backs it, so [WasmPcmOut]
 * can bulk-copy into it with a typed-array `set`. Kotlin/JS arrays have no public typed-array
 * accessor; the same `unsafeCast` trick is used by `mirrorDirToMemfs` for `ByteArray`.
 */
private external class Int16ArrayShim {
    val buffer: ArrayBuffer
    val byteOffset: Int
}
