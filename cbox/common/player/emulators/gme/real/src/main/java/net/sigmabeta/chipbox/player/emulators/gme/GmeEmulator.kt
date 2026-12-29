package net.sigmabeta.chipbox.player.emulators.gme

import net.sigmabeta.chipbox.player.emulators.NativeEmulator

class GmeEmulator : NativeEmulator() {
    override fun loadNativeLib() {
        System.loadLibrary("gme")
    }

    override val supportedFileExtensions = listOf(
        "gbs",
        "nsf",
        "nsfe",
        "spc"
    )

    override val defaultSampleRate = DEFAULT_SAMPLE_RATE

    private var trackNumber: Int = 0

    override fun setTrackNumber(number: Int) {
        this.trackNumber = number
    }

    override fun loadInstance(instance: Long, path: String) {
        hatchet.d("Starting GME track $trackNumber from $path")
        loadInstanceTrack(instance, path, trackNumber)
    }

    external override fun createInstance(): Long

    external override fun destroyInstance(instance: Long)

    external override fun renderInstance(instance: Long, buffer: ShortArray, frames: Int): Int

    external override fun instanceLastError(instance: Long): String?

    external override fun instanceSampleRate(instance: Long): Int

    private external fun loadInstanceTrack(instance: Long, path: String, trackNumber: Int)

    private companion object {
        const val DEFAULT_SAMPLE_RATE = 44_100
    }
}
