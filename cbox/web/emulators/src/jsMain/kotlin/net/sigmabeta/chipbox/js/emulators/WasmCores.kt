package net.sigmabeta.chipbox.js.emulators

import kotlinx.coroutines.CoroutineDispatcher
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem

/**
 * The browser's emulator cores, named as `apps/js/wasm-emulators.txt` names their native
 * directories (`gme`, `vgm`, `ssf`, `usf`, `psf`, `ncsf`, `2sf`, `vgmstream`, `gba`).
 *
 * The emulator worker looks a core up by that name. The app's own graph (`WebModules`) still
 * constructs each emulator directly, so this list and the graph's are separate on purpose: the
 * worker needs a name-keyed lookup, the graph an ordered set of bindings.
 */
object WasmCores {
    /** The streamed-audio core, the selector's catch-all. */
    const val VGMSTREAM = "vgmstream"

    /** Every core name [emulatorFor] knows, in manifest order. */
    val names: List<String> = listOf("gme", "vgm", "ssf", "usf", "psf", "ncsf", "2sf", "vgmstream", "gba")

    /**
     * A new [Emulator] for [core], reading staged tracks from [fileSystem] and loading its module
     * on [loadDispatcher], or null for an unknown name. Every instance of one core shares that
     * core's single WASM module.
     */
    fun emulatorFor(core: String, fileSystem: FileSystem, loadDispatcher: CoroutineDispatcher): Emulator? =
        when (core) {
            "gme" -> WasmGmeEmulator(fileSystem, loadDispatcher)
            "vgm" -> WasmVgmEmulator(fileSystem, loadDispatcher)
            "ssf" -> WasmSsfEmulator(fileSystem, loadDispatcher)
            "usf" -> WasmUsfEmulator(fileSystem, loadDispatcher)
            "psf" -> WasmPsfEmulator(fileSystem, loadDispatcher)
            "ncsf" -> WasmNcsfEmulator(fileSystem, loadDispatcher)
            "2sf" -> WasmTwosfEmulator(fileSystem, loadDispatcher)
            VGMSTREAM -> WasmVgmstreamEmulator(fileSystem, loadDispatcher)
            "gba" -> WasmGbaEmulator(fileSystem, loadDispatcher)
            else -> null
        }

    /**
     * The core name of [emulator] (one of [names]), or null when it is not a browser WASM emulator.
     * The page uses it to ask the emulator worker for the core its own graph selected.
     */
    fun nameOf(emulator: Emulator): String? = when (emulator) {
        is WasmGmeEmulator -> "gme"
        is WasmVgmEmulator -> "vgm"
        is WasmSsfEmulator -> "ssf"
        is WasmUsfEmulator -> "usf"
        is WasmPsfEmulator -> "psf"
        is WasmNcsfEmulator -> "ncsf"
        is WasmTwosfEmulator -> "2sf"
        is WasmVgmstreamEmulator -> VGMSTREAM
        is WasmGbaEmulator -> "gba"
        else -> null
    }
}
