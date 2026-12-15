package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.fakefilesystem.FakeFileSystem
import org.w3c.dom.DedicatedWorkerGlobalScope
import org.w3c.dom.MessageEvent

/**
 * The emulator worker's entry point: answers [EmulatorWorkerProtocol] messages posted to it.
 *
 * Each core's C wrapper keeps one emulator in static state, so requests that touch a core run one
 * at a time, in arrival order; a `ping` is answered at once, even while a render runs.
 */
fun main() {
    val scope = js("self").unsafeCast<DedicatedWorkerGlobalScope>()
    val handler = EmulatorWorkerHandler(fileSystem = FakeFileSystem(), clock = ::performanceNow)
    val coreAccess = Mutex()
    val coroutines = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    scope.onmessage = { event: MessageEvent ->
        val data = event.data
        coroutines.launch {
            val response = if (EmulatorWorkerProtocol.typeOf(data) == EmulatorWorkerProtocol.PING) {
                handler.handle(data)
            } else {
                coreAccess.withLock { handler.handle(data) }
            }
            val encoded = EmulatorWorkerProtocol.encode(response)
            scope.postMessage(encoded.message, encoded.transfer)
        }
    }
}

private fun performanceNow(): Double = js("performance.now()").unsafeCast<Double>()
