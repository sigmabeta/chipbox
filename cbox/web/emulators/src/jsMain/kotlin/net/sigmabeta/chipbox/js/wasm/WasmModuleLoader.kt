@file:Suppress("FunctionName", "VariableNaming", "PropertyName")

package net.sigmabeta.chipbox.js.wasm

import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.js.Promise
import kotlin.js.jsTypeOf
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import net.sigmabeta.chipbox.player.emulators.WasmLoadFailure
import net.sigmabeta.chipbox.player.emulators.WasmLoadFailureKind
import org.w3c.dom.HTMLScriptElement
import org.w3c.dom.events.Event

/**
 * Shared loader for every Emscripten-built emulator module. Each emulator's `Cmake_Web.cpp` is
 * linked with `MODULARIZE=1 + EXPORT_NAME=<factoryName> + ENVIRONMENT=web,worker`, so the
 * corresponding `.js` exposes a single factory function on the global object once it has run.
 * This helper loads that script, invokes the factory, and keeps the per-name module cache so
 * concurrent callers don't double-load.
 *
 * It runs in two kinds of global scope:
 *
 * - **A window** (the app's main thread): the loader is injected as a `<script>` and the factory
 *   is read after its `load` event.
 * - **A dedicated worker** (the emulator worker bundle): there is no `document`, so the loader
 *   runs through the synchronous `importScripts(url)`. A throw from it is a [WasmLoadFailure] of
 *   kind `SCRIPT_ERROR` (network failure, 404, a non-JavaScript MIME type such as an HTML page)
 *   or, for a script that parsed as something other than JavaScript, `FACTORY_MISSING`.
 *   `importScripts` itself cannot be timed out; the browser's network timeout bounds it, and the
 *   module settle after it is bounded like the window path.
 *
 * Failure handling matters as much as loading here: the server used to answer a missing
 * `/wasm/…js` with the SPA's `index.html` and HTTP 200, so the injected script SyntaxError'd, the
 * `load` event still fired, and calling the (undefined) factory threw *outside* the promise
 * executor — leaving the playback coroutine awaiting forever. Every path now settles:
 *
 * - the script must fire `load` (or `error`) before [LOAD_TIMEOUT_MS];
 * - the global named by [factoryName] must be a function after `load`;
 * - the factory call is wrapped, so a synchronous throw rejects instead of escaping;
 * - the whole settle (including the module's own `.wasm` fetch) is bounded by [LOAD_TIMEOUT_MS];
 * - failed entries are evicted from [pendingLoads] and the `<script>` is removed, so a retry is
 *   possible without reloading the page;
 * - the thrown message names the URL and the likely packaging cause (see [WasmLoadFailure]).
 *
 * Per-emulator wiring is three declarations + one suspend call (see `GmeWasm.kt` / `VgmWasm.kt`).
 */
suspend fun <T : Any> loadWasmModule(
    name: String,
    loaderUrl: String,
    factoryName: String,
    factory: (moduleArgs: dynamic) -> Promise<T>,
): T {
    @Suppress("UNCHECKED_CAST")
    moduleCache[name]?.let { return it as T }

    val pending = pendingLoads[name]?.unsafeCast<Promise<T>>()
        ?: injectAndInstantiate(name, loaderUrl, factoryName, factory).also {
            pendingLoads[name] = it.unsafeCast<Promise<Any>>()
        }

    val module = try {
        withTimeout(LOAD_TIMEOUT_MS) { pending.awaitModule(name, loaderUrl) }
    } catch (t: Throwable) {
        // Caller cancellation (e.g. the user skipped the track) is not a load failure: leave the
        // shared in-flight load and its script alone for the next caller, and keep structured
        // cancellation intact. Only the loader's own timeout is a failure.
        if (t is CancellationException && t !is TimeoutCancellationException) throw t
        // A failed attempt must not be cached: that was the "retry needs a page reload" bug.
        pendingLoads.remove(name)
        removeScript(name)
        throw WasmModuleLoadError(failureFor(name, loaderUrl, t), t)
    }

    moduleCache[name] = module
    pendingLoads.remove(name)
    removeScript(name)
    return module
}

// Kotlin/JS is single-threaded; plain maps suffice.
private val moduleCache: MutableMap<String, Any> = mutableMapOf()
private val pendingLoads: MutableMap<String, Promise<Any>> = mutableMapOf()

