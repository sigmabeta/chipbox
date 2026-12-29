@file:Suppress("FunctionName", "VariableNaming", "PropertyName", "ktlint:standard:filename")

package net.sigmabeta.chipbox.js.wasm

import kotlin.js.Promise
import org.khronos.webgl.Uint8Array

/**
 * Kotlin/JS bindings for the Emscripten-built GSF emulator (`cbox/native/gba/Gba_Web.cpp`).
 * Backed by mgba — the full Game Boy Advance core. PSF-family flow with MEMFS-mirrored
 * chain files.
 */
external interface ChipboxGbaModule {
    fun _malloc(size: Int): Int
    fun _free(ptr: Int)
    fun stringToUTF8(str: String, ptr: Int, maxBytes: Int)
    fun lengthBytesUTF8(str: String): Int

    fun _chipbox_gba_create(): Int
    fun _chipbox_gba_destroy(handle: Int)
    fun _chipbox_gba_load_file(handle: Int, pathPtr: Int): Int
    fun _chipbox_gba_play(handle: Int, targetPtr: Int, frames: Int): Int
    fun _chipbox_gba_sample_rate(handle: Int): Int
    fun _chipbox_gba_last_error(handle: Int): Int

    fun UTF8ToString(ptr: Int): String

    val HEAPU8: Uint8Array
    val HEAP16: org.khronos.webgl.Int16Array
    val FS: EmscriptenFs
}

private external val chipboxGba: (moduleArgs: dynamic) -> Promise<ChipboxGbaModule>

suspend fun loadChipboxGba(): ChipboxGbaModule =
    loadWasmModule("gba", "/wasm/chipbox_gba.js", "chipboxGba") { moduleArgs -> chipboxGba(moduleArgs) }
