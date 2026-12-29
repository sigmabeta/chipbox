package net.sigmabeta.chipbox.js.worker

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okio.fakefilesystem.FakeFileSystem
import org.w3c.dom.DedicatedWorkerGlobalScope
import org.w3c.dom.MessageEvent

/**
 * The emulator worker's entry point: answers [EmulatorWorkerProtocol] messages posted to it.
 *
 * The worker has one emulator per core, which plays one track at a time, so requests that touch a
 * core hold its lock ([WorkerCores]): a probe or core load for its run, a worker render
 * ([WorkerRenders]) from before its load until after its teardown. `ping`, `render-ack` and
 * `close-render` are handled at once, even while a render runs: renders yield between chunks, and
 * every coroutine here runs on a [MessageChannelDispatcher], so each resumption is a task of its own.
 */
fun main() {
    val scope = js("self").unsafeCast<DedicatedWorkerGlobalScope>()
    val fileSystem = FakeFileSystem()
    // Module loads are awaited JS promises; they run on Default as they did before the app graph
    // started injecting dispatchers (the worker has no graph of its own).
    val cores = WorkerCores(fileSystem, loadDispatcher = Dispatchers.Default)
    val post: (EmulatorWorkerResponse) -> Unit = { response ->
        val encoded = EmulatorWorkerProtocol.encode(response)
        scope.postMessage(encoded.message, encoded.transfer)
    }
    val handler = EmulatorWorkerHandler(fileSystem = fileSystem, cores = cores, clock = ::performanceNow)
    val renders = WorkerRenders(fileSystem = fileSystem, cores = cores, post = post)
    val coroutines = CoroutineScope(SupervisorJob() + MessageChannelDispatcher())

    // A message from the page that could not be deserialized never reaches onmessage; the page
    // cannot tell which request was lost, so it is told and replaces this worker.
    scope.asDynamic().onmessageerror = { _: dynamic ->
        post(EmulatorWorkerResponse.WorkerError(-1, "a message from the page could not be deserialized"))
    }
    scope.onmessage = { event: MessageEvent ->
        val data = event.data
        val request = try {
            EmulatorWorkerProtocol.decodeRequest(data)
        } catch (malformed: MalformedWorkerMessage) {
            post(
                EmulatorWorkerResponse.Failed(
                    id = EmulatorWorkerProtocol.idOf(data),
                    request = EmulatorWorkerProtocol.typeOf(data),
                    message = "Malformed message: ${malformed.message}",
                ),
            )
            null
        }
        when (request) {
            null -> Unit

            is EmulatorWorkerRequest.Ping -> post(handler.ping(request))

            is EmulatorWorkerRequest.RenderAck -> renders.ack(request)

            is EmulatorWorkerRequest.CloseRender -> renders.close(request)

            is EmulatorWorkerRequest.LoadCore -> coroutines.launch { post(handler.loadCore(request)) }

            is EmulatorWorkerRequest.RenderProbe -> coroutines.launch { post(handler.renderProbe(request)) }

            is EmulatorWorkerRequest.ListExtensions -> coroutines.launch { post(handler.listExtensions(request)) }

            is EmulatorWorkerRequest.OpenRender -> if (renders.register(request)) {
                coroutines.launch { renders.run(request) }
            } else {
                post(
                    EmulatorWorkerResponse.Failed(
                        id = request.id,
                        request = EmulatorWorkerProtocol.OPEN_RENDER,
                        message = "Worker render ${request.render} is already open",
                    ),
                )
            }
        }
    }
}
