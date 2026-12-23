package net.sigmabeta.chipbox.player.director.real

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import net.sigmabeta.chipbox.favorites.FavoritesRepository
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.common.SessionType
import net.sigmabeta.chipbox.playlists.PlaylistsRepository
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.Repository
import net.sigmabeta.chipbox.settings.ChipboxSettingsManager
import net.sigmabeta.sage.logging.Hatchet

/** When "shuffle skips jingles/SFX" is on, shuffled setlists drop tracks shorter than this so
 *  short stings don't ambush the listener mid-shuffle. */
private const val MIN_SHUFFLE_TRACK_MS = 10_000L

/** How long reading a list may take before it counts as failed. Large lists on slow servers take a
 *  while, but a server that never answers would leave the player loading forever. */
private const val LIST_READ_TIMEOUT_MS = 60_000L

/** Reads the tracks a [Session] is made of from the library it names. */
internal class SetlistReader(
    private val repository: Repository,
    private val playlistsRepository: PlaylistsRepository,
    private val favoritesRepository: FavoritesRepository,
    private val settingsManager: ChipboxSettingsManager,
    private val hatchet: Hatchet,
) {
    /** The tracks [session] plays, in list order. Empty when there are none, or when they can't be
     *  read in time: a failed read must reach the caller as "nothing to play", not end its coroutine with the
     *  old track already stopped. */
    suspend fun readTrackIds(session: Session): List<Long> = try {
        withTimeoutOrNull(LIST_READ_TIMEOUT_MS) { getSetlistForSession(session) }
            ?: emptyList<Long>().also {
                hatchet.e("Reading the tracks for ${session.type} ${session.contentId} timed out.")
            }
    } catch (e: CancellationException) {
        throw e
    } catch (@Suppress("TooGenericExceptionCaught") t: Throwable) {
        hatchet.e("Couldn't read the tracks for ${session.type} ${session.contentId}: $t")
        emptyList()
    }

    private suspend fun getSetlistForSession(session: Session): List<Long> {
        // Only filter when the user is actually shuffling and has opted in. Non-shuffled playback
        // (and explicit/single-track setlists, which we have no lengths for here) is untouched.
        val skipShort = session.shuffled && settingsManager.getShuffleSkipsShortTracks().first()
        return when (session.type) {
            SessionType.GAME -> getTrackListForGame(session.contentId, skipShort)
            SessionType.ARTIST -> getTrackListForArtist(session.contentId, skipShort)
            SessionType.PLAYLIST -> getTrackListForPlaylist(session.contentId)
            SessionType.ALL_TRACKS -> getTrackListForAllTracks(skipShort)
            SessionType.PLATFORM -> getTrackListForPlatform(session.contentId, skipShort)
            SessionType.SETLIST -> session.explicitSetlist.orEmpty()
            SessionType.SINGLE_TRACK -> listOf(session.contentId)
            SessionType.FAVORITES -> getTrackListForFavorites()
        }
    }

    // Drops sub-[MIN_SHUFFLE_TRACK_MS] tracks when [skipShort], but never to nothing: a library (or
    // game) made entirely of short stings would otherwise yield an empty setlist and stall playback,
    // so we fall back to the unfiltered list in that case.
    private fun List<Track>.toSetlistIds(skipShort: Boolean): List<Long> {
        val kept = if (skipShort) filter { it.trackLengthMs >= MIN_SHUFFLE_TRACK_MS } else this
        return kept.ifEmpty { this }.map { it.id }
    }

    private suspend fun getTrackListForPlatform(contentId: Long, skipShort: Boolean) = repository
        .getTracksForPlatform(Platform.entries[contentId.toInt()])
        .toSetlistIds(skipShort)

    private suspend fun getTrackListForGame(gameId: Long, skipShort: Boolean) = repository
        .getTracksForGame(gameId)
        .toSetlistIds(skipShort)

    // Order (A–Z by game title) is owned by the DAO query, so it matches the artist-detail screen
    // without hydrating each track's Game here — we only need the ids.
    private suspend fun getTrackListForArtist(artistId: Long, skipShort: Boolean) = repository
        .getTracksForArtist(artistId)
        .toSetlistIds(skipShort)

    // A playlist is a stable, id-backed ordered list, resolved straight from the playlists store —
    // played as the user curated it (no shuffle-skip-short filtering, which would need track lengths).
    private suspend fun getTrackListForPlaylist(playlistId: Long): List<Long> =
        playlistsRepository.trackIds(playlistId).first()

    // Favorites resolve straight from the favorites store, newest-first — the same order (and the same
    // id stream) the Favorites screen renders, so a tapped row's position lines up with what plays.
    private suspend fun getTrackListForFavorites(): List<Long> =
        favoritesRepository.favoriteTrackIds().first()

    // All Tracks only needs ids, so it reads the id-only catalog instead of hydrating every track.
    // With skipShort, the length filter runs in the query; an empty filtered read falls back to the
    // unfiltered ids so all-short libraries still play (the "never to nothing" rule).
    private suspend fun getTrackListForAllTracks(skipShort: Boolean): List<Long> {
        val kept = readAllTrackIds(minLengthMs = MIN_SHUFFLE_TRACK_MS.takeIf { skipShort })
        return if (skipShort && kept.isEmpty()) readAllTrackIds(minLengthMs = null) else kept
    }

    // The first settled answer: an empty or failed read is final for this session, rather than waiting
    // for a later emission that may never come (or that starts playback long after the user asked).
    private suspend fun readAllTrackIds(minLengthMs: Long?): List<Long> {
        val settled = repository.getAllTrackIds(minLengthMs).first { it !is Data.Loading }
        check(settled !is Data.Failed) { "All Tracks read failed: ${(settled as Data.Failed).message}" }
        return (settled as? Data.Succeeded)?.data.orEmpty()
    }
}
