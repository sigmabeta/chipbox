package net.sigmabeta.chipbox.player.director.real

import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.PlaybackError
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.RepeatMode
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.real.RealDirector.Effect
import net.sigmabeta.chipbox.player.director.real.RealDirector.Model
import net.sigmabeta.chipbox.player.director.real.RealDirector.StartStage
import net.sigmabeta.chipbox.player.generator.GeneratorEvent
import net.sigmabeta.chipbox.player.speaker.SpeakerErrorCause
import net.sigmabeta.chipbox.player.speaker.SpeakerEvent
import net.sigmabeta.sage.logging.Hatchet

/** Consecutive generator errors (with no successful audio in between) before the director
 *  gives up and stops the session instead of skipping to yet another track. */
private const val MAX_CONSECUTIVE_FAILURES = 3

/**
 * What each generator and speaker event does to the [Model]: the next one, and the [Effect]s to perform.
 * Pure, but for logging: it does no I/O and never waits. [RealDirector] applies the result.
 */
internal class PlaybackReducer(private val hatchet: Hatchet) {
    fun reduce(m: Model, event: GeneratorEvent): Pair<Model, List<Effect>> = when {
        isStale(m, event) -> m.with()
        else -> reduceCurrent(m, event)
    }

    /** Whether [event] is left over from a render the user has already moved on from. */
    private fun isStale(m: Model, event: GeneratorEvent): Boolean = when {
        m.hasEndedInError() -> true

        // The generator was stopped when the new session was asked for. Whatever it had already
        // reported must not start the outgoing session's next track, nor arm the stall guard.
        m.startStage == StartStage.RESOLVING -> true

        // The end of the outgoing track must not advance the session that replaced it.
        event is GeneratorEvent.TrackChange -> m.startStage != StartStage.NONE

        event is GeneratorEvent.Loading -> currentTrackId(m).let { it != null && it != event.trackId }

        else -> false
    }

    private fun reduceCurrent(m: Model, event: GeneratorEvent): Pair<Model, List<Effect>> = when (event) {
        is GeneratorEvent.Error -> reduceError(m, event)
        is GeneratorEvent.Loading -> reduceGeneratorLoading(m, event)
        is GeneratorEvent.Emitting -> reduceGeneratorEmitting(m, event)
        is GeneratorEvent.Rendering -> reduceGeneratorRendering(m, event)
        GeneratorEvent.TrackChange -> reduceTrackChange(m)
    }

    private fun reduceError(m: Model, event: GeneratorEvent.Error): Pair<Model, List<Effect>> = when {
        m.restored -> reduceRestoredError(m, event)
        m.isClosingPrevious && event.reason == PlaybackErrorReason.STALLED -> reduceEndedSourceStuck(m)
        else -> reduceGeneratorError(m, event)
    }

    /**
     * The generator is waiting on the writer to render past the play cursor (e.g. an uncached
     * seek). Treat a moving watermark as liveness: re-arm the stall watchdog whenever
     * [GeneratorEvent.Rendering.cachedMs] changes (it climbs, but for the one drop when the opening
     * silence is left out, and goes on from there), and leave it running (counting down) when it
     * doesn't — so a wedged render trips the guard but a slow-but-progressing one never does. The
     * first one says that the track is open, which ends the longer time it had for that.
     * Also surface the growing cache to the now-playing UI.
     */
    private fun reduceGeneratorRendering(
        m: Model,
        event: GeneratorEvent.Rendering,
    ): Pair<Model, List<Effect>> {
        val withCache = m.copy(playback = m.playback.copy(cachedMs = event.cachedMs))
        return if (event.cachedMs != m.lastRenderProgressMs) {
            withCache.copy(lastRenderProgressMs = event.cachedMs).with(Effect.ArmWatchdog)
        } else {
            withCache.with()
        }
    }

