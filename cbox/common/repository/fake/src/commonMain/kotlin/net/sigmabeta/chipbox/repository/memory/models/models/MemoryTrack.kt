package net.sigmabeta.chipbox.repository.memory.models

import net.sigmabeta.chipbox.models.TrackLengthSource

data class MemoryTrack(
    val id: Long,
    val path: String,
    val title: String,
    var trackLengthMs: Long,
    val trackNumber: Int,
    val fadeLengthMs: Long,
    var game: MemoryGame?,
    val artists: List<MemoryArtist>,
    var lengthSource: TrackLengthSource,
    var loopDetectorVersion: Int,
    val fileStamp: String,
)
