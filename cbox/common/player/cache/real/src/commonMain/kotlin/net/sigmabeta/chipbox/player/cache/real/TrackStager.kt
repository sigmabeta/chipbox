package net.sigmabeta.chipbox.player.cache.real

import net.sigmabeta.chipbox.contentsource.ContentSource
import net.sigmabeta.chipbox.contentsource.ContentSourceRegistry
import net.sigmabeta.chipbox.models.ChainFile
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.utils.RSN_EXTENSION
import net.sigmabeta.chipbox.utils.RSN_MEMBER_EXTENSION
import net.sigmabeta.chipbox.utils.RarEntry
import net.sigmabeta.chipbox.utils.rsnSpcMembers
import net.sigmabeta.sage.logging.Hatchet
import okio.FileSystem
import okio.Path

/**
 * Writes a track's source bytes plus any chain files (e.g. PSF/2SF `_lib` siblings) into
 * [stagingTrackDir] and returns the path to the main file. Native emulators only accept a
 * filesystem path, so every factory in this module stages before opening an emulator.
 *
 * The directory is wiped before staging and is owned by the caller for cleanup — typically
 * the [EmulatorPcmSource] that holds the emulator deletes it on close.
 */
internal suspend fun stageTrack(
    track: Track,
    ext: String,
    mainBytes: ByteArray,
    stagingTrackDir: Path,
    fileSystem: FileSystem,
    contentSourceRegistry: ContentSourceRegistry,
    hatchet: Hatchet,
): Path {
    requireStageableExtension(track, ext)
    fileSystem.deleteRecursively(stagingTrackDir, mustExist = false)
    fileSystem.createDirectories(stagingTrackDir)

    // RSN archives carry no playable bytes of their own — unpack the SPC member at this track's
    // subsong index and stage it as a plain `.spc` so the SPC emulator can load it directly. The
    // member order matches the scanner's RsnReader, so the index lines up with the scanned track.
    if (ext == RSN_EXTENSION) {
        val member = rsnMember(track, mainBytes)
        val mainFile = stagingTrackDir / "main.$RSN_MEMBER_EXTENSION"
        fileSystem.write(mainFile) { write(member.bytes) }
        hatchet.v(
            "Staged RSN member '${member.name}' (${member.bytes.size} bytes) for track ${track.id}."
        )
        return mainFile
    }

    val mainFile = stagingTrackDir / "main.$ext"
    fileSystem.write(mainFile) { write(mainBytes) }

    if (track.chainFiles.isNotEmpty()) {
        val source = chainFileSource(track, contentSourceRegistry)
        for (chain in track.chainFiles) {
            val chainBytes = source.openBytes(chain.uri) ?: chainFileUnreadable(track, chain)
            fileSystem.write(stagingTrackDir / chain.filename) { write(chainBytes) }
            hatchet.v("Staged chain file ${chain.filename} (${chainBytes.size} bytes).")
        }
    }

    hatchet.v(
        "Staged track ${track.id} to $mainFile (+${track.chainFiles.size} chain file(s))."
    )
    return mainFile
}

/**
 * One file of a track staged in memory: its [name] in the staging directory and its [bytes].
 * [exclusive] is true when nothing but this file holds [bytes] (the stager fetched or unpacked
 * them itself), so a launcher may take the array over, for example by transferring it to a
 * worker, instead of copying it. The caller's main-file bytes are never exclusive.
 */
class StagedTrackFile(val name: String, val bytes: ByteArray, val exclusive: Boolean)

/**
 * A track staged in memory: the files [stageTrack] would write, by name, with [mainFile] the one
 * the emulator loads. Names are unique; a later file replaces an earlier one of the same name, as
 * a second write to the same path would.
 */
class StagedTrack(val mainFile: String, val files: List<StagedTrackFile>)

/**
 * [stageTrack] without a file system: the same checks, the same RSN unpacking, the same chain
 * files under the same names and the same errors, returned as bytes for a launcher that hands
 * them on itself (the web app's emulator worker). [fetchChain] reads one chain file from its
 * content source; the default reads it as [stageTrack] does.
 */
internal suspend fun stageTrackInMemory(
    track: Track,
    ext: String,
    mainBytes: ByteArray,
    contentSourceRegistry: ContentSourceRegistry,
    hatchet: Hatchet,
    fetchChain: suspend (ContentSource, ChainFile) -> ByteArray? = { source, chain -> source.openBytes(chain.uri) },
): StagedTrack {
    requireStageableExtension(track, ext)

    if (ext == RSN_EXTENSION) {
        val member = rsnMember(track, mainBytes)
        hatchet.v(
            "Staged RSN member '${member.name}' (${member.bytes.size} bytes) for track ${track.id}."
        )
        val mainFile = "main.$RSN_MEMBER_EXTENSION"
        return StagedTrack(mainFile, listOf(StagedTrackFile(mainFile, member.bytes, exclusive = true)))
    }

    val mainFile = "main.$ext"
    val files = LinkedHashMap<String, StagedTrackFile>()
    files[mainFile] = StagedTrackFile(mainFile, mainBytes, exclusive = false)

    if (track.chainFiles.isNotEmpty()) {
        val source = chainFileSource(track, contentSourceRegistry)
        for (chain in track.chainFiles) {
            val chainBytes = fetchChain(source, chain) ?: chainFileUnreadable(track, chain)
            files.remove(chain.filename)
            files[chain.filename] = StagedTrackFile(chain.filename, chainBytes, exclusive = true)
            hatchet.v("Staged chain file ${chain.filename} (${chainBytes.size} bytes).")
        }
    }

    hatchet.v(
        "Staged track ${track.id} in memory as $mainFile (+${track.chainFiles.size} chain file(s))."
    )
    return StagedTrack(mainFile, files.values.toList())
}

// Guard against the extension carrying path separators or being empty — the staged filename
// is "main.<ext>" and unsanitised values would smuggle directories into the cache layout.
private fun requireStageableExtension(track: Track, ext: String) {
    require(ext.isNotEmpty() && !ext.contains('/') && !ext.contains('\\')) {
        "Refusing to stage track ${track.id}: invalid extension '$ext'."
    }
}

// RSN archives carry no playable bytes of their own: the SPC member at this track's subsong index
// is what gets staged. The member order matches the scanner's RsnReader.
private fun rsnMember(track: Track, mainBytes: ByteArray): RarEntry {
    val members = rsnSpcMembers(mainBytes)
        ?: error("Could not unpack RSN '${track.path}' for track ${track.id}.")
    return members.getOrNull(track.trackNumber)
        ?: error(
            "RSN '${track.path}' has no SPC at index ${track.trackNumber} " +
                "(${members.size} member(s)) for track ${track.id}."
        )
}

private fun chainFileSource(track: Track, contentSourceRegistry: ContentSourceRegistry): ContentSource =
    contentSourceRegistry.get(track.source)
        ?: error(
            "No content source '${track.source}' — cannot stage ${track.chainFiles.size}" +
                " chain file(s) for track ${track.id}."
        )

private fun chainFileUnreadable(track: Track, chain: ChainFile): Nothing =
    error("Failed to read chain file '${chain.filename}' for track ${track.id}.")