    private fun reduceGeneratorLoading(
        m: Model,
        event: GeneratorEvent.Loading,
    ): Pair<Model, List<Effect>> {
        val session = m.session
        val setlist = m.setlist
        if (session == null || setlist == null) {
            val error = invalidSessionError(session)
            hatchet.e("Error: ${error.detail} Unable to determine if next track available.")
            return m.failed(error).with(Effect.CancelWatchdog, Effect.PublishError(error, currentTrackId(m)))
        }

        // A new track is loading: we now expect audio, so start guarding for a stall and reset the
        // render-progress mark this track will be measured against.
        val armed = m.copy(
            lastRenderProgressMs = NOT_OPENED,
            isClosingPrevious = false,
            startStage = StartStage.NONE,
        )

        // Already mid-playback (audio flowing) or mid-buffer (starved), or paused with the previous
        // track still to be heard: a track change is in flight. Don't force a state — the speaker
        // decides PLAYING vs BUFFERING by whether audio keeps flowing, and the now-playing metadata
        // updates when the new track's first buffer plays (SpeakerEvent.TrackChange). Just reset the
        // high-water mark and cache progress.
        if (m.isLoadingAhead()) {
            hatchet.i(
                "handleGeneratorLoading(track=${event.trackId}): " +
                    "track change while ${m.playback.state}; awaiting audio."
            )
            return armed.copy(
                playback = m.playback.copy(
                    generatorProducedMs = 0L,
                    cachedMs = 0L,
                ),
            ).with(Effect.ArmWatchdog)
        }

        // Nothing playing yet (cold start / resumed from a stopped-ish state): get this track's
        // metadata on screen and wait for the first buffer.

        // A session paused before this track loaded stays PAUSED: the load isn't the user's play.
        // A restored session loads straight to PAUSED and must NOT arm the stall watchdog: no audio
        // is meant to flow until the user hits play, so the silence here is expected, not a fault.
        // Arming it let the watchdog "recover" a deliberately-paused restore by skipping to — and
        // starting — the next track. The generator keeps producing in the background to pre-fill the
        // resume buffer; the first play() consumes pendingResumeMs as a seek. Landing PAUSED here
        // (rather than waiting for the first Emitting) also means the restore doesn't depend on the
        // generator producing a buffer, which it can't when a surviving-process buffer pool is stale.
        if (m.isHeld()) {
            hatchet.i(
                "handleGeneratorLoading(track=${event.trackId}): " +
                    "${m.playback.state} -> PAUSED (awaiting play)."
            )
            return armed.copy(
                playback = m.playback.copy(
                    state = PlayerState.PAUSED,
                    generatorProducedMs = 0L,
                    cachedMs = 0L,
                ),
            ).showing(event.trackId)
        }

        hatchet.i(
            "handleGeneratorLoading(track=${event.trackId}): " +
                "${m.playback.state} -> BUFFERING (reading metadata)."
        )
        return armed.copy(
            playback = m.playback.copy(
                state = PlayerState.BUFFERING,
                generatorProducedMs = 0L,
                cachedMs = 0L,
            ),
        ).showing(event.trackId, Effect.ArmWatchdog)
    }

    /** Whether a track now loading is behind audio still being heard (or resumed), so that the
     *  speaker reaching it, not its load, is what changes the state and the metadata. */
    private fun Model.isLoadingAhead(): Boolean = when (playback.state) {
        PlayerState.PLAYING -> true
        PlayerState.BUFFERING -> startStage == StartStage.NONE
        PlayerState.PAUSED -> audibleSlotId != currentSlotId(this)
        else -> false
    }

    private fun reduceGeneratorEmitting(
        m: Model,
        event: GeneratorEvent.Emitting,
    ): Pair<Model, List<Effect>> {
        // Ignore a straggler buffer from a track we've already skipped past: applying it would
        // rewind generatorProducedMs and clear the failure streak against audio the user is no
        // longer hearing. currentTrackId is null only before a setlist exists, where there's
        // nothing to skip past, so fall through.
        val currentTrackId = currentTrackId(m)
        if (currentTrackId != null && event.trackId != currentTrackId) {
            return m.with()
        }

        val loaded = m.copy(
            sourceLoaded = true,
            consecutiveFailures = 0,
            isSpeakerDry = false,
            lastRenderProgressMs = event.cachedMs,
            playback = m.playback.copy(
                generatorProducedMs = event.producedMs,
                cachedMs = event.cachedMs,
            ),
        )
        val offset = m.pendingResumeMs
        when {
            // The user is waiting to hear the track from this offset, and now it can be sought to.
            offset != null && !m.isHeld() ->
                return loaded.soughtTo(offset).with(Effect.Seek(offset), Effect.ArmWatchdog)

            // Fallback for a restore that's somehow still BUFFERING when its first buffer arrives
            // (reduceGeneratorLoading now lands a restore in PAUSED up front). Land in PAUSED without
            // starting the speaker, so launch stays silent; the first play() uses the offset. Once
            // PAUSED, later Emittings fall through to the normal watermark update below (their
            // ArmWatchdog no-ops while paused).
            offset != null && m.playback.state == PlayerState.BUFFERING ->
                return loaded.inState(PlayerState.PAUSED).with(Effect.CancelWatchdog)
        }

        // The current track is producing audio — the failure streak is broken and the stall guard
        // resets (playback progressed). A later render wait is measured against the watermark reported
        // here, also when it is lower than the one before: see [Model.lastRenderProgressMs]. If we were
        // buffering, kick the speaker.
        val effects = buildList {
            if (m.playback.state == PlayerState.BUFFERING) add(Effect.SpeakerPlay)
            add(Effect.ArmWatchdog)
        }
        return loaded to effects
    }

