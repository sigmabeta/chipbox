package net.sigmabeta.chipbox.player.persistence.real

import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.persistence.SessionSnapshot

/**
 * Build the [Session] the director should resume from. The saved track id becomes
 * `startingTrackId` — the director's highest-priority starting hint — so the right track resumes
 * even for a shuffled session whose order is re-rolled on restore. The place in the saved order comes
 * along as `startingPosition`, for the director to tell two copies of the track apart.
 */
internal fun SessionSnapshot.toSession(): Session {
    // The saved play order (when present) is carried as the explicit setlist; the director replays
    // it literally on restore. Falls back to the legacy explicitSetlist for old snapshots.
    val setlist = resolvedSetlist ?: explicitSetlist
    return Session(
        type = type,
        contentId = contentId,
        explicitSetlist = setlist,
        sourceName = sourceName,
        startingTrackId = currentTrackId,
        startingPosition = setlist?.let(::currentPositionIn),
        shuffled = shuffled,
        repeatMode = repeatMode,
        modified = modified,
    )
}

/** Where the saved track is in [setlist]: at its saved place, or else wherever it is first. */
private fun SessionSnapshot.currentPositionIn(setlist: List<Long>): Int? =
    currentPosition?.takeIf { currentTrackId != null && setlist.getOrNull(it) == currentTrackId }
        ?: setlist.indexOf(currentTrackId).takeIf { it >= 0 }

/**
 * Capture the current session + active track + position + live play order as a persistable
 * [SessionSnapshot]. [setlist] is the director's resolved order at save time, with the track at
 * [setlistPosition]; an empty list is stored as null (nothing to replay).
 */
internal fun snapshotOf(
    session: Session,
    trackId: Long?,
    positionMs: Long,
    setlist: List<Long>,
    setlistPosition: Int?,
): SessionSnapshot =
    SessionSnapshot(
        type = session.type,
        contentId = session.contentId,
        explicitSetlist = session.explicitSetlist,
        sourceName = session.sourceName,
        currentTrackId = trackId,
        shuffled = session.shuffled,
        repeatMode = session.repeatMode,
        positionMs = positionMs,
        resolvedSetlist = setlist.takeIf { it.isNotEmpty() },
        modified = session.modified,
        currentPosition = setlistPosition,
    )
