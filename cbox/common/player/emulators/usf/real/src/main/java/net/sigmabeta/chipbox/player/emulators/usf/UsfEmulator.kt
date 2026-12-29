package net.sigmabeta.chipbox.player.emulators.usf

import net.sigmabeta.chipbox.player.emulators.NativeEmulator

class UsfEmulator : NativeEmulator() {
    /**
     * 2: every song starts with the FPU rounding to nearest, not in the mode the song before it left.
     * Keep in step with `WasmUsfEmulator`, which runs the same `Usf.cpp`.
     */
    override val renderVersion: Int = 2

    override fun loadNativeLib() {
        System.loadLibrary("usf")
    }

    override val supportedFileExtensions = listOf(
        "usf",
        "miniusf"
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