private fun failureFor(name: String, loaderUrl: String, cause: Throwable): WasmLoadFailure = when (cause) {
    is WasmModuleLoadException -> cause.failure

    is TimeoutCancellationException -> WasmLoadFailure(
        moduleName = name,
        loaderUrl = loaderUrl,
        kind = WasmLoadFailureKind.TIMEOUT,
        detail = "no successful response within ${LOAD_TIMEOUT_MS / MILLIS_PER_SECOND} seconds",
    )

    else -> WasmLoadFailure(
        moduleName = name,
        loaderUrl = loaderUrl,
        kind = WasmLoadFailureKind.MODULE_REJECTED,
        detail = cause.message ?: cause.toString(),
    )
}

private fun <T : Any> injectAndInstantiate(
    name: String,
    loaderUrl: String,
    factoryName: String,
    factory: (moduleArgs: dynamic) -> Promise<T>,
): Promise<T> = if (hasDocument()) {
    injectScriptAndInstantiate(name, loaderUrl, factoryName, factory)
} else {
    importAndInstantiate(name, loaderUrl, factoryName, factory)
}

/**
 * The worker path: `importScripts` runs the loader synchronously, so the factory global is either
 * there when it returns or the call threw.
 */
private fun <T : Any> importAndInstantiate(
    name: String,
    loaderUrl: String,
    factoryName: String,
    factory: (moduleArgs: dynamic) -> Promise<T>,
): Promise<T> {
    val importError = importScriptsOrError(loaderUrl)
    if (importError != null) {
        val kind = if (importError.startsWith(SYNTAX_ERROR)) {
            WasmLoadFailureKind.FACTORY_MISSING
        } else {
            WasmLoadFailureKind.SCRIPT_ERROR
        }
        return rejected(WasmLoadFailure(name, loaderUrl, kind, "importScripts threw $importError"))
    }
    return callFactory(name, loaderUrl, factoryName, workerModuleArgs(loaderUrl), factory, onFailure = {})
}

/**
 * Runs `importScripts(url)` and returns null, or the thrown value as `<name>: <message>`. In
 * `js()` because a worker's throw is a `DOMException` (`NetworkError`) or a `SyntaxError`, which
 * this classifies by name rather than by Kotlin type.
 */
private fun importScriptsOrError(url: String): String? {
    val run: (String) -> String? = js(
        "(function (u) { try { importScripts(u); return null; } catch (e) { " +
            "return String((e && e.name) || 'Error') + ': ' + String((e && e.message) || e); } })",
    )
    return run(url)
}

/** The window path: inject a `<script>` and call the factory after its `load` event. */
private fun <T : Any> injectScriptAndInstantiate(
    name: String,
    loaderUrl: String,
    factoryName: String,
    factory: (moduleArgs: dynamic) -> Promise<T>,
): Promise<T> {
    val selector = scriptSelector(name)
    val existing = document.querySelector(selector) as? HTMLScriptElement
    return if (existing != null) {
        // Script tag already in the DOM (HMR after a hot reload, etc.); the factory global is
        // available immediately, no need to wait for another load event.
        callFactory(name, loaderUrl, factoryName, undefined, factory, onFailure = { existing.remove() })
    } else {
        Promise { resolve, reject ->
            val script = document.createElement("script") as HTMLScriptElement
            script.src = loaderUrl
            script.async = true
            script.setAttribute("data-chipbox-wasm", name)
            script.addEventListener(
                "load",
                {
                    val globalFactory = globalFactory(factoryName)
                    val failureKind = WasmLoadFailure.failureKind(
                        factoryIsFunction = jsTypeOf(globalFactory) == "function",
                    )
                    if (failureKind != null) {
                        script.remove()
                        reject(
                            WasmModuleLoadException(
                                WasmLoadFailure(
                                    moduleName = name,
                                    loaderUrl = loaderUrl,
                                    kind = failureKind,
                                    detail = "the global '$factoryName' is ${jsTypeOf(globalFactory)}",
                                )
                            )
                        )
                        return@addEventListener
                    }
                    try {
                        val _ = factory(undefined).then(
                            { module ->
                                script.remove()
                                resolve(module)
                                undefined
                            },
                            { err ->
                                script.remove()
                                reject(
                                    WasmModuleLoadException(
                                        WasmLoadFailure(
                                            moduleName = name,
                                            loaderUrl = loaderUrl,
                                            kind = WasmLoadFailureKind.FACTORY_REJECTED,
                                            detail = "$err",
                                        )
                                    )
                                )
                                undefined
                            },
                        )
                    } catch (t: Throwable) {
                        // Defensive: `jsTypeOf` said the global is callable, but the actual
                        // invocation can still throw (e.g. a partially-initialized global).
                        script.remove()
                        reject(
                            WasmModuleLoadException(
                                WasmLoadFailure(
                                    moduleName = name,
                                    loaderUrl = loaderUrl,
                                    kind = WasmLoadFailureKind.FACTORY_REJECTED,
                                    detail = t.message ?: t.toString(),
                                )
                            )
                        )
                    }
                },
            )
            script.addEventListener(
                "error",
                { _: Event ->
                    script.remove()
                    reject(
                        WasmModuleLoadException(
                            WasmLoadFailure(
                                moduleName = name,
                                loaderUrl = loaderUrl,
                                kind = WasmLoadFailureKind.SCRIPT_ERROR,
                                detail = "the script element fired an error event",
                            )
                        )
                    )
                },
            )
            document.head?.appendChild(script)
        }
    }
}

