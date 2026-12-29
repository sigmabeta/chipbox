package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.sigmabeta.chipbox.js.emulators.WasmCores
import net.sigmabeta.chipbox.player.emulators.Emulator
import okio.FileSystem

/**
 * The worker's emulators, one per core, and one lock per core.
 *
 * An emulator plays one track at a time (a load replaces the one before), so everything that loads,
 * renders or tears down a core holds that core's lock: a probe for its whole run, a worker render
 * from before it loads its track until after it has torn the core down. Different cores do not wait
 * for each other.
 */
class WorkerCores(
    private val fileSystem: FileSystem,
    // Where each core's module load runs. The worker has no app graph, so its entry point picks it.
    private val loadDispatcher: CoroutineDispatcher,
    // Seams for tests under Node, which load no WASM module: which names are cores, and each
    // core's emulator.
    private val knownCores: Collection<String> = WasmCores.names,
    private val emulatorFor: (String) -> Emulator? = { core -> WasmCores.emulatorFor(core, fileSystem, loadDispatcher) },
) {
    private val emulators = mutableMapOf<String, Emulator>()

    private val locks = mutableMapOf<String, Mutex>()

    /** Whether [core] is a core name the worker knows. */
    fun isKnown(core: String): Boolean = core in knownCores

    /** The worker's one emulator for [core]; [core] must be [isKnown]. */
    fun emulator(core: String): Emulator = emulators.getOrPut(core) {
        checkNotNull(emulatorFor(core)) { "Unknown core '$core'" }
    }

    /** [core]'s lock. */
    fun lock(core: String): Mutex = locks.getOrPut(core) { Mutex() }

    /** Runs [block] holding [core]'s lock. */
    suspend fun <T> withCore(core: String, block: suspend () -> T): T = lock(core).withLock { block() }
}
