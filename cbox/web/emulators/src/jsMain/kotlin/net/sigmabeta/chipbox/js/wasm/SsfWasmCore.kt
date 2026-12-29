package net.sigmabeta.chipbox.js.wasm

/**
 * Low-level wrapper around [ChipboxSsfModule]. Path-based load (psflib reads via `fopen` →
 * Emscripten MEMFS); PCM-out is copied straight into the caller's destination from one reusable
 * WASM-heap staging buffer through [WasmPcmOut].
 *
 * Each owns one emulator in the module ([WasmInstance]) and its own PCM staging buffer, so several
 * can take turns on one module.
 *
 * The caller (`WasmSsfEmulator`) is responsible for mirroring the staged track directory into
 * MEMFS before `loadTrack(path)` — see [mirrorDirToMemfs].
 */
class SsfWasmCore(private val module: ChipboxSsfModule) {

    private val instance = WasmInstance(
        create = { module._chipbox_ssf_create() },
        destroy = { module._chipbox_ssf_destroy(it) },
    )

    private val pcm = WasmPcmOut(
        malloc = { module._malloc(it) },
        free = { module._free(it) },
        heap16 = { module.HEAP16 },
        render = { target, frames -> instance.use(0) { module._chipbox_ssf_play(it, target, frames) } },
        failIfError = ::failIfCoreReportedError,
    )

    fun loadTrack(path: String) {
        pcm.release()
        val handle = instance.renew()

        // C string in the WASM heap. `lengthBytesUTF8` excludes the NUL; +1 for the terminator.
        val byteLen = module.lengthBytesUTF8(path) + 1
        val ptr = module._malloc(byteLen)
        if (ptr == 0) error("WASM heap exhausted: failed to allocate $byteLen bytes for path string")
        try {
            module.stringToUTF8(path, ptr, byteLen)
            val rc = module._chipbox_ssf_load_file(handle, ptr)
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

    fun sampleRate(): Int =
        instance.use(DEFAULT_SAMPLE_RATE) { module._chipbox_ssf_sample_rate(it) }

    fun teardown() {
        // Free before the core tears down: the next loadTrack must allocate afresh rather than
        // reuse a pointer into freed WASM heap.
        pcm.release()
        instance.release()
    }

    private fun failIfCoreReportedError() {
        val err = lastError()
        if (err.isNotBlank()) error("ssf core: $err")
    }

    private fun lastError(): String =
        instance.use("") { module.UTF8ToString(module._chipbox_ssf_last_error(it)) }

    internal companion object {
        /** [sampleRate] when nothing is loaded. */
        const val DEFAULT_SAMPLE_RATE = 44_100
    }
}
