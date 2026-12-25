package net.sigmabeta.chipbox.repository

import kotlinx.serialization.Serializable
import net.sigmabeta.chipbox.models.ChainFile
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.TrackLengthSource

@Serializable
data class RawTrack(
    val path: String,
    val source: String,
    val title: String,
    val artist: String,
    val game: String,
    val length: Long,
    val trackNumber: Int,
    val fadeLengthMs: Long,
    val chainFiles: List<ChainFile> = emptyList(),
    val extension: String = "",
    val platform: Platform = Platform.OTHER,
    // Optional descriptive metadata, null when the file carried none. Track-level fields describe
    // this specific subtune/rip; the game-level fields ([copyright]/[releaseDate]/[genre]/[gameTitleJp])
    // describe the release and are aggregated up into the owning [RawGame] by the scanner.
    val comment: String? = null,
    val dumper: String? = null,
    val dumpDate: String? = null,
    val titleJp: String? = null,
    val artistJp: String? = null,
    val copyright: String? = null,
    val releaseDate: String? = null,
    val genre: String? = null,
    val gameTitleJp: String? = null,
    // Versions of the scanner + reader logic that produced this track, stamped by the scanner at
    // persist time. Stored on the row so a later scan can tell whether the metadata was produced by
    // the current code and must be re-read even when the source file is unchanged. The [RawTrack]
    // itself defaults to 0 (unknown/not-yet-stamped) — readers don't know the scanner version.
    val scannerVersion: Int = 0,
    val readerVersion: Int = 0,
    // Where [length] came from, and the loop detector version that searched the track (0 = never; a
    // scan doesn't search, so it always leaves this 0).
    val lengthSource: TrackLengthSource = TrackLengthSource.UNKNOWN,
    val loopDetectorVersion: Int = 0,
    // Size and modified time of this track's own file and its [chainFiles], stamped by the scanner.
    // Unlike the folder signature it doesn't change when another file in the folder does. Empty
    // means "not recorded", which never counts as unchanged.
    val fileStamp: String = "",
)
