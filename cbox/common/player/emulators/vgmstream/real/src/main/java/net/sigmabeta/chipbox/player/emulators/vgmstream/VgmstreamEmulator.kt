package net.sigmabeta.chipbox.player.emulators.vgmstream

import net.sigmabeta.chipbox.player.emulators.NativeEmulator

/**
 * Wraps the vendored vgmstream library, which decodes hundreds of *streamed* (prerecorded) game
 * audio formats (ADX, HCA, NGC_DSP/BRSTM, STRM, FSB, the IMA/MSADPCM/PSX/XA families, ...) — a
 * different category from chipbox's synthesized chiptune emulators.
 *
 * The supported-extension set is sourced from vgmstream itself (minus generic formats like
 * wav/ogg/mp3). This emulator is registered LAST so the dedicated chiptune emulators win any
 * shared extension. Many vgmstream formats pack multiple subsongs per file; the subsong index
 * rides in as the track number (like [net.sigmabeta.chipbox.player.emulators.gme.GmeEmulator]).
 */
class VgmstreamEmulator : NativeEmulator() {
    override fun loadNativeLib() {
        System.loadLibrary("vgmstream")
    }

    // Lazily queried from the native library (which is the single source of truth). Loading the
    // library here is idempotent with the generator's own lazy load.
    override val supportedFileExtensions: List<String> by lazy {
        loadNativeLib()
        getSupportedExtensionsInternal().toList()
    }

    private var trackNumber: Int = 0

    override fun setTrackNumber(number: Int) {
        this.trackNumber = number
    }

    override val defaultSampleRate = DEFAULT_SAMPLE_RATE

    override fun loadInstance(instance: Long, path: String) {
        hatchet.d("Starting vgmstream subsong $trackNumber from $path")
        loadInstanceTrack(instance, path, trackNumber)
    }

    external override fun createInstance(): Long

    external override fun destroyInstance(instance: Long)

    external override fun renderInstance(instance: Long, buffer: ShortArray, frames: Int): Int

    external override fun instanceLastError(instance: Long): String?

    external override fun instanceSampleRate(instance: Long): Int

    private external fun loadInstanceTrack(instance: Long, path: String, trackNumber: Int)

    private external fun getSupportedExtensionsInternal(): Array<String>

    private companion object {
        const val DEFAULT_SAMPLE_RATE = 44_100
    }
}