private fun <T : Any> callFactory(
    name: String,
    loaderUrl: String,
    factoryName: String,
    moduleArgs: dynamic,
    factory: (moduleArgs: dynamic) -> Promise<T>,
    onFailure: () -> Unit,
): Promise<T> {
    val globalFactory = globalFactory(factoryName)
    val failureKind = WasmLoadFailure.failureKind(
        factoryIsFunction = jsTypeOf(globalFactory) == "function",
    )
    if (failureKind != null) {
        onFailure()
        return rejected(
            WasmLoadFailure(
                moduleName = name,
                loaderUrl = loaderUrl,
                kind = failureKind,
                detail = "the global '$factoryName' is ${jsTypeOf(globalFactory)}",
            ),
        )
    }
    return try {
        factory(moduleArgs)
    } catch (t: Throwable) {
        onFailure()
        rejected(
            WasmLoadFailure(
                moduleName = name,
                loaderUrl = loaderUrl,
                kind = WasmLoadFailureKind.FACTORY_REJECTED,
                detail = t.message ?: t.toString(),
            ),
        )
    }
}

private fun <T> rejected(failure: WasmLoadFailure): Promise<T> =
    Promise { _, reject -> reject(WasmModuleLoadException(failure)) }

/**
 * The Emscripten module arguments for a load in a worker. Emscripten finds the `.wasm` next to the
 * script that defined the factory, which in a worker is the worker's own script (`/`), not the
 * loader (`/wasm/`), so `locateFile` points it back at the loader's directory. The window path
 * passes no arguments (`undefined`), exactly as before, and the factory falls back to its defaults.
 */
private fun workerModuleArgs(loaderUrl: String): dynamic {
    val directory = loaderUrl.substringBeforeLast('/') + "/"
    val args: dynamic = js("({})")
    args.locateFile = { path: String, _: String -> directory + path }
    return args
}

/** The factory global the loader defined: `window` and a worker's `self` are both `globalThis`. */
@Suppress("UnusedParameter") // Read by the js() expression.
private fun globalFactory(factoryName: String): Any? = js("globalThis[factoryName]")

/** False in a worker, where the loader goes through `importScripts` instead of a `<script>`. */
private fun hasDocument(): Boolean = js("typeof document !== 'undefined'").unsafeCast<Boolean>()

private fun scriptSelector(name: String): String = "script[data-chipbox-wasm=\"$name\"]"

private fun removeScript(name: String) {
    if (!hasDocument()) return
    (document.querySelector(scriptSelector(name)) as? HTMLScriptElement)?.remove()
}

private suspend fun <T> Promise<T>.awaitModule(name: String, loaderUrl: String): T =
    suspendCancellableCoroutine { cont ->
        val _ = then(
            { module ->
                cont.resume(module)
                undefined
            },
            { err ->
                cont.resumeWithException(
                    err as? WasmModuleLoadException
                        ?: WasmModuleLoadException(
                            WasmLoadFailure(
                                moduleName = name,
                                loaderUrl = loaderUrl,
                                kind = WasmLoadFailureKind.MODULE_REJECTED,
                                detail = "$err",
                            )
                        ),
                )
                undefined
            },
        )
    }

/**
 * A failed module load as [loadWasmModule] throws it: a `RuntimeException` whose message is
 * [failure]'s, with the classification kept for callers that report it (the emulator worker).
 */
class WasmModuleLoadError(val failure: WasmLoadFailure, cause: Throwable) : RuntimeException(failure.message, cause)

/** Carries the classified failure through the Promise machinery so the message is preserved. */
private class WasmModuleLoadException(val failure: WasmLoadFailure) : RuntimeException(failure.message)

private const val MILLIS_PER_SECOND = 1_000L

/** The name a worker's `importScripts` gives a loader that did not parse as JavaScript. */
private const val SYNTAX_ERROR = "SyntaxError"

/** Upper bound for the script fetch *and* the Emscripten module (`.wasm`) initialization. */
private const val LOAD_TIMEOUT_MS = 10_000L
