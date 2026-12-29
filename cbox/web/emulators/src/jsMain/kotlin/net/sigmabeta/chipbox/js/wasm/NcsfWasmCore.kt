package net.sigmabeta.chipbox.js.wasm

/**
 * Low-level wrapper around [ChipboxNcsfModule], the same shape as [SsfWasmCore]: each owns one
 * emulator in the module ([WasmInstance]) and its own PCM staging buffer.
 */
class NcsfWasmCore(private val module: ChipboxNcsfModule) {

    private val instance = WasmInstance(
        create = { module._chipbox_ncsf_create() },
        destroy = { module._chipbox_ncsf_destroy(it) },
    )

    private val pcm = WasmPcmOut(
        malloc = { module._malloc(it) },
        free = { module._free(it) },
        heap16 = { module.HEAP16 },
        render = { target, frames -> instance.use(0) { module._chipbox_ncsf_play(it, target, frames) } },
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
            val rc = module._chipbox_ncsf_load_file(handle, ptr)
            if (rc != 0) error("ncsf: ${lastError()}")
        } finally {
            module._free(ptr)
        }
    }

    fun play(frames: Int, out: ShortArray, outOffset: Int = 0): Int = pcm.play(frames, out, outOffset)

    fun sampleRate(): Int =
        instance.use(DEFAULT_SAMPLE_RATE) { module._chipbox_ncsf_sample_rate(it) }

    fun teardown() {
        pcm.release()
        instance.release()
    }

    private fun failIfCoreReportedError() {
        val err = lastError()
        if (err.isNotBlank()) error("ncsf: $err")
    }

    private fun lastError(): String =
        instance.use("") { module.UTF8ToString(module._chipbox_ncsf_last_error(it)) }

    internal companion object {
        /** [sampleRate] when nothing is loaded. */
        const val DEFAULT_SAMPLE_RATE = 44_100
    }
}
