package net.sigmabeta.chipbox.js.wasm

/**
 * Low-level wrapper around [ChipboxUsfModule]. Same shape as [SsfWasmCore] — path-based load
 * (psflib reads via `fopen` → Emscripten MEMFS), PCM output copied straight into the caller's
 * buffer through [WasmPcmOut].
 *
 * Each owns one emulator in the module ([WasmInstance]) and its own PCM staging buffer, so several
 * can take turns on one module.
 *
 * The caller (`WasmUsfEmulator`) is responsible for mirroring the staged track directory into
 * MEMFS before `loadTrack(path)` — see [mirrorDirToMemfs].
 */
class UsfWasmCore(private val module: ChipboxUsfModule) {

    private val instance = WasmInstance(
        create = { module._chipbox_usf_create() },
        destroy = { module._chipbox_usf_destroy(it) },
    )

    private val pcm = WasmPcmOut(
        malloc = { module._malloc(it) },
        free = { module._free(it) },
        heap16 = { module.HEAP16 },
        render = { target, frames -> instance.use(0) { module._chipbox_usf_play(it, target, frames) } },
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
            val rc = module._chipbox_usf_load_file(handle, ptr)
            if (rc != 0) error("lazyusf2: ${lastError()}")
        } finally {
            module._free(ptr)
        }
    }

    fun play(frames: Int, out: ShortArray, outOffset: Int = 0): Int = pcm.play(frames, out, outOffset)

    fun sampleRate(): Int =
        instance.use(DEFAULT_SAMPLE_RATE) { module._chipbox_usf_sample_rate(it) }

    fun teardown() {
        pcm.release()
        instance.release()
    }

    private fun failIfCoreReportedError() {
        val err = lastError()
        if (err.isNotBlank()) error("lazyusf2: $err")
    }

    private fun lastError(): String =
        instance.use("") { module.UTF8ToString(module._chipbox_usf_last_error(it)) }

    internal companion object {
        /** [sampleRate] when nothing is loaded. */
        const val DEFAULT_SAMPLE_RATE = 44_100
    }
}
