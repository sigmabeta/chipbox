package net.sigmabeta.chipbox.player.director.real

import net.sigmabeta.chipbox.models.Track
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

/** The length that the track being heard is shown with, or null when it isn't shown yet. */
internal fun Model.shownLengthMs(): Long? = shownTrack?.takeIf { it.id == audibleTrackId(this) }?.trackLengthMs

/** This model with its pending offset, if any, used up by a seek to [positionMs]. What is known of the offset
 *  stays: the track can still have to be loaded again for it, until it is heard. */
internal fun Model.soughtTo(positionMs: Long): Model =
    copy(
        pendingResumeMs = null,
        resumeWhenLoaded = false,
        unheardFromMs = positionMs,
        slotsAhead = emptyList(),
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
    slotsAhead = emptyList(),
    startStage = StartStage.LOADING,
    pendingResumeMs = null,
    isOffsetFromBlock = false,
    offsetLengthMs = null,
    resumeWhenLoaded = false,
    restored = false,
    sourceLoaded = false,
    lastRenderProgressMs = NOT_OPENED,
    isClosingPrevious = false,
    renderFinished = false,
    shownTrackId = null,
    heardLengthMs = null,
    isPastAudible = false,
    isSpeakerDry = false,
    isSpeakerStarting = false,
    unheardFromMs = 0L.takeIf { playback.state.hasActiveAudio() },
)

/** This model with the generator going on to [position], or starting it over, while the end of the track
 *  before is still heard. */
internal fun Model.renderingNext(position: Int?): Model = copy(
    session = session?.copy(currentPosition = position),
    slotsAhead = slotsAhead + listOfNotNull(position?.let { setlistSlotIds?.getOrNull(it) }),
    sourceLoaded = false,
    lastRenderProgressMs = NOT_OPENED,
    isClosingPrevious = true,
)

/** Where the track being heard, or the one that will be next, is in the setlist; see
 *  [Model.audibleSlotId]. */
internal fun Model.audiblePosition(): Int? =
    setlistSlotIds?.indexOf(audibleSlotId)?.takeIf { it >= 0 } ?: session?.currentPosition

/** This model with the queue back on the track being heard, given up on whatever was rendered ahead of
 *  it: for a stop, a failure that isn't about the track ahead, or a queue that goes on differently now. */
internal fun Model.backToAudible(): Model =
    copy(session = session?.copy(currentPosition = audiblePosition()), slotsAhead = emptyList())

/** This model ended by a fatal [error]. Nothing is on its way or paused any more. A restored session
 *  nothing was heard of keeps its place, also when the seek to it was already made. */
internal fun Model.failed(error: PlaybackError): Model = copy(
    playback = playback.copy(state = PlayerState.ERROR, error = error),
    pendingResumeMs = pendingResumeMs ?: unheardFromMs.takeIf { restored },
    startStage = StartStage.NONE,
    slotsAhead = emptyList(),
    pausedForFocus = false,
)

// Zips the parallel setlist/slot-id lists into the public [SetlistEntry] view, marking the
// audible slot active. Empty whenever there is no live setlist.
internal fun Model.setlistEntries(): List<SetlistEntry> =
    setlist.orEmpty().zip(setlistSlotIds.orEmpty()) { trackId, slotId ->
        SetlistEntry(slotId = slotId, trackId = trackId, active = slotId == audibleSlotId)
    }

/**
 * This model after the speaker crossed into [reportedTrackId]: the first of [Model.slotsAhead] with that
 * track is being heard. One before it had nothing in it to play.
 *
 * The report can also be about the slot that is audible already: a start or skip set it and the speaker
 * confirms it, or a seek went back to its start. Then nothing changes.
 */
internal fun Model.crossedInto(reportedTrackId: Long): Model {
    val isStartOfAudible = unheardFromMs == 0L && reportedTrackId == audibleTrackId(this)
    val index = tracksAhead().indexOf(reportedTrackId)
    if (isStartOfAudible || index < 0) return this
    return copy(
        audibleSlotId = slotsAhead[index],
        slotsAhead = slotsAhead.drop(index + 1),
        // Also when the same track repeats: the next play may have another length.
        heardLengthMs = null,
        // An offset that was sought was in the slot being left; the next one starts at its beginning.
        unheardFromMs = unheardFromMs?.let { 0L },
    )
}

/**
 * Whether the speaker, now that it has crossed into [reportedTrackId], did so just before what was rendered
 * ahead was dropped. The end of the track before is still in the output then, so the queue goes on only once
 * the speaker has run dry, which it reports as after any other track: at most one buffer is heard too much.
 *
 * The same track can also be reported when it is first heard, or a seek went back to its start.
 */
internal fun Model.isDroppedAhead(reportedTrackId: Long): Boolean {
    if (!renderFinished || slotsAhead.isNotEmpty()) return false
    val isFirstHeard = unheardFromMs == 0L || restored || reportedTrackId != shownTrackId
    return reportedTrackId != audibleTrackId(this) || !isFirstHeard
}

/** Whether what the speaker plays of [trackId] is the track being heard, and not a rest of one that was left. */
internal fun Model.isHearing(trackId: Long?): Boolean = trackId != null && trackId == audibleTrackId(this) &&
    playback.state.hasActiveAudio() && startStage == StartStage.NONE &&
    unheardFromMs == null && !restored && !isPastAudible

/** [track] with the length it was heard to have in this play, which the library may not know yet, or no longer
 *  agree with. */
internal fun Model.asHeard(track: Track): Track {
    val lengthMs = heardLengthMs.takeIf { track.id == audibleTrackId(this) } ?: return track
    return if (lengthMs == track.trackLengthMs) track else track.copy(trackLengthMs = lengthMs)
}

/** The track of each of [Model.slotsAhead]. */
internal fun Model.tracksAhead(): List<Long?> =
    slotsAhead.map { slotId -> setlistSlotIds?.indexOf(slotId)?.let { setlist?.getOrNull(it) } }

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

/** Where playback goes by itself when the track at [position] ends: like [positionAfter], but repeat-one
 *  stays. */
internal fun Model.positionFollowing(position: Int?): Int? =
    if (position != null && session?.repeatMode == RepeatMode.ONE) position else positionAfter(position)

/**
 * This model, whose queue or repeat mode has just changed, with the generator's place in it, if the tracks
 * that now follow the one being heard are those rendered ahead already, [tracksAhead]. They may be in other
 * slots now. Null when others follow.
 */
internal fun Model.realigned(tracksAhead: List<Long?>): Model? {
    val positions = generateSequence(audiblePosition()) { positionFollowing(it) }.take(tracksAhead.size + 1).toList()
    val following = positions.drop(1)
    if (following.map { setlist?.getOrNull(it) } != tracksAhead) return null
    return copy(
        session = session?.copy(currentPosition = positions.lastOrNull()),
        slotsAhead = following.mapNotNull { setlistSlotIds?.getOrNull(it) },
    )
}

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
