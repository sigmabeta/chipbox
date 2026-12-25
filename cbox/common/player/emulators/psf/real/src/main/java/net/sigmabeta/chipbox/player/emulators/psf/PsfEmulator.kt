package net.sigmabeta.chipbox.player.emulators.psf

import net.sigmabeta.chipbox.player.emulators.Emulator

object PsfEmulator : Emulator() {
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

    external override fun loadTrackInternal(path: String)

    external override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int

    external override fun teardownInternal()

    external override fun getLastError(): String?

    external override fun getDiagnostics(): String?

    external override fun getSampleRateInternal(): Int
}
