package net.sigmabeta.chipbox.js.wasm

/**
 * Low-level wrapper around [ChipboxPsfModule]: path-based load (psflib reads through `fopen` →
 * MEMFS), PCM output copied straight into the caller's buffer through [WasmPcmOut]. Each
 * `PsfWasmCore` owns one emulator in the module ([WasmInstance]) and its own PCM staging buffer.
 */
class PsfWasmCore(private val module: ChipboxPsfModule) {

    private val instance = WasmInstance(
        create = { module._chipbox_psf_create() },
        destroy = { module._chipbox_psf_destroy(it) },
    )

    private val pcm = WasmPcmOut(
        malloc = { module._malloc(it) },
        free = { module._free(it) },
        heap16 = { module.HEAP16 },
        render = { target, frames -> instance.use(0) { module._chipbox_psf_play(it, target, frames) } },
        failIfError = ::failIfCoreReportedError,
    )

    fun loadTrack(path: String) {
        pcm.release()
        val handle = instance.renew()
        val byteLen = module.lengthBytesUTF8(path) + 1
        val ptr = module._malloc(byteLen)
        if (ptr == 0) error("WASM heap exhausted: failed to allocate $byteLen bytes for path string")
        try {
            module.stringToUTF8(path, ptr, byteLen)
            val rc = module._chipbox_psf_load_file(handle, ptr)
            if (rc != 0) error("slopsf: ${lastError()}")
        } finally {
            module._free(ptr)
        }
    }

    fun play(frames: Int, out: ShortArray, outOffset: Int = 0): Int = pcm.play(frames, out, outOffset)

    fun sampleRate(): Int = instance.use(DEFAULT_SAMPLE_RATE) { module._chipbox_psf_sample_rate(it) }

    fun teardown() {
        pcm.release()
        instance.release()
    }

    private fun failIfCoreReportedError() {
        val err = lastError()
        if (err.isNotBlank()) error("slopsf: $err")
    }

    private fun lastError(): String =
        instance.use("") { module.UTF8ToString(module._chipbox_psf_last_error(it)) }

    internal companion object {
        /** [sampleRate] when nothing is loaded. */
        const val DEFAULT_SAMPLE_RATE = 44_100
    }
}
