package net.sigmabeta.chipbox.js.wasm

import org.khronos.webgl.Uint8Array

/**
 * Low-level Kotlin wrapper around the [ChipboxVgmModule] WASM exports. Mirrors [GmeWasmCore]'s
 * shape — heap-alloc, copy bytes in, call the C entry point, copy PCM out, free.
 */
class VgmWasmCore(private val module: ChipboxVgmModule) {

    private val instance = WasmInstance(
        create = { module._chipbox_vgm_create() },
        destroy = { module._chipbox_vgm_destroy(it) },
    )

    private val pcm = WasmPcmOut(
        malloc = { module._malloc(it) },
        free = { module._free(it) },
        heap16 = { module.HEAP16 },
        render = { target, frames -> instance.use(0) { module._chipbox_vgm_play(it, target, frames) } },
        failIfError = ::failIfCoreReportedError,
    )

    /**
     * Hands [bytes] to libvgm via the WASM heap. Throws on libvgm error.
     * Returns the player's output sample rate (always 44100 in our Vgm_Web wrapper).
     */
    fun loadTrack(bytes: ByteArray): Int {
        pcm.release()
        val handle = instance.renew()
        val size = bytes.size
        val ptr = module._malloc(size)
        if (ptr == 0) error("WASM heap exhausted: failed to allocate $size bytes for track data")
        try {
            val view = Uint8Array(module.HEAPU8.buffer, ptr, size)
            view.set(Uint8Array(bytes.unsafeCast<Int8ArrayShim>().buffer, 0, size))
            val rc = module._chipbox_vgm_load_data(handle, ptr, size)
            if (rc != 0) error("libvgm: ${lastError()}")
        } finally {
            module._free(ptr)
        }
        return module._chipbox_vgm_sample_rate(handle)
    }

    /** See [GmeWasmCore.play] — same shape: returns 0 at end-of-track, otherwise the frames
     *  copied into [out] as interleaved L/R 16-bit PCM. */
    fun play(frames: Int, out: ShortArray, outOffset: Int = 0): Int = pcm.play(frames, out, outOffset)

    fun teardown() {
        pcm.release()
        instance.release()
    }

    private fun failIfCoreReportedError() {
        val err = lastError()
        if (err.isNotBlank()) error("libvgm: $err")
    }

    private fun lastError(): String =
        instance.use("") { module.UTF8ToString(module._chipbox_vgm_last_error(it)) }
}