    /**
     * The generator's current track ended. The session's [Session.repeatMode] decides what comes
     * next:
     *  - [RepeatMode.ONE] re-queues the same track (position unchanged), looping it indefinitely.
     *  - otherwise, with a track still to come, advance the setlist position and start it (the
     *    speaker rides into the next track's buffers on its own — no forced switch).
     *  - at the end of the setlist, [RepeatMode.ALL] wraps back to position 0; [RepeatMode.OFF]
     *    transitions to [PlayerState.ENDING] and stops the generator while the speaker plays out
     *    what's buffered ([reduceSpeakerBuffering] completes the session once it drains). A paused
     *    session stays PAUSED instead, and [resume] takes it to ENDING.
     */
    private fun reduceTrackChange(m: Model): Pair<Model, List<Effect>> {
        val session = m.session
        val setlist = m.setlist
        if (session == null || setlist == null) {
            val error = invalidSessionError(session)
            hatchet.e("Error: ${error.detail}")
            return m.failed(error).with(Effect.PublishError(error, currentTrackId(m)))
        }

        // Repeat-one: restart the current track in place, leaving the setlist position untouched.
        if (session.repeatMode == RepeatMode.ONE) {
            val trackId = currentTrackId(m)
            if (trackId != null) {
                hatchet.d("Track ended; repeat-one is on — restarting the current track.")
                return m.renderingNext(session.currentPosition).with(Effect.StartTrack(trackId))
            }
            // No resolvable current track to repeat — fall through to normal advance/end handling.
        }

        return if (isLast(session, setlist)) {
            if (wrapsAtEnd(session, setlist)) {
                hatchet.d("End of setlist; repeat-all is on — wrapping back to the first track.")
                m.renderingNext(position = 0).with(Effect.StartTrack(setlist[0]))
            } else {
                hatchet.d("Generator requested next track, but no more exist.")
                m.renderFinished()
            }
        } else {
            val nextPosition = (session.currentPosition ?: -1) + 1
            m.renderingNext(nextPosition).with(Effect.StartTrack(setlist[nextPosition]))
        }
    }

    /** Nothing is rendered after the current track, for now: stop the generator and play out the rest,
     *  if there is any. A seek past the end leaves nothing. */
    private fun Model.renderFinished(): Pair<Model, List<Effect>> {
        val isPaused = playback.state == PlayerState.PAUSED
        if (isSpeakerDry && !isPaused) return reduceTailPlayed(this)
        return copy(renderFinished = true)
            .inState(if (isPaused) PlayerState.PAUSED else PlayerState.ENDING)
            .with(Effect.CancelWatchdog, Effect.StopGenerator)
    }

