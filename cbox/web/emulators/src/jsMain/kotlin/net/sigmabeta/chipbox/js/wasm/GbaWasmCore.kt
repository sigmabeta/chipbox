package net.sigmabeta.chipbox.js.wasm

class GbaWasmCore(private val module: ChipboxGbaModule) {

    private val instance = WasmInstance(
        create = { module._chipbox_gba_create() },
        destroy = { module._chipbox_gba_destroy(it) },
    )

    private val pcm = WasmPcmOut(
        malloc = { module._malloc(it) },
        free = { module._free(it) },
        heap16 = { module.HEAP16 },
        render = { target, frames -> instance.use(0) { module._chipbox_gba_play(it, target, frames) } },
        failIfError = ::failIfCoreReportedError,
    )

    /** Loads a file staged in MEMFS and returns its output rate. Throws on a core error. */
    fun loadTrack(path: String): Int {
        pcm.release()
        val handle = instance.renew()
        val byteLen = module.lengthBytesUTF8(path) + 1
        val ptr = module._malloc(byteLen)
        if (ptr == 0) error("WASM heap exhausted: failed to allocate $byteLen bytes for path string")
        try {
            module.stringToUTF8(path, ptr, byteLen)
            val rc = module._chipbox_gba_load_file(handle, ptr)
            if (rc != 0) error("mgba: ${lastError()}")
        } finally {
            module._free(ptr)
        }
        return module._chipbox_gba_sample_rate(handle)
    }

    fun play(frames: Int, out: ShortArray, outOffset: Int = 0): Int = pcm.play(frames, out, outOffset)

    fun teardown() {
        pcm.release()
        instance.release()
    }

    private fun failIfCoreReportedError() {
        val err = lastError()
        if (err.isNotBlank()) error("mgba: $err")
    }

    private fun lastError(): String =
        instance.use("") { module.UTF8ToString(module._chipbox_gba_last_error(it)) }
}
