package net.sigmabeta.chipbox.browserstate

import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.DEFAULT_LENGTH_MS
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.models.TrackLengthSource

/**
 * The saved loop searches, ready to be applied to what a server sent. Each [applyTo] also covers the
 * tracks nested in its argument, and returns the argument itself when no saved result changes it.
 */
class LoopSearchResults internal constructor(state: LoopSearchState) {
    private val byTrackId = state.normalized().entries.associateBy { it.trackId }

    fun applyTo(track: Track): Track {
        val game = track.game?.let(::applyTo)
        val artists = track.artists?.mapSharing(::applyTo)
        val nested = if (game === track.game && artists === track.artists) {
            track
        } else {
            track.copy(game = game, artists = artists)
        }
        val entry = byTrackId[track.id]?.takeIf { it.appliesTo(track) } ?: return nested
        return nested.searched(entry)
    }

    fun applyTo(game: Game): Game {
        val tracks = game.tracks?.mapSharing(::applyTo)
        val artists = game.artists?.mapSharing(::applyTo)
        if (tracks === game.tracks && artists === game.artists) return game
        return game.copy(tracks = tracks, artists = artists)
    }

    fun applyTo(artist: Artist): Artist {
        val tracks = artist.tracks?.mapSharing(::applyTo)
        val games = artist.games?.mapSharing(::applyTo)
        if (tracks === artist.tracks && games === artist.games) return artist
        return artist.copy(tracks = tracks, games = games)
    }

    /** [ids] without the tracks whose saved length is under [minLengthMs]. */
    internal fun withoutShorter(ids: List<Long>, minLengthMs: Long): List<Long> = ids.filter { id ->
        val detectedMs = byTrackId[id]?.detectedLengthMs
        detectedMs == null || detectedMs >= minLengthMs
    }

    /**
     * Whether this result is about [track] as the server has it now, may replace its length, and is no
     * older than the server's own search.
     */
    private fun LoopSearchEntry.appliesTo(track: Track): Boolean =
        trackNumber == track.trackNumber &&
            titleHash == track.title.hashCode() &&
            fileStamp == track.fileStamp &&
            track.hasMadeUpLength &&
            detectorVersion >= track.loopDetectorVersion

    /** The fields a library database has after `Repository.saveLoopSearch` with the same answer. */
    private fun Track.searched(entry: LoopSearchEntry): Track {
        val detectedMs = entry.detectedLengthMs
        val isWithdrawn = detectedMs == null && lengthSource == TrackLengthSource.DETECTED
        return copy(
            trackLengthMs = detectedMs ?: if (isWithdrawn) DEFAULT_LENGTH_MS else trackLengthMs,
            lengthSource = if (detectedMs != null) TrackLengthSource.DETECTED else TrackLengthSource.DEFAULT,
            loopDetectorVersion = entry.detectorVersion,
        )
    }
}

/** This list with [transform] applied, or this very list when that changed no item. */
internal inline fun <T : Any> List<T>.mapSharing(transform: (T) -> T): List<T> {
    var isChanged = false
    val mapped = map { item -> transform(item).also { if (it !== item) isChanged = true } }
    return if (isChanged) mapped else this
}