    /**
     * A generator error is treated as a bad track, not a fatal session error: log it and skip to the
     * next track in the setlist (dropping the failed track's queued audio and switching the speaker
     * over promptly), unless the user has paused and sought in the track before ([retryLater]). The
     * generator is stopped before the relaunch so its self-terminating loop can't race startTrack
     * into an "Already looping" no-op. The session ends in ERROR when there's nothing left to try: no
     * setlist to recover within, the failed track was the last one, or [MAX_CONSECUTIVE_FAILURES]
     * tracks failed in a row with no audio in between (the streak resets in
     * [reduceGeneratorEmitting]). ERROR rather than STOPPED is deliberate — a failure must not look
     * like an ordinary end-of-setlist.
     */
    private fun reduceGeneratorError(
        m: Model,
        event: GeneratorEvent.Error,
    ): Pair<Model, List<Effect>> {
        val session = m.session
        val setlist = m.setlist
        val failedTrackId = currentTrackId(m)
        val trackError = PlaybackError(event.reason, event.message)

        if (session == null || setlist == null) {
            hatchet.e("Error: ${event.message}")
            return m.endedOnCurrent(trackError)
        }

        val failures = m.consecutiveFailures + 1
        val withFailure = m.copy(consecutiveFailures = failures)
        return when {
            failures >= MAX_CONSECUTIVE_FAILURES -> {
                val error = PlaybackError(
                    PlaybackErrorReason.TOO_MANY_FAILURES,
                    "Playback stopped after $MAX_CONSECUTIVE_FAILURES " +
                        "consecutive track failures. Last error: ${event.message}",
                )
                hatchet.e("Error: ${error.detail}")
                withFailure.endedOnCurrent(error)
            }

            isLast(session, setlist) -> {
                // No track remains to skip to. This is a failed load, not an end-of-setlist:
                // STOPPED would render as a normal finish (play icon, no warning) and hide a
                // missing/broken emulator behind a silent stop. ERROR carries the message to the
                // mini-player warning icon and the app-level error surface.
                hatchet.e("Generator error on last track: ${event.message}. Ending session in ERROR.")
                withFailure.endedOnCurrent(trackError)
            }

            // Paused, at an offset in the track before this one: that is what play goes on with.
            m.pendingResumeMs != null && m.isGeneratorPastAudible() -> m.retryLater(event)

            else -> {
                hatchet.e(
                    "Generator error ($failures/$MAX_CONSECUTIVE_FAILURES): " +
                        "${event.message}. Skipping to the next track."
                )
                val nextPosition = (session.currentPosition ?: -1) + 1
                val nextTrackId = setlist[nextPosition]
                withFailure.cutTo(nextPosition).with(
                    Effect.CancelWatchdog,
                    Effect.PublishError(trackError, failedTrackId),
                    Effect.StopGenerator,
                    Effect.StartTrack(nextTrackId),
                    Effect.SwitchSpeaker(nextTrackId),
                )
            }
        }
    }

    /** This session ended by the failure of the current track. It ends on that track, also when the one
     *  before was still being heard, so that the queue, the title and the error all name the same one, for
     *  play to try again. Only a track paused at an offset is kept, for play to continue. */
    private fun Model.endedOnCurrent(error: PlaybackError): Pair<Model, List<Effect>> {
        val position = session?.currentPosition
        val trackId = currentTrackId(this)
        val effects = arrayOf(
            Effect.CancelWatchdog,
            Effect.PublishError(error, trackId),
            Effect.StopSpeaker,
            Effect.StopGenerator,
        )
        val isAhead = audibleSlotId != currentSlotId(this)
        return when {
            position == null || trackId == null || !isAhead -> failed(error).with(*effects)
            pendingResumeMs != null -> backToAudible().failed(error).with(*effects)
            else -> cutTo(position).failed(error).showing(trackId, *effects)
        }
    }

    /**
     * A track of a restored session failed before any of it was heard (see [Model.restored]): end
     * in ERROR on the track the user left off at, for play to try again from the same offset.
     *
     * Unless that track is fine and it's the next one, rendered ahead, that failed. Then the session is
     * where it would be had the queue ended here, with nothing to report yet: the next track is loaded
     * again once it is reached ([reduceTailPlayed]), and fails as any other if it still does.
     */
    private fun reduceRestoredError(m: Model, event: GeneratorEvent.Error): Pair<Model, List<Effect>> {
        if (m.isGeneratorPastAudible()) return m.retryLater(event)
        hatchet.e("Generator error before the restored session was heard: ${event.message}.")
        val error = PlaybackError(event.reason, event.message)
        return m.failed(error).with(
            Effect.CancelWatchdog,
            Effect.PublishError(error, currentTrackId(m)),
            Effect.StopSpeaker,
            Effect.StopGenerator,
        )
    }

    /** The track rendered ahead failed, but the one before it is yet to be played from an offset. Leave the
     *  session as if the queue ended there: the failed one is loaded again once it is reached. */
    private fun Model.retryLater(event: GeneratorEvent.Error): Pair<Model, List<Effect>> {
        hatchet.w("The next track failed ahead: ${event.message}. Trying it again later.")
        return backToAudible().renderFinished()
    }

