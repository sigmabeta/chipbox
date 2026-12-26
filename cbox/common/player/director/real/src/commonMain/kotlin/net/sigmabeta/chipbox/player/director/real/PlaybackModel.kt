package net.sigmabeta.chipbox.player.director.real

import net.sigmabeta.chipbox.player.common.PlaybackError
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SetlistEntry
import net.sigmabeta.chipbox.player.director.real.RealDirector.Effect
import net.sigmabeta.chipbox.player.director.real.RealDirector.Model
import net.sigmabeta.chipbox.player.director.real.RealDirector.StartStage

// What can be asked of a [Model], and the changes to it that requests and events share.

/** A [Model.lastRenderProgressMs] below any the generator reports. */
internal const val NOT_OPENED = -1L

/** Whether the generator has reported something of the current track, so that it has its file open. */
internal fun Model.isOpened(): Boolean = lastRenderProgressMs != NOT_OPENED

internal fun Model.with(vararg effects: Effect): Pair<Model, List<Effect>> = this to effects.asList()

internal fun PlayerState.hasActiveAudio(): Boolean = when (this) {
    PlayerState.PLAYING, PlayerState.BUFFERING, PlayerState.PAUSED, PlayerState.ENDING -> true
    PlayerState.IDLE, PlayerState.STOPPED, PlayerState.ERROR -> false
}

/** States where the generator is expected to be feeding audio, so a gap in its output is a
 *  fault worth a stall guard. PAUSED/STOPPED/ENDING/ERROR/IDLE expect silence, so the guard
 *  stays off there. */
internal fun PlayerState.expectsAudioFlow(): Boolean =
    this == PlayerState.PLAYING || this == PlayerState.BUFFERING

/** Whether the current track is to load, and stay, paused: the user paused it, or it was restored
 *  and hasn't been played yet. */
internal fun Model.isHeld(): Boolean =
    playback.state == PlayerState.PAUSED || (pendingResumeMs != null && !resumeWhenLoaded)

/** Whether the session ended with an offset to go on from: the track failed before it could be played from
 *  there, or the browser blocked audio at that point. */
internal fun Model.failedBeforeOffset(): Boolean = hasEndedInError() && pendingResumeMs != null

/** The first fatal error ends the session, and nothing is on its way since. The generator and the
 *  director both read each track, so one network failure can be reported twice; the second must
 *  not add an error, nor move on to a track the user didn't ask for. */
internal fun Model.hasEndedInError(): Boolean =
    playback.state == PlayerState.ERROR && startStage == StartStage.NONE

/** Whether the session is over, by a stop, its end or an error, and nothing is on its way since. */
internal fun Model.hasEnded(): Boolean =
    hasEndedInError() || (playback.state == PlayerState.STOPPED && startStage == StartStage.NONE)

/** Whether the generator no longer has the track being heard: it is rendering a later one ahead,
 *  or has finished the last. Seeking takes loading the track again. */
internal fun Model.isGeneratorPastAudible(): Boolean = playback.state.hasActiveAudio() &&
    startStage == StartStage.NONE &&
    (renderFinished || audibleSlotId != currentSlotId(this))

internal fun Model.inState(state: PlayerState): Model = copy(playback = playback.copy(state = state))

/** This model with its pending offset, if any, used up by a seek to [positionMs]. */
internal fun Model.soughtTo(positionMs: Long): Model =
    copy(
        pendingResumeMs = null,
        resumeWhenLoaded = false,
        unheardFromMs = positionMs,
        isSpeakerDry = false,
        isSpeakerStarting = false,
    )

/**
 * This model with playback directed at [position] in its setlist: that track is both what the
 * generator renders and what is heard next, so the audible slot moves with it immediately (no
 * waiting on a speaker track-change), and it is yet to load: until it has, what the speaker reports is
 * about the track being left, as a restore offset or a finished render was.
 */
internal fun Model.cutTo(position: Int): Model = copy(
    session = session?.copy(currentPosition = position),
    audibleSlotId = setlistSlotIds?.getOrNull(position),
    startStage = StartStage.LOADING,
    pendingResumeMs = null,
    isOffsetFromBlock = false,
    resumeWhenLoaded = false,
    restored = false,
    sourceLoaded = false,
    lastRenderProgressMs = NOT_OPENED,
    isClosingPrevious = false,
    renderFinished = false,
    shownTrackId = null,
    isSpeakerDry = false,
    isSpeakerStarting = false,
    unheardFromMs = 0L.takeIf { playback.state.hasActiveAudio() },
)

/** This model with the generator going on to [position], or starting it over, while the end of the track
 *  before is still heard. */
internal fun Model.renderingNext(position: Int?): Model = copy(
    session = session?.copy(currentPosition = position),
    sourceLoaded = false,
    lastRenderProgressMs = NOT_OPENED,
    isClosingPrevious = true,
)

/** Where the track being heard, or the one that will be next, is in the setlist; see
 *  [Model.audibleSlotId]. */
