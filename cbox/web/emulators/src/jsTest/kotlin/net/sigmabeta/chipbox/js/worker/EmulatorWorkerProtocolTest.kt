package net.sigmabeta.chipbox.js.worker

import net.sigmabeta.chipbox.player.common.LoopDetection
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int16Array
import org.khronos.webgl.Uint8Array
import org.khronos.webgl.get
import org.khronos.webgl.set
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Every message survives the trip a real `postMessage` makes: encode, structured clone with the
 * encoded transfer list, decode. Buffers named in the transfer list arrive with their bytes and
 * leave the sender's copy detached, so they were moved, not copied.
 */
class EmulatorWorkerProtocolTest {

    @Test
    fun simpleRequestsRoundTrip() {
        assertEquals(EmulatorWorkerRequest.Ping(1), roundTripRequest(EmulatorWorkerRequest.Ping(1)))
        assertEquals(
            EmulatorWorkerRequest.LoadCore(2, "usf"),
            roundTripRequest(EmulatorWorkerRequest.LoadCore(2, "usf")),
        )
        assertEquals(
            EmulatorWorkerRequest.ListExtensions(5, "vgmstream"),
            roundTripRequest(EmulatorWorkerRequest.ListExtensions(5, "vgmstream")),
        )
        assertEquals(
            EmulatorWorkerRequest.RenderAck(3, render = 7, chunks = 1),
            roundTripRequest(EmulatorWorkerRequest.RenderAck(3, render = 7, chunks = 1)),
        )
        assertEquals(
            EmulatorWorkerRequest.CloseRender(4, render = 7),
            roundTripRequest(EmulatorWorkerRequest.CloseRender(4, render = 7)),
        )
    }

    @Test
    fun openRenderRoundTripsAndTransfersEveryFile() {
        val track = bytesOf(1, 2, 3)
        val lib = bytesOf(9, 8, 7, 6)
        val request = EmulatorWorkerRequest.OpenRender(
            id = 5,
            render = 12,
            core = "psf",
            mainFile = "main.minipsf",
            files = listOf(StagedFile("main.minipsf", track), StagedFile("game.psflib", lib)),
            trackNumber = 3,
            // Past Int range: longs travel as JS numbers and must come back whole.
            trackLengthMs = 3_000_000_000L,
            fadeLengthMs = 10_000L,
            title = "Tomorrow",
            chunkFrames = 65_536,
            window = 2,
        )
        val encoded = EmulatorWorkerProtocol.encode(request)
        assertEquals(2, encoded.transfer.size)
        assertSame(track, encoded.transfer[0])
        assertSame(lib, encoded.transfer[1])

        val decoded = assertIs<EmulatorWorkerRequest.OpenRender>(EmulatorWorkerProtocol.decodeRequest(post(encoded)))
        assertEquals(12, decoded.render)
        assertEquals("psf", decoded.core)
        assertEquals("main.minipsf", decoded.mainFile)
        assertEquals(listOf("main.minipsf", "game.psflib"), decoded.files.map { it.name })
        assertEquals(listOf(1, 2, 3), bytes(decoded.files[0].bytes))
        assertEquals(listOf(9, 8, 7, 6), bytes(decoded.files[1].bytes))
        assertEquals(3, decoded.trackNumber)
        assertEquals(3_000_000_000L, decoded.trackLengthMs)
        assertEquals(10_000L, decoded.fadeLengthMs)
        assertEquals("Tomorrow", decoded.title)
        assertEquals(65_536, decoded.chunkFrames)
        assertEquals(2, decoded.window)
        assertDetached(track)
        assertDetached(lib)
    }

    @Test
    fun renderProbeRoundTripsWithSiblings() {
        val track = bytesOf(4, 5)
        val sibling = bytesOf(6)
        val request = EmulatorWorkerRequest.RenderProbe(
            id = 6,
            core = "gba",
            extension = "minigsf",
            track = 0,
            bytes = track,
            frames = 88_200,
            siblings = listOf(StagedFile("game.gsflib", sibling)),
        )
        val decoded = assertIs<EmulatorWorkerRequest.RenderProbe>(
            EmulatorWorkerProtocol.decodeRequest(post(EmulatorWorkerProtocol.encode(request))),
        )
        assertEquals("gba", decoded.core)
        assertEquals("minigsf", decoded.extension)
        assertEquals(88_200, decoded.frames)
        assertEquals(listOf(4, 5), bytes(decoded.bytes))
        assertEquals(listOf("game.gsflib"), decoded.siblings.map { it.name })
        assertEquals(listOf(6), bytes(decoded.siblings.single().bytes))
        assertDetached(track)
    }