    /**
     * The queue has changed, and what was rendered ahead isn't what follows the track being heard any more.
     * Leave the session as if the queue ended with that track. What does follow is loaded once it has played
     * out ([reduceTailPlayed]), and by then the queue may have changed again.
     */
    fun reduceAheadDropped(m: Model): Pair<Model, List<Effect>> {
        hatchet.i("The queue goes on differently from what was rendered ahead; dropping that.")
        val (next, effects) = m.backToAudible().renderFinished()
        return next to listOfNotNull(audibleTrackId(m)?.let(Effect::PlayOutTrack)) + effects
    }

    // ---- speaker-event reducers ----

    fun reduce(m: Model, event: SpeakerEvent): Pair<Model, List<Effect>> = when {
        m.hasEndedInError() -> m.with()
        event is SpeakerEvent.Starting -> reduceSpeakerStarting(m)
        m.isSpeakerStarting -> reduceSpeakerStarted(m, event)
        event is SpeakerEvent.Buffering -> reduceSpeakerBuffering(m.copy(isSpeakerDry = true))
        event is SpeakerEvent.Playing -> reduceHeardLength(reduceSpeakerPlaying(m.copy(isSpeakerDry = false)), event)
        event is SpeakerEvent.TrackChange && isStale(m, event) -> m.with()
        event is SpeakerEvent.TrackChange -> reduceSpeakerTrackChange(m, event.trackId)
        event is SpeakerEvent.Error -> reduceSpeakerError(m, event)
        else -> m.with()
    }

    /** The speaker waits for its output, which gives the generator's silence another reason. One that is
     *  paused doesn't wait any more: this was reported before the pause. */
    private fun reduceSpeakerStarting(m: Model): Pair<Model, List<Effect>> = when (m.playback.state) {
        PlayerState.PAUSED -> m.with()
        else -> m.copy(isSpeakerStarting = true).with(Effect.ArmWatchdog)
    }

    /** The wait for the output ended in [event]. The generator can go on, and has the usual time to. */
    private fun reduceSpeakerStarted(m: Model, event: SpeakerEvent): Pair<Model, List<Effect>> {
        val (next, effects) = reduce(m.copy(isSpeakerStarting = false), event)
        return next to effects + Effect.ArmWatchdog
    }

    /** Whether the speaker crossed into a track of the queue being left: it plays on while the next
     *  session's list is read, and until it is cut over to the track a jump went to. Once the generator is
     *  past that track too, another one is what follows a seek to its very end. */
    private fun isStale(m: Model, event: SpeakerEvent.TrackChange): Boolean {
        val isGeneratorOnAudible = m.audibleSlotId == currentSlotId(m)
        return m.startStage == StartStage.RESOLVING ||
            (m.unheardFromMs != null && isGeneratorOnAudible && event.trackId != audibleTrackId(m))
    }

    private fun reduceSpeakerBuffering(m: Model): Pair<Model, List<Effect>> = when (m.playback.state) {
        PlayerState.ENDING -> reduceTailPlayed(m)

        // Speaker ran dry — a mid-track underrun or the gap while a skipped-to track loads.
        // Either way audio has stopped, so surface it; recovers on the next SpeakerEvent.Playing.
        PlayerState.PLAYING -> {
            hatchet.w("Speaker starved -> BUFFERING.")
            m.copy(playback = m.playback.copy(state = PlayerState.BUFFERING)).with()
        }

        else -> m.with()
    }

