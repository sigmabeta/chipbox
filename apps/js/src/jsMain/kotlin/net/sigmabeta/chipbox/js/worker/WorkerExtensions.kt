package net.sigmabeta.chipbox.js.worker

/**
 * The file extensions [core] claims, asked of the emulator worker: it loads the core's module
 * there, off the page's main thread, and lists them from the native library, exactly as the page's
 * own emulator would. Throws [EmulatorWorkerException] when the worker cannot answer or the module
 * fails to load, with the worker's message.
 */
suspend fun workerExtensions(client: EmulatorWorkerClient, core: String): List<String> {
    val request = EmulatorWorkerRequest.ListExtensions(client.nextRequestId(), core)
    return when (val reply = client.request(request, LIST_TIMEOUT_MS)) {
        is EmulatorWorkerResponse.Extensions -> reply.extensions
        is EmulatorWorkerResponse.Failed -> throw EmulatorWorkerException(reply.message)
        else -> throw EmulatorWorkerException("The emulator worker answered list-extensions with $reply")
    }
}

/** As long as a core load may take: the module is fetched and compiled before the list is read. */
private const val LIST_TIMEOUT_MS = 30_000L
