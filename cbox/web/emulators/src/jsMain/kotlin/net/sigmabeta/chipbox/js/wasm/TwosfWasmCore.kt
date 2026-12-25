package net.sigmabeta.chipbox.js.wasm

class TwosfWasmCore(private val module: ChipboxTwosfModule) {

    private val pcm = WasmPcmOut(
        malloc = { module._malloc(it) },
        free = { module._free(it) },
        heap16 = { module.HEAP16 },
        render = { target, frames -> module._chipbox_twosf_play(target, frames) },
        failIfError = ::failIfCoreReportedError,
    )

    fun loadTrack(path: String) {
        pcm.release()
        val byteLen = module.lengthBytesUTF8(path) + 1
        val ptr = module._malloc(byteLen)
        if (ptr == 0) error("WASM heap exhausted: failed to allocate $byteLen bytes for path string")
        try {
            module.stringToUTF8(path, ptr, byteLen)
            val rc = module._chipbox_twosf_load_file(ptr)
            if (rc != 0) error("vio2sf: ${lastError()}")
        } finally {
            module._free(ptr)
        }
    }

    fun play(frames: Int, out: ShortArray, outOffset: Int = 0): Int = pcm.play(frames, out, outOffset)

    fun sampleRate(): Int = module._chipbox_twosf_sample_rate()

    fun teardown() {
        pcm.release()
        module._chipbox_twosf_teardown()
    }

    private fun failIfCoreReportedError() {
        val err = lastError()
        if (err.isNotBlank()) error("vio2sf: $err")
    }

    private fun lastError(): String = module.UTF8ToString(module._chipbox_twosf_last_error())
}
