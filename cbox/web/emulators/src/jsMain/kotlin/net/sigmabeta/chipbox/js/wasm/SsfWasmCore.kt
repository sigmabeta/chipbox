package net.sigmabeta.chipbox.js.wasm

/**
 * Low-level wrapper around [ChipboxSsfModule]. Path-based load (psflib reads via `fopen` →
 * Emscripten MEMFS); PCM-out is copied straight into the caller's destination from one reusable
 * WASM-heap staging buffer through [WasmPcmOut].
 *
 * The caller (`WasmSsfEmulator`) is responsible for mirroring the staged track directory into
 * MEMFS before `loadTrack(path)` — see [mirrorDirToMemfs].
 */
class SsfWasmCore(private val module: ChipboxSsfModule) {

    private val pcm = WasmPcmOut(
        malloc = { module._malloc(it) },
        free = { module._free(it) },
        heap16 = { module.HEAP16 },
        render = { target, frames -> module._chipbox_ssf_play(target, frames) },
        failIfError = ::failIfCoreReportedError,
    )

    fun loadTrack(path: String) {
        // The native loadFile() tears the previous track down, so any staged PCM buffer is dead.
        pcm.release()

        // C string in the WASM heap. `lengthBytesUTF8` excludes the NUL; +1 for the terminator.
        val byteLen = module.lengthBytesUTF8(path) + 1
        val ptr = module._malloc(byteLen)
        if (ptr == 0) error("WASM heap exhausted: failed to allocate $byteLen bytes for path string")
        try {
            module.stringToUTF8(path, ptr, byteLen)
            val rc = module._chipbox_ssf_load_file(ptr)
            if (rc != 0) error("ssf core: ${lastError()}")
        } finally {
            module._free(ptr)
        }
    }

    /**
     * Render up to [frames] frames into [out] and return the number of frames copied. Copies at
     * most the requested frame count and never writes past [out], preserving the short-render
     * contract of the native core.
     */
    fun play(frames: Int, out: ShortArray, outOffset: Int = 0): Int = pcm.play(frames, out, outOffset)

    fun sampleRate(): Int = module._chipbox_ssf_sample_rate()

    fun teardown() {
        // Free before the core tears down: the next loadTrack must allocate afresh rather than
        // reuse a pointer into freed WASM heap.
        pcm.release()
        module._chipbox_ssf_teardown()
    }

    private fun failIfCoreReportedError() {
        val err = lastError()
        if (err.isNotBlank()) error("ssf core: $err")
    }

    private fun lastError(): String = module.UTF8ToString(module._chipbox_ssf_last_error())
}
