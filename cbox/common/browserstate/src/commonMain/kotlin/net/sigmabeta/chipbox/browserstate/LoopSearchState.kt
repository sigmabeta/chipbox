package net.sigmabeta.chipbox.browserstate

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * What loop detector version [detectorVersion] found for one track: [detectedLengthMs], without the fade,
 * or null when it found neither a loop nor an end.
 *
 * [trackId] alone doesn't say which track that was: a server whose library was rebuilt hands out its ids
 * anew. [trackNumber] tells apart the songs of one file, which share a [fileStamp]. The stamp is only the
 * file's size and time, which two files can share, and a file with one song has the same track number as any
 * other of its format, so [titleHash], the `hashCode` of the track's title, must match too.
 */
@Serializable
data class LoopSearchEntry(
    @SerialName("i") val trackId: Long,
    @SerialName("n") val trackNumber: Int,
    @SerialName("t") val titleHash: Int,
    @SerialName("s") val fileStamp: String,
    @SerialName("v") val detectorVersion: Int,
    @SerialName("l") val detectedLengthMs: Long? = null,
) {
    /** A blank stamp would match any track whose file has none, so an entry must have one. */
    val isValid: Boolean
        get() = fileStamp.isNotBlank() && detectorVersion > 0 && (detectedLengthMs == null || detectedLengthMs > 0L)
}

/** Payload for the browser-local loop search results: one entry per track id, newest last. */
@Serializable
data class LoopSearchState(
    val entries: List<LoopSearchEntry> = emptyList(),
) {
    fun normalized(): LoopSearchState = LoopSearchState(
        entries.asReversed()
            .filter { it.isValid }
            .distinctBy { it.trackId }
            .take(MAX_ENTRIES)
            .asReversed(),
    )

    /** This with [entry] as the newest, in place of any other for its track id. */
    fun withEntry(entry: LoopSearchEntry): LoopSearchState = LoopSearchState(entries + entry).normalized()

    companion object {
        const val MAX_ENTRIES = 4_000
    }
}