internal fun Model.audiblePosition(): Int? =
    setlistSlotIds?.indexOf(audibleSlotId)?.takeIf { it >= 0 } ?: session?.currentPosition

/** This model with the queue back on the track being heard, given up on whatever was rendered ahead of
 *  it: for a stop, or a failure that isn't about the track ahead. */
internal fun Model.backToAudible(): Model = copy(session = session?.copy(currentPosition = audiblePosition()))

/** This model ended by a fatal [error]. Nothing is on its way or paused any more. A restored session
 *  nothing was heard of keeps its place, also when the seek to it was already made. */
internal fun Model.failed(error: PlaybackError): Model = copy(
    playback = playback.copy(state = PlayerState.ERROR, error = error),
    pendingResumeMs = pendingResumeMs ?: unheardFromMs.takeIf { restored },
    startStage = StartStage.NONE,
    pausedForFocus = false,
)

// Zips the parallel setlist/slot-id lists into the public [SetlistEntry] view, marking the
// audible slot active. Empty whenever there is no live setlist.
internal fun Model.setlistEntries(): List<SetlistEntry> =
    setlist.orEmpty().zip(setlistSlotIds.orEmpty()) { trackId, slotId ->
        SetlistEntry(slotId = slotId, trackId = trackId, active = slotId == audibleSlotId)
    }

// The audible slot after the speaker crosses into [reportedTrackId]. If the slot we already
// consider audible plays that track and it is still the one the generator is on (start/skip just set
// it and the speaker is confirming, or repeat-one started it over), or its own start is what is to be
// heard next (a seek back to it), keep it; otherwise advance to the
// next slot in play order whose track matches — searching forward with wrap so repeat-all wraps (and
// duplicate track ids) resolve to the right copy.
internal fun Model.nextAudibleSlot(reportedTrackId: Long): Long? {
    val ids = setlist.orEmpty()
    val slots = setlistSlotIds.orEmpty()
    val currentIndex = slots.indexOf(audibleSlotId)
    val isStillAudible = unheardFromMs == 0L || audibleSlotId == currentSlotId(this)
    val firstStep = if (currentIndex >= 0 && isStillAudible) 0 else 1
    val index = (firstStep..ids.size)
        .map { (currentIndex + it).mod(ids.size) }
        .firstOrNull { ids[it] == reportedTrackId }
    return index?.let(slots::getOrNull) ?: audibleSlotId
}

/** Whether "skip forward" has somewhere to go from the track being heard: another track ahead,
 *  or a wrap to the top when repeat-all is on. The UI's enabled state; the skip itself applies
 *  the same gate. */
internal fun Model.skipForwardAllowed(): Boolean = nextAudiblePosition() != null

/** Where the setlist goes after [position]: the next slot, or 0 when it is the last and repeat-all
 *  wraps; null when there is no next track or no live setlist. */
internal fun Model.positionAfter(position: Int?): Int? {
    val tracks = setlist ?: return null
    val current = session
    val next = (position ?: -1) + 1
    return when {
        current == null -> null
        next < tracks.size -> next
        wrapsAtEnd(current, tracks) -> 0
        else -> null
    }
}

/** Where the setlist goes after the generator's track ([Session.currentPosition]): the generator
 *  may be rendering ahead of what is heard. Null when that is the end of it. */
internal fun Model.nextGeneratorPosition(): Int? = positionAfter(session?.currentPosition)

/** Where "next" goes from the track being heard ([audiblePosition]), which is the slot after it, or
 *  the top when repeat-all wraps; null when that is the end of it. */
internal fun Model.nextAudiblePosition(): Int? = positionAfter(audiblePosition())

internal fun isLast(session: Session, setlist: List<Long>): Boolean {
    val nextTrackPosition = (session.currentPosition ?: -1) + 1
    return nextTrackPosition >= setlist.size
}

/** True when the end of the setlist loops back to the start rather than stopping — i.e.
 *  repeat-all over a non-empty setlist. (Repeat-one restarts the current track in place and
 *  never reaches the end, so it doesn't "wrap" in this sense.) */
internal fun wrapsAtEnd(session: Session, setlist: List<Long>): Boolean =
    session.repeatMode == RepeatMode.ALL && setlist.isNotEmpty()

/** Slot the generator is on, from the live setlist position; see [Model.audibleSlotId] for the
 *  one being heard. */
internal fun currentSlotId(m: Model): Long? =
    m.session?.currentPosition?.let { m.setlistSlotIds?.getOrNull(it) }

/** Track id the director currently considers active, from the live setlist position.
 *  Null until a session + setlist are established. */
internal fun currentTrackId(m: Model): Long? {
    val position = m.session?.currentPosition ?: return null
    return m.setlist?.getOrNull(position)
}

/** The track being heard, or the one that will be next; see [Model.audibleSlotId]. */
internal fun audibleTrackId(m: Model): Long? {
    val position = m.audiblePosition() ?: return null
    return m.setlist?.getOrNull(position)
}