    @Test
    fun simpleResponsesRoundTrip() {
        val responses = listOf(
            EmulatorWorkerResponse.Pong(1, EmulatorWorkerProtocol.BUNDLE, EmulatorWorkerProtocol.VERSION),
            EmulatorWorkerResponse.CoreLoaded(2, "gme", elapsedMs = 12.5),
            EmulatorWorkerResponse.RenderOpened(3, render = 4, sampleRate = 44_100),
            EmulatorWorkerResponse.RenderClosed(5, render = 4),
            EmulatorWorkerResponse.Failed(6, request = "open-render", message = "libgme: Wrong file type"),
            EmulatorWorkerResponse.Failed(7, request = "load-core", message = "no module", failureKind = "NETWORK"),
            EmulatorWorkerResponse.WorkerError(-1, "a message from the page could not be deserialized"),
            EmulatorWorkerResponse.Extensions(8, "vgmstream", listOf("adx", "hca", "brstm")),
            EmulatorWorkerResponse.Extensions(9, "vgmstream", emptyList()),
        )
        for (response in responses) assertEquals(response, roundTripResponse(response))
    }

    @Test
    fun renderEndRoundTripsWithAndWithoutATrim() {
        val ended = EmulatorWorkerResponse.RenderEnd(
            id = 8,
            render = 4,
            error = null,
            crashed = false,
            loudnessLufs = -14.25,
            truePeakDbtp = -0.5,
            droppedFrames = 220_500L,
            silentFromFrame = 5_000_000_000L,
        )
        assertEquals(ended, roundTripResponse(ended))

        val failed = EmulatorWorkerResponse.RenderEnd(
            id = 9,
            render = 4,
            error = "Track produced no audio within the first 5 seconds.",
            crashed = true,
            loudnessLufs = Double.NEGATIVE_INFINITY,
            truePeakDbtp = Double.NEGATIVE_INFINITY,
        )
        val decoded = assertIs<EmulatorWorkerResponse.RenderEnd>(roundTripResponse(failed))
        assertEquals(failed, decoded)
        assertNull(decoded.droppedFrames)
        assertNull(decoded.silentFromFrame)
    }

    @Test
    fun aRenderEndCarriesTheFramesRendered() {
        val failed = EmulatorWorkerResponse.RenderEnd(9, 4, "core exploded", true, -20.0, -1.0, framesRendered = 5_000_000_000L)
        assertEquals(failed, roundTripResponse(failed))
    }

    @Test
    fun aLoopSearchRoundTrips() {
        val found = LoopDetection.Found(loopStartSec = 0.0, loopLengthSec = 38.571, confirmSec = 90.86)
        for (detection in listOf(found, LoopDetection.NoLoop, LoopDetection.Ended(5_000_000_000L))) {
            val response = EmulatorWorkerResponse.RenderLoopSearched(13, render = 4, detection)
            assertEquals(response, roundTripResponse(response))
        }
        for (searchForLoop in listOf(true, false)) {
            val request = EmulatorWorkerRequest.OpenRender(
                id = 5,
                render = 12,
                core = "gme",
                mainFile = "main.nsf",
                files = listOf(StagedFile("main.nsf", bytesOf(1))),
                trackNumber = 3,
                trackLengthMs = 305_000L,
                fadeLengthMs = 6_000L,
                title = "Stage 1",
                chunkFrames = 65_536,
                window = 2,
                searchForLoop = searchForLoop,
            )
            assertEquals(searchForLoop, assertIs<EmulatorWorkerRequest.OpenRender>(roundTripRequest(request)).searchForLoop)
        }
        assertFalse(EmulatorWorkerRequest.OpenRender(1, 1, "gme", "a", emptyList(), 0, 0L, 0L, "t", 1, 1).searchForLoop)
    }

    @Test
    fun aLoopNoLengthCanBeComputedFromIsRejected() {
        val impossible = listOf(-1.0 to 10.0, Double.NaN to 10.0, 0.0 to 0.0, 0.0 to Double.POSITIVE_INFINITY, null to 10.0)
        for ((start, length) in impossible) {
            val message = obj(
                "id" to 1,
                "type" to "render-loop-searched",
                "render" to 1,
                "result" to "loop",
                "loopStartSec" to start,
                "loopLengthSec" to length,
                "confirmSec" to 90.0,
            )
            assertFailsWith<MalformedWorkerMessage>("$start $length") { EmulatorWorkerProtocol.decodeResponse(message) }
        }
    }