    /** The tail of the last rendered track has drained. Usually that completes the setlist; there is a
     *  next track when it failed while it was rendered ahead ([reduceRestoredError]), or when the queue
     *  or the repeat mode was changed during the tail or while a track was rendered ahead. */
    private fun reduceTailPlayed(m: Model): Pair<Model, List<Effect>> {
        val nextPosition = m.positionFollowing(m.session?.currentPosition)
        val nextTrackId = nextPosition?.let { m.setlist?.getOrNull(it) }
        if (nextPosition == null || nextTrackId == null) {
            hatchet.i("Setlist complete.")
            // The highlight is on it already, unless the last track had nothing in it to play.
            val lastSlotId = currentSlotId(m)
            return m.copy(
                audibleSlotId = lastSlotId,
                slotsAhead = emptyList(),
                heardLengthMs = m.heardLengthMs.takeIf { lastSlotId == m.audibleSlotId },
            ).inState(PlayerState.STOPPED)
                .with(Effect.CancelWatchdog, Effect.StopSpeaker, Effect.StopGenerator)
        }
        hatchet.i("Rendered audio played out; loading the next track.")
        return m.cutTo(nextPosition).inState(PlayerState.BUFFERING)
            .with(
                Effect.CancelWatchdog,
                Effect.StopGenerator,
                Effect.StartTrack(nextTrackId),
                Effect.SwitchSpeaker(nextTrackId),
            )
    }

    private fun reduceSpeakerPlaying(m: Model): Pair<Model, List<Effect>> = when {
        // The current track is being heard, so the play head is its own from here on, and a restored
        // session is one like any other. While it is still loading, or paused, this is a straggler from
        // the track before it.
        (m.unheardFromMs != null || m.restored) &&
            m.startStage == StartStage.NONE && m.playback.state != PlayerState.PAUSED ->
            reduceSpeakerPlaying(m.copy(unheardFromMs = null, restored = false))

        // Audio is flowing again. Only BUFFERING needs flipping; ENDING rides out its tail, and
        // paused/stopped/idle/error have no consume loop so a Playing event there would be a
        // stray we deliberately ignore rather than resurrecting playback. While a track is being
        // started, what is heard is still the one before it.
        m.playback.state == PlayerState.BUFFERING && m.startStage == StartStage.NONE -> {
            hatchet.i("Buffering resolved -> PLAYING.")
            // The speaker had run dry, so what it plays now is what the generator just produced.
            m.copy(sourceLoaded = m.sourceLoaded || m.audibleSlotId == currentSlotId(m))
                .inState(PlayerState.PLAYING)
                .with()
        }

        else -> m.with()
    }

    /** What [event] says of the length of the track being heard, on top of [playing]. The track is shown again
     *  when it isn't the one on screen. That comes from the speaker since the generator is ahead, and may be on
     *  the next track, or on the next play of this one with another length. */
    private fun reduceHeardLength(
        playing: Pair<Model, List<Effect>>,
        event: SpeakerEvent.Playing,
    ): Pair<Model, List<Effect>> {
        val (m, effects) = playing
        val lengthMs = event.trackLengthMs
        val isNews = lengthMs != null && lengthMs != m.heardLengthMs && m.isHearing(event.trackId)
        if (!isNews) return playing

        val heard = m.copy(heardLengthMs = lengthMs)
        // Another track is on screen until this one is read; the answer to that gets the length.
        val shown = m.shownTrack?.takeIf { it.id == event.trackId }
        val updated = shown?.let { heard.asHeard(it) }
        return if (updated == null || updated == shown) {
            heard to effects
        } else {
            hatchet.i("Track ${shown.id} is now ${updated.trackLengthMs} ms long (was ${shown.trackLengthMs}).")
            heard.copy(shownTrack = updated) to effects + Effect.EmitMetadata(updated)
        }
    }

    /** The speaker crossing into a track is the audible-position signal: advance the audible slot
     *  (which drives the setlist's "now playing" highlight) to match what's actually audible now, and
     *  read the track to show. State follows the speaker's Playing/Buffering flow, not metadata: a
     *  TrackChange is always immediately followed by a Playing event that flips BUFFERING -> PLAYING.
     *  The same track again (a repeat, its next copy in the queue, or a seek back to its start) is on
     *  screen already. */
    private fun reduceSpeakerTrackChange(m: Model, newTrackId: Long): Pair<Model, List<Effect>> {
        if (m.isDroppedAhead(newTrackId)) return m.copy(isPastAudible = true).with(Effect.DiscardRest)
        val crossed = m.crossedInto(newTrackId)
        return if (newTrackId == m.shownTrackId) crossed.with() else crossed.showing(newTrackId)
    }

    /** This model with [trackId]'s details asked for, after [effects]. */
    private fun Model.showing(trackId: Long, vararg effects: Effect): Pair<Model, List<Effect>> =
        copy(shownTrackId = trackId).with(*effects, Effect.ReadTrack(trackId))

