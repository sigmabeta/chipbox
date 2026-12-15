package net.sigmabeta.chipbox.abrender

import java.io.File
import net.sigmabeta.chipbox.models.ChainFile
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.emulators.Emulator
import net.sigmabeta.chipbox.readers.PsfReader
import net.sigmabeta.chipbox.readers.PsfTagInfo
import net.sigmabeta.sage.logging.Hatchet

private const val MILLIS_PER_SECOND = 1000L
private const val TRACK_NUMBER = 0
private const val MAX_LIB_DEPTH = 8

/**
 * Thin counting decorator around a real production backend. It forwards every call to [delegate]
 * and only records native track-load / teardown calls, so the production-cache harnesses
 * (`host-bench cache` on the host, `DeviceCacheBenchmark` on a device, and the cache factory unit
 * test) measure the real path rather than a fake emulator.
 *
 * One home on purpose: the counting surface is identical everywhere, and a divergent copy is how
 * a harness starts measuring something the app never runs.
 */
class CountingEmulator(private val delegate: Emulator) : Emulator() {
    var loads: Int = 0
        private set

    var teardowns: Int = 0
        private set

    fun reset() {
        loads = 0
        teardowns = 0
    }

    override fun loadNativeLib() = delegate.loadNativeLib()

    override suspend fun ensureNativeLibReady() = delegate.ensureNativeLibReady()

    override fun loadTrackInternal(path: String) {
        loads += 1
        delegate.loadTrackInternal(path)
    }

    override fun generateBufferInternal(buffer: ShortArray, framesPerBuffer: Int): Int =
        delegate.generateBufferInternal(buffer, framesPerBuffer)

    override fun teardownInternal() {
        teardowns += 1
        delegate.teardownInternal()
    }

    override fun getLastError(): String? = delegate.getLastError()

    override fun getDiagnostics(): String? = delegate.getDiagnostics()

    override fun getSampleRateInternal(): Int = delegate.getSampleRateInternal()

    // Delegated so cache entries carry the real backend's version, not the base default.
    override val renderVersion: Int get() = delegate.renderVersion

    override val supportedFileExtensions: List<String> = delegate.supportedFileExtensions

    override fun setTrackNumber(number: Int) = delegate.setTrackNumber(number)
}

/**
 * Builds the production [Track] for a corpus file and returns it with the bytes to hand to a
 * `PcmTrackSource.Factory`. PSF-family `_lib` references (including a library's own nested
 * references) are resolved into staging chain files exactly as the scanner does, and [seconds]
 * becomes the render budget so cold and warm passes are bounded and comparable across tracks.
 */
fun productionTrack(
    id: Long,
    selected: SelectedTrack,
    seconds: Int,
    hatchet: Hatchet,
): Pair<Track, ByteArray> {
    val file = File(selected.path)
    val bytes = file.readBytes()
    val folder = requireNotNull(file.absoluteFile.parentFile) {
        "Track file '${file.path}' has no parent directory."
    }
    val reader = PsfReader(hatchet)
    val chainFiles = mutableListOf<ChainFile>()
    resolveChainFiles(
        folder = folder,
        tagInfo = reader.readTagInfo(bytes),
        reader = reader,
        visited = mutableSetOf(file.name.lowercase()),
        depth = 0,
        chainOut = chainFiles,
    )
    val track = Track(
        id = id,
        path = file.absolutePath,
        source = "file",
        title = selected.title,
        trackLengthMs = seconds * MILLIS_PER_SECOND,
        trackNumber = TRACK_NUMBER,
        fadeLengthMs = 0L,
        game = null,
        artists = null,
        chainFiles = chainFiles,
        extension = selected.extension,
        platform = Platform.NDS,
    )
    return track to bytes
}

/**
 * Recursively resolves PSF-family `_lib` / `_libN` references, matching the scanner's chain walk.
 * Libraries can reference further libraries (USF's per-game delta libs do), and the native loader
 * opens each level relative to the staged directory, so every transitive library must be staged or
 * the track fails to load. Guards against cycles and runaway depth like the scanner.
 */
@Suppress("LongParameterList")
private fun resolveChainFiles(
    folder: File,
    tagInfo: PsfTagInfo?,
    reader: PsfReader,
    visited: MutableSet<String>,
    depth: Int,
    chainOut: MutableList<ChainFile>,
) {
    if (tagInfo == null) return
    for (reference in tagInfo.libReferences) {
        val refLower = reference.lowercase()
        val libFile = if (refLower in visited || depth >= MAX_LIB_DEPTH) {
            null
        } else {
            File(folder, reference).takeIf { it.isFile }
        } ?: continue
        val libTagInfo = runCatching {
            reader.readTagInfo(libFile.readBytes())
        }.getOrNull()
        if (chainOut.none { it.filename.equals(libFile.name, ignoreCase = true) }) {
            chainOut += ChainFile(filename = libFile.name, uri = libFile.absolutePath)
        }
        if (libTagInfo != null) {
            visited.add(refLower)
            resolveChainFiles(folder, libTagInfo, reader, visited, depth + 1, chainOut)
            visited.remove(refLower)
        }
    }
}