    @Test
    fun anEndNoLengthCanBeComputedFromOrAnUnknownResultIsRejected() {
        for ((result, endFrame) in listOf("end" to 0, "end" to -1, "end" to 1.5, "end" to null, "?" to 1, null to 1)) {
            val message = obj(
                "id" to 1,
                "type" to "render-loop-searched",
                "render" to 1,
                "result" to result,
                "endFrame" to endFrame,
            )
            assertFailsWith<MalformedWorkerMessage>("$result $endFrame") { EmulatorWorkerProtocol.decodeResponse(message) }
        }
    }

    @Test
    fun renderChunkRoundTripsAndTransfersItsPcm() {
        val samples = Int16Array(arrayOf<Short>(1, -1, Short.MAX_VALUE, Short.MIN_VALUE))
        val pcm = samples.buffer
        val chunk = EmulatorWorkerResponse.RenderChunk(
            id = 10,
            render = 4,
            seq = 3,
            zeroFramesBefore = 3_000_000_000L,
            frames = 2,
            pcm = pcm,
            loudnessLufs = -20.0,
            truePeakDbtp = -1.0,
            diagnostics = null,
        )
        val encoded = EmulatorWorkerProtocol.encode(chunk)
        assertEquals(1, encoded.transfer.size)
        assertSame(pcm, encoded.transfer[0])

        val decoded = assertIs<EmulatorWorkerResponse.RenderChunk>(
            EmulatorWorkerProtocol.decodeResponse(post(encoded)),
        )
        assertEquals(4, decoded.render)
        assertEquals(3, decoded.seq)
        assertEquals(3_000_000_000L, decoded.zeroFramesBefore)
        assertEquals(2, decoded.frames)
        assertEquals(-20.0, decoded.loudnessLufs)
        assertEquals(-1.0, decoded.truePeakDbtp)
        assertNull(decoded.diagnostics)
        val received = Int16Array(decoded.pcm)
        assertEquals(
            listOf<Short>(1, -1, Short.MAX_VALUE, Short.MIN_VALUE),
            (0 until received.length).map { received[it] },
        )
        assertDetached(pcm)

        val withDiagnostics = assertIs<EmulatorWorkerResponse.RenderChunk>(
            roundTripResponse(
                EmulatorWorkerResponse.RenderChunk(11, 4, 4, 0L, 0, ArrayBuffer(0), -20.0, -1.0, "voices: 8"),
            ),
        )
        assertEquals("voices: 8", withDiagnostics.diagnostics)
    }

    @Test
    fun renderedRoundTripsAndTransfersItsPcm() {
        val pcm = Int16Array(arrayOf<Short>(100, 200)).buffer
        val decoded = assertIs<EmulatorWorkerResponse.Rendered>(
            roundTripResponse(EmulatorWorkerResponse.Rendered(12, "vgm", sampleRate = 44_100, frames = 1, pcm = pcm)),
        )
        assertEquals("vgm", decoded.core)
        assertEquals(44_100, decoded.sampleRate)
        assertEquals(1, decoded.frames)
        assertEquals(4, decoded.pcm.byteLength)
        assertDetached(pcm)
    }

    @Test
    fun malformedMessagesAreRejected() {
        val requests = listOf(
            null,
            "ping",
            obj("id" to 1, "type" to "shout"),
            obj("type" to "ping"),
            obj("id" to 1, "type" to "render-ack", "render" to 1.5, "chunks" to 1),
            obj("id" to 1, "type" to "load-core", "core" to 7),
            obj(
                "id" to 1,
                "type" to "open-render",
                "render" to 1,
                "core" to "gme",
                "mainFile" to "a",
                "files" to "nope",
                "trackNumber" to 0,
                "trackLengthMs" to 0,
                "fadeLengthMs" to 0,
                "title" to "t",
                "chunkFrames" to 1,
                "window" to 1,
            ),
        )
        for (request in requests) {
            assertFailsWith<MalformedWorkerMessage> { EmulatorWorkerProtocol.decodeRequest(request) }
        }
        val responses = listOf(
            obj(
                "id" to 1,
                "type" to "render-chunk",
                "render" to 1,
                "seq" to 0,
                "zeroFramesBefore" to 0,
                "frames" to 1,
                "pcm" to arrayOf(1, 2),
                "loudnessLufs" to 0,
                "truePeakDbtp" to 0,
            ),
            obj(
                "id" to 1,
                "type" to "render-end",
                "render" to 1,
                "error" to null,
                "crashed" to "no",
                "loudnessLufs" to 0,
                "truePeakDbtp" to 0,
            ),
            obj("id" to 1, "type" to "ping"),
        )
        for (response in responses) {
            assertFailsWith<MalformedWorkerMessage> { EmulatorWorkerProtocol.decodeResponse(response) }
        }
    }

