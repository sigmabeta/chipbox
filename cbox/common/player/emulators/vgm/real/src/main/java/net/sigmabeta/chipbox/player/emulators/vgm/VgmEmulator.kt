package net.sigmabeta.chipbox.player.emulators.vgm

import net.sigmabeta.chipbox.player.emulators.NativeEmulator

class VgmEmulator : NativeEmulator() {
    /**
     * 2: each chip has its own random numbers, so a song that uses them (NES noise, OPL drums, SCSP
     * noise) renders the same PCM every time. Keep in step with `WasmVgmEmulator`, which runs the same
     * `Vgm.cpp`.
     */
    override val renderVersion: Int = 2

    override fun loadNativeLib() {
        System.loadLibrary("vgm")
    }

    override val supportedFileExtensions = listOf(
        "vgm",
        "vgz"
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
