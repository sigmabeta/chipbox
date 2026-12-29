@file:Suppress("FunctionName", "VariableNaming", "PropertyName", "ktlint:standard:filename")

package net.sigmabeta.chipbox.js.wasm

import kotlin.js.Promise
import org.khronos.webgl.Uint8Array

/**
 * Kotlin/JS bindings for the Emscripten-built NCSF (NDS Nitro Composer) emulator
 * (`cbox/native/ncsf/Ncsf_Web.cpp`). Same PSF-family flow as SSF/USF/PSF — psflib's
 * chain-file loader reads sibling `_libN.ncsf` files via `fopen` against Emscripten MEMFS,
 * which `WasmNcsfEmulator` populates before each track load.
 */
external interface ChipboxNcsfModule {
    fun _malloc(size: Int): Int
    fun _free(ptr: Int)
    fun stringToUTF8(str: String, ptr: Int, maxBytes: Int)
    fun lengthBytesUTF8(str: String): Int

    // Each emulator in the module is a handle that `_create` returns and every other call takes.
    fun _chipbox_ncsf_create(): Int
    fun _chipbox_ncsf_destroy(handle: Int)
    fun _chipbox_ncsf_load_file(handle: Int, pathPtr: Int): Int
    fun _chipbox_ncsf_play(handle: Int, targetPtr: Int, frames: Int): Int
    fun _chipbox_ncsf_sample_rate(handle: Int): Int
    fun _chipbox_ncsf_last_error(handle: Int): Int

    fun UTF8ToString(ptr: Int): String

    val HEAPU8: Uint8Array
    val HEAP16: org.khronos.webgl.Int16Array
    val FS: EmscriptenFs
}

private external val chipboxNcsf: (moduleArgs: dynamic) -> Promise<ChipboxNcsfModule>

suspend fun loadChipboxNcsf(): ChipboxNcsfModule =
    loadWasmModule("ncsf", "/wasm/chipbox_ncsf.js", "chipboxNcsf") { moduleArgs -> chipboxNcsf(moduleArgs) }
