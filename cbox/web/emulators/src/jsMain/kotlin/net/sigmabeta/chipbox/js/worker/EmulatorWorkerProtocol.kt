package net.sigmabeta.chipbox.js.worker

import kotlin.js.jsTypeOf
import org.khronos.webgl.ArrayBuffer

/**
 * The messages between a page and the emulator worker (`chipbox-worker.js`).
 *
 * On the wire every message is a plain object with a `type` and the request's `id`, which the
 * response echoes, so a page can match replies to requests. Kotlin classes do not survive
 * `postMessage` (the structured clone drops their prototypes), so [EmulatorWorkerProtocol] encodes
 * and decodes them here, and both ends share this one definition.
 *
 * | request `type` | fields | response `type` |
 * |---|---|---|
 * | `ping` | — | `pong` (`bundle`, `protocolVersion`) |
 * | `load-core` | `core` | `core-loaded` (`core`, `elapsedMs`) or `failed` |
 * | `render-probe` | `core`, `extension`, `track`, `bytes` (ArrayBuffer), `frames`, optional `siblings` | `rendered` (`core`, `sampleRate`, `frames`, `pcm`) or `failed` |
 *
 * `failed` carries `request` (the request's `type`), `message` and, for a module that failed to
 * load, `failureKind` (a `WasmLoadFailureKind` name). `pcm` is interleaved stereo signed 16-bit
 * PCM, transferred, not copied; so are a request's `bytes`. `siblings` is an array of
 * `{ name, bytes }`: files staged next to the track, such as a PSF-family `_lib` (also transferred).
 */
sealed interface EmulatorWorkerRequest {
    val id: Int

    /** Asks the worker who it is; answered with [EmulatorWorkerResponse.Pong]. */
    data class Ping(override val id: Int) : EmulatorWorkerRequest

    /** Loads the Emscripten module of [core] (a `WasmCores` name) inside the worker. */
    data class LoadCore(override val id: Int, val core: String) : EmulatorWorkerRequest

    /**
     * Stages [bytes] as a track file with [extension], and [siblings] next to it, loads sub-track
     * [track] with [core]'s emulator and renders up to [frames] stereo frames.
     */
    class RenderProbe(
        override val id: Int,
        val core: String,
        val extension: String,
        val track: Int,
        val bytes: ArrayBuffer,
        val frames: Int,
        val siblings: List<StagedFile> = emptyList(),
    ) : EmulatorWorkerRequest
}

/** A file staged next to a probed track, under its own [name] (a PSF-family `_lib`, a `.gsflib`). */
class StagedFile(val name: String, val bytes: ArrayBuffer)

sealed interface EmulatorWorkerResponse {
    val id: Int

    /** The worker bundle's identity. */
    data class Pong(override val id: Int, val bundle: String, val protocolVersion: Int) : EmulatorWorkerResponse

    /** [core]'s module is loaded; [elapsedMs] is this request's wait for it. */
    data class CoreLoaded(override val id: Int, val core: String, val elapsedMs: Double) : EmulatorWorkerResponse

    /** [frames] stereo frames at [sampleRate] Hz, as interleaved 16-bit PCM in [pcm]. */
    class Rendered(
        override val id: Int,
        val core: String,
        val sampleRate: Int,
        val frames: Int,
        val pcm: ArrayBuffer,
    ) : EmulatorWorkerResponse

    /**
     * The request of `type` [request] failed. [failureKind] names the `WasmLoadFailureKind` when a
     * module load failed, and is null otherwise.
     */
    data class Failed(
        override val id: Int,
        val request: String,
        val message: String,
        val failureKind: String? = null,
    ) : EmulatorWorkerResponse
}

/** A message ready for `postMessage`: the plain object and the buffers to transfer with it. */
class EncodedWorkerMessage(val message: Any, val transfer: Array<Any>)

/** Thrown by a decode for a message that is not a well-formed protocol message. */
class MalformedWorkerMessage(message: String) : IllegalArgumentException(message)

object EmulatorWorkerProtocol {
    /** Bumped whenever a message's shape changes. */
    const val VERSION = 1

    /** The worker bundle's file name, which is also its identity in [EmulatorWorkerResponse.Pong]. */
    const val BUNDLE = "chipbox-worker.js"

    const val PING = "ping"
    const val PONG = "pong"
    const val LOAD_CORE = "load-core"
    const val CORE_LOADED = "core-loaded"
    const val RENDER_PROBE = "render-probe"
    const val RENDERED = "rendered"
    const val FAILED = "failed"

    fun encode(request: EmulatorWorkerRequest): EncodedWorkerMessage {
        val message = message(request.id)
        return when (request) {
            is EmulatorWorkerRequest.Ping -> {
                message.type = PING
                EncodedWorkerMessage(message, emptyArray())
            }

            is EmulatorWorkerRequest.LoadCore -> {
                message.type = LOAD_CORE
                message.core = request.core
                EncodedWorkerMessage(message, emptyArray())
            }

            is EmulatorWorkerRequest.RenderProbe -> {
                message.type = RENDER_PROBE
                message.core = request.core
                message.extension = request.extension
                message.track = request.track
                message.bytes = request.bytes
                message.frames = request.frames
                message.siblings = request.siblings.map { sibling ->
                    val file: dynamic = js("({})")
                    file.name = sibling.name
                    file.bytes = sibling.bytes
                    file
                }.toTypedArray()
                EncodedWorkerMessage(message, arrayOf<Any>(request.bytes) + request.siblings.map { it.bytes })
            }
        }
    }

