package net.sigmabeta.chipbox.player.emulators.ssf

import net.sigmabeta.chipbox.player.emulators.NativeEmulator

class SsfEmulator : NativeEmulator() {
    override fun loadNativeLib() {
        System.loadLibrary("ssf")
    }

    override val supportedFileExtensions = listOf(
        "ssf",
        "minissf",
        "dsf",
        "minidsf",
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
