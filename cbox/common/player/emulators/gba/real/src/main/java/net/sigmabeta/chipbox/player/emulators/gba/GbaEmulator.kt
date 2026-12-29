package net.sigmabeta.chipbox.player.emulators.gba

import net.sigmabeta.chipbox.player.emulators.NativeEmulator

class GbaEmulator : NativeEmulator() {
    /**
     * 2: output is the GSF driver's own settled rate (32768 or 65536 Hz) instead of a resample to
     * 44100 Hz. Keep in step with `WasmGbaEmulator`, which runs the same `Gba.cpp`.
     */
    override val renderVersion: Int = 2

    override fun loadNativeLib() {
        System.loadLibrary("gba")
    }

    override val supportedFileExtensions = listOf(
        "gsf",
        "minigsf"
    )

    override val defaultSampleRate = DEFAULT_SAMPLE_RATE

    external override fun createInstance(): Long

    external override fun destroyInstance(instance: Long)

    external override fun loadInstance(instance: Long, path: String)

    external override fun renderInstance(instance: Long, buffer: ShortArray, frames: Int): Int

    external override fun instanceLastError(instance: Long): String?

    external override fun instanceSampleRate(instance: Long): Int

    private companion object {
        const val DEFAULT_SAMPLE_RATE = 32_768
    }
}