    @Test
    fun aRenderChunkWhosePcmDoesNotMatchItsFramesIsRejected() {
        fun chunk(frames: Int, zeroFramesBefore: Int, bytes: Int) = obj(
            "id" to 1,
            "type" to "render-chunk",
            "render" to 1,
            "seq" to 0,
            "zeroFramesBefore" to zeroFramesBefore,
            "frames" to frames,
            "pcm" to ArrayBuffer(bytes),
            "loudnessLufs" to 0,
            "truePeakDbtp" to 0,
        )
        // 4 bytes per stereo 16-bit frame.
        assertEquals(2, assertIs<EmulatorWorkerResponse.RenderChunk>(EmulatorWorkerProtocol.decodeResponse(chunk(2, 0, 8))).frames)
        assertEquals(0, assertIs<EmulatorWorkerResponse.RenderChunk>(EmulatorWorkerProtocol.decodeResponse(chunk(0, 5, 0))).frames)
        for ((frames, zeroFramesBefore, bytes) in listOf(Triple(2, 0, 4), Triple(1, 0, 6), Triple(0, 0, 4), Triple(-1, 0, 0), Triple(1, -1, 4))) {
            assertFailsWith<MalformedWorkerMessage>("frames=$frames zeroFramesBefore=$zeroFramesBefore bytes=$bytes") {
                EmulatorWorkerProtocol.decodeResponse(chunk(frames, zeroFramesBefore, bytes))
            }
        }
    }

    @Test
    fun typeAndIdAreReadFromAnything() {
        assertEquals("open-render", EmulatorWorkerProtocol.typeOf(obj("id" to 3, "type" to "open-render")))
        assertEquals(3, EmulatorWorkerProtocol.idOf(obj("id" to 3, "type" to "open-render")))
        assertEquals("unknown", EmulatorWorkerProtocol.typeOf(null))
        assertEquals("unknown", EmulatorWorkerProtocol.typeOf(obj("type" to 4)))
        assertEquals(-1, EmulatorWorkerProtocol.idOf("text"))
        assertEquals(-1, EmulatorWorkerProtocol.idOf(obj("id" to "3")))
        assertEquals(4, EmulatorWorkerProtocol.renderOf(obj("render" to 4, "type" to "render-chunk")))
        assertEquals(null, EmulatorWorkerProtocol.renderOf(obj("render" to 4.5)))
        assertEquals(null, EmulatorWorkerProtocol.renderOf(obj("render" to "4")))
        assertEquals(null, EmulatorWorkerProtocol.renderOf(null))
    }

    /** A plain JS object with [fields], as a page or worker would post. */
    private fun obj(vararg fields: Pair<String, Any?>): Any {
        val message: dynamic = js("({})")
        for ((key, value) in fields) message[key] = value
        return message.unsafeCast<Any>()
    }

    private fun roundTripRequest(request: EmulatorWorkerRequest): EmulatorWorkerRequest =
        EmulatorWorkerProtocol.decodeRequest(post(EmulatorWorkerProtocol.encode(request)))

    private fun roundTripResponse(response: EmulatorWorkerResponse): EmulatorWorkerResponse =
        EmulatorWorkerProtocol.decodeResponse(post(EmulatorWorkerProtocol.encode(response)))

    /** What `postMessage` delivers: a structured clone of the message that moves the transfer list. */
    private fun post(encoded: EncodedWorkerMessage): Any? {
        val options: dynamic = js("({})")
        options.transfer = encoded.transfer
        return structuredClone(encoded.message, options)
    }

    private fun bytesOf(vararg values: Int): ArrayBuffer {
        val array = Uint8Array(values.size)
        values.forEachIndexed { index, value -> array[index] = value.toByte() }
        return array.buffer
    }

    private fun bytes(buffer: ArrayBuffer): List<Int> {
        val array = Uint8Array(buffer)
        return (0 until array.length).map { array[it].toInt() }
    }

    private fun assertDetached(buffer: ArrayBuffer) =
        assertTrue(buffer.byteLength == 0, "expected the buffer to be transferred (detached), not copied")
}

private external fun structuredClone(value: Any?, options: dynamic): Any?
