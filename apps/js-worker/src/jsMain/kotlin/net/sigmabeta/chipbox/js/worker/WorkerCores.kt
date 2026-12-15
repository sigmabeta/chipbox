package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.sigmabeta.chipbox.js.emulators.WasmCores
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem

/**
 * The worker's emulators, one per core, and one lock per core.
 *
 * Each core's C wrapper keeps one emulator in static state, so everything that loads, renders or
 * tears down a core holds that core's lock: a probe for its whole run, a worker render from before
 * it loads its track until after it has torn the core down. Different cores do not wait for each
 * other.
 */
class WorkerCores(private val fileSystem: FileSystem) {
    private val emulators = mutableMapOf<String, Emulator>()

    private val locks = mutableMapOf<String, Mutex>()

    /** Whether [core] is a core name the worker knows. */
    fun isKnown(core: String): Boolean = core in WasmCores.names

    /** The worker's one emulator for [core]; [core] must be [isKnown]. */
    fun emulator(core: String): Emulator = emulators.getOrPut(core) {
        checkNotNull(WasmCores.emulatorFor(core, fileSystem)) { "Unknown core '$core'" }
    }

    /** [core]'s lock. */
    fun lock(core: String): Mutex = locks.getOrPut(core) { Mutex() }

    /** Runs [block] holding [core]'s lock. */
    suspend fun <T> withCore(core: String, block: suspend () -> T): T = lock(core).withLock { block() }
}
