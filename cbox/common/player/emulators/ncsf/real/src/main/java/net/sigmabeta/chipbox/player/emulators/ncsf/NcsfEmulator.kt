package net.sigmabeta.chipbox.player.emulators.ncsf

import net.sigmabeta.chipbox.player.emulators.NativeEmulator

class NcsfEmulator : NativeEmulator() {
    /**
     * 2: each player has its own random numbers, so a sequence that uses them renders the same PCM
     * every time. Keep in step with `WasmNcsfEmulator`, which runs the same `ncsf.cpp`.
     */
    override val renderVersion: Int = 2

    override fun loadNativeLib() {
        System.loadLibrary("ncsf")
    }

    override val supportedFileExtensions = listOf(
        "ncsf",
        "minincsf",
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