    /** The answer to [Effect.ReadTrack]. A session that has ended still shows which track it ended on, but
     *  a failure to read that is no error any more. */
    fun reduceTrackRead(m: Model, track: Track?): Pair<Model, List<Effect>> = when {
        track != null -> {
            hatchet.i("updatePlayerMetadata(track=${track.id}, ${track.title}): emitting metadata.")
            val shown = m.asHeard(track)
            // The stall guard was off for the read.
            m.copy(shownTrack = shown).with(Effect.EmitMetadata(shown), Effect.ArmWatchdog)
        }

        m.hasEnded() -> m.with()

        else -> metadataLoadError(m)
    }

    private fun reduceSpeakerError(m: Model, event: SpeakerEvent.Error): Pair<Model, List<Effect>> {
        hatchet.e("Error: ${event.message}")
        val error = PlaybackError(PlaybackErrorReason.AUDIO_OUTPUT_FAILED, event.message)
        // A session whose list is still being read starts anyway, and tries the output again.
        val stage = m.startStage.takeIf { it == StartStage.RESOLVING } ?: StartStage.NONE
        return m.backToAudible().blockedBy(event.cause).failed(error).copy(startStage = stage).with(
            Effect.CancelWatchdog,
            Effect.PublishError(error, audibleTrackId(m)),
            Effect.StopSpeaker,
            Effect.StopGenerator,
        )
    }

    /** This model with an offset for play to go on from, when all that kept the track from being heard is
     *  [cause]: where it was cut over or sought to and not heard yet, or else what was heard of it. An offset
     *  that is still pending stays. After any real failure the track starts over. */
    private fun Model.blockedBy(cause: SpeakerErrorCause): Model = when {
        cause !is SpeakerErrorCause.Blocked || pendingResumeMs != null -> this

        else -> copy(
            pendingResumeMs = (unheardFromMs ?: cause.positionMs).takeIf { it > 0L },
            // The place a restored session was left at is the user's, until it is heard.
            isOffsetFromBlock = !restored,
            offsetLengthMs = if (unheardFromMs == null) shownLengthMs() else offsetLengthMs,
        )
    }

    /** Reduce a failed track-metadata fetch to an ERROR state, logging the message to the error
     *  stream. Stops both loops, as every fatal error does: a generator left rendering this track
     *  into a full buffer pool would never get to the next one the user picks. The error names no
     *  track: the one that couldn't be read can't be named, and trying again would only delay it. */
    private fun metadataLoadError(m: Model): Pair<Model, List<Effect>> {
        val error = PlaybackError(PlaybackErrorReason.METADATA_UNAVAILABLE, "Couldn't load track metadata.")
        return m.backToAudible().failed(error).with(
            Effect.CancelWatchdog,
            Effect.PublishError(error, trackId = null),
            Effect.StopSpeaker,
            Effect.StopGenerator,
        )
    }

    /** The source of the track before never closed, so the current one can't be opened. The generator is
     *  still stopping, and isn't told to again. The error names no track, since the current one was never
     *  tried. When it was a failure that led here, that one has been reported: a file that hangs can't be
     *  closed either, and is one failure. */
    fun reduceSourceStuck(m: Model): Pair<Model, List<Effect>> {
        val error = PlaybackError(PlaybackErrorReason.STALLED, "The previous track's source didn't close.")
        hatchet.e("Error: ${error.detail}")
        val isReported = m.consecutiveFailures > 0
        return m.failed(error) to listOfNotNull(
            Effect.CancelWatchdog,
            Effect.PublishError(error, trackId = null).takeUnless { isReported },
            Effect.StopSpeaker,
        )
    }

    /** Like [reduceSourceStuck], for a track that ended by itself. All of it was heard long ago, so the
     *  session ends on the next one, for play to try. The generator has yet to be told to stop. */
    private fun reduceEndedSourceStuck(m: Model): Pair<Model, List<Effect>> {
        val position = m.session?.currentPosition
        val (next, effects) = reduceSourceStuck(if (position == null) m else m.cutTo(position))
        return next to effects + Effect.StopGenerator
    }

    /** The error for a session or setlist that went missing mid-playback. */
    private fun invalidSessionError(session: Session?): PlaybackError = PlaybackError(
        PlaybackErrorReason.INVALID_SESSION,
        if (session == null) "Invalid session." else "Invalid setlist.",
    )
}