    fun encode(response: EmulatorWorkerResponse): EncodedWorkerMessage {
        val message = message(response.id)
        return when (response) {
            is EmulatorWorkerResponse.Pong -> {
                message.type = PONG
                message.bundle = response.bundle
                message.protocolVersion = response.protocolVersion
                EncodedWorkerMessage(message, emptyArray())
            }

            is EmulatorWorkerResponse.CoreLoaded -> {
                message.type = CORE_LOADED
                message.core = response.core
                message.elapsedMs = response.elapsedMs
                EncodedWorkerMessage(message, emptyArray())
            }

            is EmulatorWorkerResponse.Rendered -> {
                message.type = RENDERED
                message.core = response.core
                message.sampleRate = response.sampleRate
                message.frames = response.frames
                message.pcm = response.pcm
                EncodedWorkerMessage(message, arrayOf(response.pcm))
            }

            is EmulatorWorkerResponse.Failed -> {
                message.type = FAILED
                message.request = response.request
                message.message = response.message
                message.failureKind = response.failureKind
                EncodedWorkerMessage(message, emptyArray())
            }
        }
    }

    /** Decodes a request; throws [MalformedWorkerMessage] for anything else. */
    fun decodeRequest(data: Any?): EmulatorWorkerRequest {
        val id = data.int("id")
        return when (val type = data.string("type")) {
            PING -> EmulatorWorkerRequest.Ping(id)

            LOAD_CORE -> EmulatorWorkerRequest.LoadCore(id, data.string("core"))

            RENDER_PROBE -> EmulatorWorkerRequest.RenderProbe(
                id = id,
                core = data.string("core"),
                extension = data.string("extension"),
                track = data.int("track"),
                bytes = data.arrayBuffer("bytes"),
                frames = data.int("frames"),
                siblings = data.siblings(),
            )

            else -> throw MalformedWorkerMessage("unknown request type '$type'")
        }
    }

    /** Decodes a response; throws [MalformedWorkerMessage] for anything else. */
    fun decodeResponse(data: Any?): EmulatorWorkerResponse {
        val id = data.int("id")
        return when (val type = data.string("type")) {
            PONG -> EmulatorWorkerResponse.Pong(id, data.string("bundle"), data.int("protocolVersion"))

            CORE_LOADED -> EmulatorWorkerResponse.CoreLoaded(id, data.string("core"), data.number("elapsedMs"))

            RENDERED -> EmulatorWorkerResponse.Rendered(
                id = id,
                core = data.string("core"),
                sampleRate = data.int("sampleRate"),
                frames = data.int("frames"),
                pcm = data.arrayBuffer("pcm"),
            )

            FAILED -> EmulatorWorkerResponse.Failed(
                id = id,
                request = data.string("request"),
                message = data.string("message"),
                failureKind = data.field("failureKind") as? String,
            )

            else -> throw MalformedWorkerMessage("unknown response type '$type'")
        }
    }

    /** The `type` of [data] when it has one, for a failure reply to a message that did not decode. */
    fun typeOf(data: Any?): String = data.field("type") as? String ?: "unknown"

    /** The `id` of [data] when it has one, for a failure reply to a message that did not decode. */
    fun idOf(data: Any?): Int = data.field("id").let { if (jsTypeOf(it) == "number") it.unsafeCast<Int>() else -1 }

    private fun message(id: Int): dynamic {
        val message: dynamic = js("({})")
        message.id = id
        return message
    }

    private fun Any?.field(key: String): Any? =
        if (this == null || jsTypeOf(this) != "object") null else asDynamic()[key].unsafeCast<Any?>()

    private fun Any?.string(key: String): String =
        field(key) as? String ?: throw MalformedWorkerMessage("'$key' is not a string")

    private fun Any?.number(key: String): Double {
        val value = field(key)
        if (jsTypeOf(value) != "number") throw MalformedWorkerMessage("'$key' is not a number")
        return value.unsafeCast<Double>()
    }

    private fun Any?.int(key: String): Int {
        val value = number(key)
        if (value != value.toInt().toDouble()) throw MalformedWorkerMessage("'$key' is not a whole number")
        return value.toInt()
    }

    private fun Any?.siblings(): List<StagedFile> {
        val value = field("siblings") ?: return emptyList()
        if (!js("Array").isArray(value).unsafeCast<Boolean>()) throw MalformedWorkerMessage("'siblings' is not an array")
        return value.unsafeCast<Array<Any?>>().map { StagedFile(it.string("name"), it.arrayBuffer("bytes")) }
    }

    private fun Any?.arrayBuffer(key: String): ArrayBuffer {
        val value = field(key)
        if (value !is ArrayBuffer) throw MalformedWorkerMessage("'$key' is not an ArrayBuffer")
        return value
    }
}
