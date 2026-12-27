package net.sigmabeta.chipbox.js.worker

import kotlin.js.jsTypeOf
import net.sigmabeta.chipbox.player.common.LoopDetection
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
 * | `list-extensions` | `core` | `extensions` (`core`, `extensions`: array of strings) or `failed` |
 * | `render-probe` | `core`, `extension`, `track`, `bytes` (ArrayBuffer), `frames`, optional `siblings` | `rendered` (`core`, `sampleRate`, `frames`, `pcm`) or `failed` |
 * | `open-render` | `render`, `core`, `mainFile`, `files`, `trackNumber`, `trackLengthMs`, `fadeLengthMs`, `title`, `chunkFrames`, `window`, `searchForLoop` | `render-opened` (`render`, `sampleRate`) or `failed`; then `render-chunk`s, at most one `render-loop-searched` and one `render-end` |
 * | `render-ack` | `render`, `chunks` | — |
 * | `close-render` | `render` | `render-closed` (`render`) |
 *
 * `failed` carries `request` (the request's `type`), `message` and, for a module that failed to
 * load, `failureKind` (a `WasmLoadFailureKind` name). `pcm` is interleaved stereo signed 16-bit
 * PCM, transferred, not copied; so are a request's `bytes`. `siblings` and `files` are arrays of
 * `{ name, bytes }` (also transferred): for a probe, files staged next to the track, such as a
 * PSF-family `_lib`; for a render, every staged file, the track itself named `mainFile`.
 *
 * ### Worker renders
 * A worker render is one track rendered ahead by the worker for the page's PCM cache. The page
 * numbers its renders (`render`); every later message about one carries that number, so a message
 * about a render the page has already closed is recognised and dropped. After `render-opened` the
 * worker renders at full speed and posts the committed PCM (already through the shared
 * `RenderCommitGate`, so silence is trimmed and loudness measured in the worker) as `render-chunk`s
 * of up to `chunkFrames` frames: `seq`, `zeroFramesBefore` (a held silent gap to write as zeros
 * before the chunk's PCM), `frames`, `pcm`, the loudness so far (`loudnessLufs`, `truePeakDbtp`)
 * and the emulator's latest `diagnostics`. At most `window` chunks are unacknowledged at a time:
 * the worker stops rendering until the page returns credit with `render-ack`. `render-end` closes
 * the stream: `error` (null when the track ended), `crashed` (the render threw, rather than the
 * emulator reporting an error), `framesRendered` (every frame the emulator produced, held silence
 * included), the final loudness and, when trailing silence was trimmed, `droppedFrames` and
 * `silentFromFrame`. With `searchForLoop` the worker also searches the committed audio for a loop, or
 * for where the song ends by itself, and posts the answer once, as `render-loop-searched`. Its `result` is
 * `loop` (with `loopStartSec`, `loopLengthSec` and `confirmSec`), `end` (with `endFrame`) or `none`. It
 * follows the chunk that ends with the audio that decided it, or comes just before the `render-end` when
 * the track ended first; a render that fails first sends it only if the search was holding back an
 * answer. It costs no credit. `close-render` stops a render at any point, even before it
 * opened; `render-closed` follows once the worker has torn the emulator down and deleted the
 * render's files. Each core renders one track at a time, so a render waits for the previous render
 * on its core to be torn down before it loads.
 *
 * ### Unsolicited
 * `worker-error` (`message`, `id` -1) tells the page the worker could not read a message the page
 * sent (its `messageerror` event); the page cannot know which request was lost, so it replaces the
 * worker.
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

    /**
     * Starts worker render [render]: stages [files] (the track itself is [mainFile]) and renders
     * sub-track [trackNumber] with [core]'s emulator for [trackLengthMs] plus [fadeLengthMs], in
     * chunks of up to [chunkFrames] frames, with at most [window] unacknowledged. With
     * [searchForLoop] it also searches the committed audio for a loop.
     */
    class OpenRender(
        override val id: Int,
        val render: Int,
        val core: String,
        val mainFile: String,
        val files: List<StagedFile>,
        val trackNumber: Int,
        val trackLengthMs: Long,
        val fadeLengthMs: Long,
        val title: String,
        val chunkFrames: Int,
        val window: Int,
        val searchForLoop: Boolean = false,
    ) : EmulatorWorkerRequest

    /** The file extensions [core] claims, as its emulator's `supportedFileExtensions` lists them. */
    data class ListExtensions(override val id: Int, val core: String) : EmulatorWorkerRequest

    /** Returns credit for [chunks] chunks of worker render [render]: the page has written them. */
    data class RenderAck(override val id: Int, val render: Int, val chunks: Int) : EmulatorWorkerRequest

    /** Stops worker render [render] and releases its core and files. */
    data class CloseRender(override val id: Int, val render: Int) : EmulatorWorkerRequest
}

/**
 * A file the worker stages under its own [name]: a probed track's sibling (a PSF-family `_lib`, a
 * `.gsflib`), or any file of a worker render's staged track directory.
 */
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

    /** Worker render [render] loaded its track; its PCM is at [sampleRate] Hz. */
    data class RenderOpened(override val id: Int, val render: Int, val sampleRate: Int) : EmulatorWorkerResponse

    /**
     * Committed audio of worker render [render], number [seq] from 0: [zeroFramesBefore] zero
     * frames, then [frames] frames of interleaved 16-bit stereo in [pcm]. [loudnessLufs] and
     * [truePeakDbtp] measure everything committed so far; [diagnostics] is the emulator's latest.
     */
    class RenderChunk(
        override val id: Int,
        val render: Int,
        val seq: Int,
        val zeroFramesBefore: Long,
        val frames: Int,
        val pcm: ArrayBuffer,
        val loudnessLufs: Double,
        val truePeakDbtp: Double,
        val diagnostics: String?,
    ) : EmulatorWorkerResponse

    /** Worker render [render]'s loop search is over; [detection] is never [LoopDetection.Searching]. */
    data class RenderLoopSearched(
        override val id: Int,
        val render: Int,
        val detection: LoopDetection,
    ) : EmulatorWorkerResponse

    /**
     * Worker render [render] is over: the track ended ([error] null) or failed with [error]
     * ([crashed] when the render threw), after the emulator had produced [framesRendered] frames.
     * [droppedFrames] and [silentFromFrame] are set when trailing silence was trimmed. The loudness
     * figures are final.
     */
    data class RenderEnd(
        override val id: Int,
        val render: Int,
        val error: String?,
        val crashed: Boolean,
        val loudnessLufs: Double,
        val truePeakDbtp: Double,
        val droppedFrames: Long? = null,
        val silentFromFrame: Long? = null,
        val framesRendered: Long = 0L,
    ) : EmulatorWorkerResponse

    /** Worker render [render] is closed: its emulator is torn down and its files are deleted. */
    data class RenderClosed(override val id: Int, val render: Int) : EmulatorWorkerResponse

    /** [core] claims [extensions]; the answer to `list-extensions`. */
    data class Extensions(override val id: Int, val core: String, val extensions: List<String>) : EmulatorWorkerResponse

    /** The worker could not read a message from the page; [message] says what happened. */
    data class WorkerError(override val id: Int, val message: String) : EmulatorWorkerResponse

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
    const val VERSION = 6

    /** The worker bundle's file name, which is also its identity in [EmulatorWorkerResponse.Pong]. */
    const val BUNDLE = "chipbox-worker.js"

    const val PING = "ping"
    const val PONG = "pong"
    const val LOAD_CORE = "load-core"
    const val CORE_LOADED = "core-loaded"
    const val RENDER_PROBE = "render-probe"
    const val RENDERED = "rendered"
    const val FAILED = "failed"
    const val OPEN_RENDER = "open-render"
    const val RENDER_OPENED = "render-opened"
    const val RENDER_CHUNK = "render-chunk"
    const val RENDER_LOOP_SEARCHED = "render-loop-searched"
    const val RENDER_END = "render-end"
    const val RENDER_ACK = "render-ack"
    const val CLOSE_RENDER = "close-render"
    const val RENDER_CLOSED = "render-closed"
    const val WORKER_ERROR = "worker-error"
    const val LIST_EXTENSIONS = "list-extensions"
    const val EXTENSIONS = "extensions"

    // The `result` of a RENDER_LOOP_SEARCHED.
    private const val RESULT_LOOP = "loop"
    private const val RESULT_END = "end"
    private const val RESULT_NONE = "none"

    /** A stereo 16-bit frame. */
    private const val BYTES_PER_FRAME = 4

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

            is EmulatorWorkerRequest.ListExtensions -> {
                message.type = LIST_EXTENSIONS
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
                message.siblings = encodeFiles(request.siblings)
                EncodedWorkerMessage(message, arrayOf<Any>(request.bytes) + request.siblings.map { it.bytes })
            }

            is EmulatorWorkerRequest.OpenRender -> {
                message.type = OPEN_RENDER
                message.render = request.render
                message.core = request.core
                message.mainFile = request.mainFile
                message.files = encodeFiles(request.files)
                message.trackNumber = request.trackNumber
                message.trackLengthMs = request.trackLengthMs.toDouble()
                message.fadeLengthMs = request.fadeLengthMs.toDouble()
                message.title = request.title
                message.chunkFrames = request.chunkFrames
                message.window = request.window
                message.searchForLoop = request.searchForLoop
                EncodedWorkerMessage(message, request.files.map<StagedFile, Any> { it.bytes }.toTypedArray())
            }

            is EmulatorWorkerRequest.RenderAck -> {
                message.type = RENDER_ACK
                message.render = request.render
                message.chunks = request.chunks
                EncodedWorkerMessage(message, emptyArray())
            }

            is EmulatorWorkerRequest.CloseRender -> {
                message.type = CLOSE_RENDER
                message.render = request.render
                EncodedWorkerMessage(message, emptyArray())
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

            is EmulatorWorkerResponse.RenderOpened -> {
                message.type = RENDER_OPENED
                message.render = response.render
                message.sampleRate = response.sampleRate
                EncodedWorkerMessage(message, emptyArray())
            }

            is EmulatorWorkerResponse.RenderChunk -> {
                message.type = RENDER_CHUNK
                message.render = response.render
                message.seq = response.seq
                message.zeroFramesBefore = response.zeroFramesBefore.toDouble()
                message.frames = response.frames
                message.pcm = response.pcm
                message.loudnessLufs = response.loudnessLufs
                message.truePeakDbtp = response.truePeakDbtp
                message.diagnostics = response.diagnostics
                EncodedWorkerMessage(message, arrayOf(response.pcm))
            }

            is EmulatorWorkerResponse.RenderLoopSearched -> {
                message.type = RENDER_LOOP_SEARCHED
                message.render = response.render
                encodeResult(message, response.detection)
                EncodedWorkerMessage(message, emptyArray())
            }

            is EmulatorWorkerResponse.RenderEnd -> {
                message.type = RENDER_END
                message.render = response.render
                message.error = response.error
                message.crashed = response.crashed
                message.loudnessLufs = response.loudnessLufs
                message.truePeakDbtp = response.truePeakDbtp
                message.framesRendered = response.framesRendered.toDouble()
                message.droppedFrames = response.droppedFrames?.toDouble()
                message.silentFromFrame = response.silentFromFrame?.toDouble()
                EncodedWorkerMessage(message, emptyArray())
            }

            is EmulatorWorkerResponse.RenderClosed -> {
                message.type = RENDER_CLOSED
                message.render = response.render
                EncodedWorkerMessage(message, emptyArray())
            }

            is EmulatorWorkerResponse.Extensions -> {
                message.type = EXTENSIONS
                message.core = response.core
                message.extensions = response.extensions.toTypedArray()
                EncodedWorkerMessage(message, emptyArray())
            }

            is EmulatorWorkerResponse.WorkerError -> {
                message.type = WORKER_ERROR
                message.message = response.message
                EncodedWorkerMessage(message, emptyArray())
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

            LIST_EXTENSIONS -> EmulatorWorkerRequest.ListExtensions(id, data.string("core"))

            RENDER_PROBE -> EmulatorWorkerRequest.RenderProbe(
                id = id,
                core = data.string("core"),
                extension = data.string("extension"),
                track = data.int("track"),
                bytes = data.arrayBuffer("bytes"),
                frames = data.int("frames"),
                siblings = data.files("siblings"),
            )

            OPEN_RENDER -> EmulatorWorkerRequest.OpenRender(
                id = id,
                render = data.int("render"),
                core = data.string("core"),
                mainFile = data.string("mainFile"),
                files = data.files("files"),
                trackNumber = data.int("trackNumber"),
                trackLengthMs = data.long("trackLengthMs"),
                fadeLengthMs = data.long("fadeLengthMs"),
                title = data.string("title"),
                chunkFrames = data.int("chunkFrames"),
                window = data.int("window"),
                searchForLoop = data.boolean("searchForLoop"),
            )

            RENDER_ACK -> EmulatorWorkerRequest.RenderAck(id, data.int("render"), data.int("chunks"))

            CLOSE_RENDER -> EmulatorWorkerRequest.CloseRender(id, data.int("render"))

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

            RENDER_OPENED -> EmulatorWorkerResponse.RenderOpened(id, data.int("render"), data.int("sampleRate"))

            RENDER_CHUNK -> EmulatorWorkerResponse.RenderChunk(
                id = id,
                render = data.int("render"),
                seq = data.int("seq"),
                zeroFramesBefore = data.long("zeroFramesBefore"),
                frames = data.int("frames"),
                pcm = data.arrayBuffer("pcm"),
                loudnessLufs = data.number("loudnessLufs"),
                truePeakDbtp = data.number("truePeakDbtp"),
                diagnostics = data.optionalString("diagnostics"),
            ).also(::checkChunkSizes)

            RENDER_LOOP_SEARCHED ->
                EmulatorWorkerResponse.RenderLoopSearched(id, data.int("render"), loopDetection(data))

            RENDER_END -> EmulatorWorkerResponse.RenderEnd(
                id = id,
                render = data.int("render"),
                error = data.optionalString("error"),
                crashed = data.boolean("crashed"),
                loudnessLufs = data.number("loudnessLufs"),
                truePeakDbtp = data.number("truePeakDbtp"),
                framesRendered = data.long("framesRendered"),
                droppedFrames = data.optionalLong("droppedFrames"),
                silentFromFrame = data.optionalLong("silentFromFrame"),
            )

            RENDER_CLOSED -> EmulatorWorkerResponse.RenderClosed(id, data.int("render"))

            WORKER_ERROR -> EmulatorWorkerResponse.WorkerError(id, data.string("message"))

            EXTENSIONS -> EmulatorWorkerResponse.Extensions(id, data.string("core"), data.strings("extensions"))

            FAILED -> EmulatorWorkerResponse.Failed(
                id = id,
                request = data.string("request"),
                message = data.string("message"),
                failureKind = data.optionalString("failureKind"),
            )

            else -> throw MalformedWorkerMessage("unknown response type '$type'")
        }
    }

    /**
     * A chunk's counts are never negative and its PCM is exactly [EmulatorWorkerResponse.RenderChunk.frames] stereo 16-bit
     * frames: the page appends `frames` frames from it, so a short buffer would read past its end
     * and a long one would drop audio.
     */
    private fun checkChunkSizes(chunk: EmulatorWorkerResponse.RenderChunk) {
        if (chunk.frames < 0) throw MalformedWorkerMessage("'frames' is negative (${chunk.frames})")
        if (chunk.zeroFramesBefore < 0) {
            throw MalformedWorkerMessage("'zeroFramesBefore' is negative (${chunk.zeroFramesBefore})")
        }
        val expected = chunk.frames.toLong() * BYTES_PER_FRAME
        if (chunk.pcm.byteLength.toLong() != expected) {
            throw MalformedWorkerMessage(
                "'pcm' holds ${chunk.pcm.byteLength} bytes; ${chunk.frames} frames need $expected",
            )
        }
    }

    private fun encodeResult(message: dynamic, detection: LoopDetection) {
        when (detection) {
            is LoopDetection.Found -> {
                message.result = RESULT_LOOP
                message.loopStartSec = detection.loopStartSec
                message.loopLengthSec = detection.loopLengthSec
                message.confirmSec = detection.confirmSec
            }

            is LoopDetection.Ended -> {
                message.result = RESULT_END
                message.endFrame = detection.endFrame.toDouble()
            }

            LoopDetection.NoLoop -> message.result = RESULT_NONE

            LoopDetection.Searching -> throw IllegalArgumentException("a search that goes on has no answer to send")
        }
    }

    /** An answer the page can compute a play length from. */
    private fun loopDetection(data: Any?): LoopDetection = when (val result = data.string("result")) {
        RESULT_LOOP -> loop(data)

        RESULT_END -> LoopDetection.Ended(data.long("endFrame")).also {
            if (it.endFrame <= 0L) throw MalformedWorkerMessage("not an end: $it")
        }

        RESULT_NONE -> LoopDetection.NoLoop

        else -> throw MalformedWorkerMessage("unknown result '$result'")
    }

    /** A loop with a start from 0 and a positive length, both finite. */
    private fun loop(data: Any?): LoopDetection.Found {
        val found = LoopDetection.Found(
            loopStartSec = data.number("loopStartSec"),
            loopLengthSec = data.number("loopLengthSec"),
            confirmSec = data.number("confirmSec"),
        )
        val valid = found.loopStartSec.isFinite() && found.loopStartSec >= 0.0 &&
            found.loopLengthSec.isFinite() && found.loopLengthSec > 0.0
        if (!valid) throw MalformedWorkerMessage("not a loop: $found")
        return found
    }

    /** The `type` of [data] when it has one, for a failure reply to a message that did not decode. */
    fun typeOf(data: Any?): String = data.field("type") as? String ?: "unknown"

    /** The `render` number of [data] when it has a whole one, even if the rest does not decode. */
    fun renderOf(data: Any?): Int? = data.field("render").let { value ->
        if (jsTypeOf(value) != "number") return@let null
        val number = value.unsafeCast<Double>()
        if (number == number.toInt().toDouble()) number.toInt() else null
    }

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

    private fun Any?.long(key: String): Long {
        val value = number(key)
        if (value != value.toLong().toDouble()) throw MalformedWorkerMessage("'$key' is not a whole number")
        return value.toLong()
    }

    private fun Any?.boolean(key: String): Boolean =
        field(key) as? Boolean ?: throw MalformedWorkerMessage("'$key' is not a boolean")

    /** A string field that may be absent, null or undefined. */
    private fun Any?.optionalString(key: String): String? = when (val value = field(key)) {
        null -> null
        is String -> value
        else -> throw MalformedWorkerMessage("'$key' is not a string")
    }

    /** A whole-number field that may be absent, null or undefined. */
    private fun Any?.optionalLong(key: String): Long? = if (field(key) == null) null else long(key)

    private fun Any?.strings(key: String): List<String> {
        val value = field(key)
        if (!js("Array").isArray(value).unsafeCast<Boolean>()) throw MalformedWorkerMessage("'$key' is not an array")
        return value.unsafeCast<Array<Any?>>().map { it as? String ?: throw MalformedWorkerMessage("'$key' holds a non-string") }
    }

    private fun Any?.files(key: String): List<StagedFile> {
        val value = field(key) ?: return emptyList()
        if (!js("Array").isArray(value).unsafeCast<Boolean>()) throw MalformedWorkerMessage("'$key' is not an array")
        return value.unsafeCast<Array<Any?>>().map { StagedFile(it.string("name"), it.arrayBuffer("bytes")) }
    }

    private fun encodeFiles(files: List<StagedFile>): Array<dynamic> = files.map { staged ->
        val file: dynamic = js("({})")
        file.name = staged.name
        file.bytes = staged.bytes
        file
    }.toTypedArray()

    private fun Any?.arrayBuffer(key: String): ArrayBuffer {
        val value = field(key)
        if (value !is ArrayBuffer) throw MalformedWorkerMessage("'$key' is not an ArrayBuffer")
        return value
    }
}
