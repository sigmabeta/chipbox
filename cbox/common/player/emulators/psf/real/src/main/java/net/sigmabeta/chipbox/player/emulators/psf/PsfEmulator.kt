package net.sigmabeta.chipbox.player.emulators.psf

import net.sigmabeta.chipbox.player.emulators.NativeEmulator

class PsfEmulator : NativeEmulator() {
    /**
     * 2: a halted core reports zero frames on every later read instead of claiming a full buffer
     * of its stale contents. Keep in step with `WasmPsfEmulator`, which runs the same `Psf.cpp`.
     */
    override val renderVersion: Int = 2

    override fun loadNativeLib() {
        System.loadLibrary("slopsf")
    }

    override val supportedFileExtensions = listOf(
        "psf",
        "minipsf",
        "psf2",
        "minipsf2"
    )

    override val defaultSampleRate = DEFAULT_SAMPLE_RATE

    external override fun createInstance(): Long

    external override fun destroyInstance(instance: Long)

    external override fun loadInstance(instance: Long, path: String)

    external override fun renderInstance(instance: Long, buffer: ShortArray, frames: Int): Int

    external override fun instanceLastError(instance: Long): String?

    external override fun instanceSampleRate(instance: Long): Int

    private companion object {
        const val DEFAULT_SAMPLE_RATE = 44_100
    }
}
