package net.sigmabeta.chipbox.js.wasm

/**
 * Low-level wrapper around [ChipboxPsfModule]. Identical shape to [SsfWasmCore] /
 * [UsfWasmCore] — path-based load (psflib reads through `fopen` → MEMFS), PCM output
 * copied straight into the caller's buffer through [WasmPcmOut].
 */
class PsfWasmCore(private val module: ChipboxPsfModule) {

    private val pcm = WasmPcmOut(
        malloc = { module._malloc(it) },
        free = { module._free(it) },
        heap16 = { module.HEAP16 },
        render = { target, frames -> module._chipbox_psf_play(target, frames) },
        failIfError = ::failIfCoreReportedError,
    )

    fun loadTrack(path: String) {
        pcm.release()
        val byteLen = module.lengthBytesUTF8(path) + 1
        val ptr = module._malloc(byteLen)
        if (ptr == 0) error("WASM heap exhausted: failed to allocate $byteLen bytes for path string")
        try {
            module.stringToUTF8(path, ptr, byteLen)
            val rc = module._chipbox_psf_load_file(ptr)
            if (rc != 0) error("slopsf: ${lastError()}")
        } finally {
            module._free(ptr)
        }
    }

    fun play(frames: Int, out: ShortArray, outOffset: Int = 0): Int = pcm.play(frames, out, outOffset)

    fun sampleRate(): Int = module._chipbox_psf_sample_rate()

    fun teardown() {
        pcm.release()
        module._chipbox_psf_teardown()
    }

    private fun failIfCoreReportedError() {
        val err = lastError()
        if (err.isNotBlank()) error("slopsf: $err")
    }

    private fun lastError(): String = module.UTF8ToString(module._chipbox_psf_last_error())
}
