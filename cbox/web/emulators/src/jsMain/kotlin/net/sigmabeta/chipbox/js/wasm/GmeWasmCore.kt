package net.sigmabeta.chipbox.js.wasm

import org.khronos.webgl.Uint8Array

/**
 * Low-level Kotlin wrapper around the [ChipboxGmeModule] WASM exports. Not an
 * [net.sigmabeta.chipbox.player.emulators.Emulator] subclass itself — that's
 * `WasmGmeEmulator` in the emulators package, which owns the Emulator-interface contract and
 * delegates to this. Splitting the WASM marshalling from the chipbox Emulator contract keeps
 * each file focused: this one knows about Emscripten heaps, the other knows about Track paths.
 *
 * Each `GmeWasmCore` owns one libgme emulator in the module ([WasmInstance]) and its own PCM staging
 * buffer, so several can take turns on one module.
 */
class GmeWasmCore(private val module: ChipboxGmeModule) {

    private val instance = WasmInstance(
        create = { module._chipbox_gme_create() },
        destroy = { module._chipbox_gme_destroy(it) },
    )

    private val pcm = WasmPcmOut(
        malloc = { module._malloc(it) },
        free = { module._free(it) },
        heap16 = { module.HEAP16 },
        render = { target, frames -> instance.use(0) { module._chipbox_gme_play(it, target, frames) } },
        failIfError = ::failIfCoreReportedError,
    )

    /**
     * Hands [bytes] to libgme via the WASM heap and starts [track] (0-based). Throws on any
     * libgme error — caller handles. Returns the emulator's chosen output sample rate (44100
     * for everything except SPC, which uses its native 32000).
     */
    fun loadTrack(bytes: ByteArray, track: Int = 0): Int {
        pcm.release()
        val handle = instance.renew()
        val size = bytes.size
        val ptr = module._malloc(size)
        if (ptr == 0) error("WASM heap exhausted: failed to allocate $size bytes for track data")
        try {
            // Copy from JS ByteArray into the WASM heap. `set(typed, offset)` does the bulk
            // memcpy under the hood; per-byte loops here would be ~50x slower for big PSFs.
            val view = Uint8Array(module.HEAPU8.buffer, ptr, size)
            // Reinterpret the Kotlin ByteArray (Int8Array under the hood) as Uint8Array for the
            // bulk copy — values 128-255 round-trip correctly since we're just moving bytes.
            view.set(Uint8Array(bytes.unsafeCast<Int8Array>().buffer, 0, size))

            val rc = module._chipbox_gme_load_data(handle, ptr, size, track)
            if (rc != 0) error("libgme: ${lastError()}")
        } finally {
            module._free(ptr)
        }
        return module._chipbox_gme_sample_rate(handle)
    }

    /**
     * Renders up to [frames] stereo frames into [out] (interleaved L/R, signed 16-bit native
     * byte order) and returns the number of frames copied. Returns 0 at end-of-track.
     */
    fun play(frames: Int, out: ShortArray, outOffset: Int = 0): Int = pcm.play(frames, out, outOffset)

    fun teardown() {
        pcm.release()
        instance.release()
    }

    private fun failIfCoreReportedError() {
        val err = lastError()
        if (err.isNotBlank()) error("libgme: $err")
    }

    private fun lastError(): String =
        instance.use("") { module.UTF8ToString(module._chipbox_gme_last_error(it)) }
}

// Kotlin/JS doesn't surface Int8Array under that name in commonMain; declare the bare external
// here so the loadTrack copy can reinterpret a Kotlin ByteArray's backing buffer.
private external class Int8Array {
    val buffer: org.khronos.webgl.ArrayBuffer
}
