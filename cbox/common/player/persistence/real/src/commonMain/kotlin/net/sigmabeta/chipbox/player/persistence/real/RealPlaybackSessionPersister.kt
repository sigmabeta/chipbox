package net.sigmabeta.chipbox.player.persistence.real

import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.persistence.PlaybackSessionPersister
import net.sigmabeta.chipbox.player.persistence.PlaybackSessionStore
import net.sigmabeta.chipbox.player.persistence.SessionSnapshot
import net.sigmabeta.chipbox.player.persistence.SessionSnapshotFilter
import net.sigmabeta.sage.logging.Hatchet

/**
 * Production [PlaybackSessionPersister].
 *
 * ### Restore
 * [restore] reads the stored snapshot and hands it to [Director.restore], which loads the track
 * paused at the saved position. Any failure (missing snapshot, a track since deleted, a stale id
 * after a library rescan) is swallowed and the snapshot cleared, so a bad save can never wedge
 * launch.
 *
 * ### Save
 * [observe] watches the merged session/playback/metadata/setlist streams and writes the snapshot
 * whenever the session is PAUSED somewhere it wasn't last saved: on pausing, whatever it was doing
 * before, and on a skip or a seek made while paused. The track saved is the one the setlist marks as
 * playing, since a skip moves that on before the new track's metadata is read; with no track known
 * there is nothing to come back to, so nothing is saved. Reaching [PlayerState.STOPPED] (explicit
 * stop, or a setlist playing through to the end) clears the snapshot — there's nothing left to resume.
 * [PlayerState.ERROR] leaves it alone, so a restored session whose track can't be loaded is still
 * there next time.
 *
 * [snapshotNow] is the teardown net for "closed while playing": it writes whatever's current
 * regardless of state, so a session never paused before the process died still comes back.
 */
class RealPlaybackSessionPersister(
    private val director: Director,
    private val store: PlaybackSessionStore,
    private val hatchet: Hatchet,
    dispatcher: CoroutineDispatcher,
    private val filter: SessionSnapshotFilter? = null,
) : PlaybackSessionPersister {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private var observing = false

    /** Latest combined playback slice seen by [observe], cached so [snapshotNow] can write without
     *  suspending. `@Volatile` because it's read from whatever thread calls [snapshotNow]. */
    @Volatile
    private var latest: Snapshotable? = null

    /** What the store holds for the session as it is paused now, or null once it has moved on. [restore]
     *  sets it too: a session just brought back is where it was saved. `@Volatile`: [restore] runs on
     *  its caller's thread, the rest on the collector's. */
    @Volatile
    private var saved: SessionSnapshot? = null

    /** Set by [snapshotNow] (the teardown net). Tearing the service down releases the player, which
     *  emits [PlayerState.STOPPED]; the observer would read that as an explicit stop and `clear()`
     *  the snapshot [snapshotNow] just wrote — losing the session we meant to resume. While this is
     *  true the observer treats a STOPPED as a teardown artifact and does NOT clear. It resets when
     *  genuine playback resumes (a PLAYING tick) or on the next [restore], so a real user-stop or a
     *  setlist playing to its end still clears as before. `@Volatile`: written from the teardown
     *  thread, read by the collector. */
    @Volatile
    private var tearingDown = false

    /** Stop observing and cancel the scope. Unused in production (the singleton lives for the
     *  process); here so tests can tear the collector down. */
    fun release() {
        scope.cancel()
    }

    override suspend fun restore() {
        // A fresh restore means we're live again — any teardown suppression from a previous service
        // lifetime (the persister is a process singleton) no longer applies.
        tearingDown = false
        val snapshot = runCatching { store.load() }
            .onFailure { hatchet.w("Failed to load saved session: $it") }
            .getOrNull()
            ?: return

        // Resolve persisted track ids through the caller's filter before restoring. A filter that
        // throws (e.g. the library API is unreachable at launch) must not sink the restore: keep the
        // saved snapshot and let the director handle a stale id as before.
        val filter = this.filter
        val restorable = if (filter == null) {
            snapshot
        } else {
            try {
                filter.filter(snapshot)
            } catch (t: Throwable) {
                hatchet.w("Failed to filter saved session, restoring it as saved: $t")
                snapshot
            }
        }
        if (restorable == null) {
            hatchet.i("Saved session references no known tracks; clearing it.")
            runCatching { store.clear() }.onFailure { hatchet.w("Failed to clear saved session: $it") }
            return
        }

        try {
            hatchet.i("Restoring saved session (track=${restorable.currentTrackId}, pos=${restorable.positionMs}ms).")
            val session = restorable.toSession()
            // A snapshot the filter changed is worth writing back.
            if (restorable == snapshot) {
                val setlist = session.explicitSetlist.orEmpty()
                saved = snapshotOf(
                    session = session,
                    trackId = restorable.currentTrackId,
                    positionMs = restorable.positionMs,
                    setlist = setlist,
                    setlistPosition = session.startingPosition,
                )
            }
            director.request(SessionRequest.Restore(session, restorable.positionMs))
        } catch (t: Throwable) {
            hatchet.w("Failed to restore saved session, clearing it: $t")
            store.clear()
        }
    }

    override fun observe() {
        if (observing) return
        observing = true

        scope.launch {
            combine(
                director.sessionState(),
                director.playbackState(),
                director.metadataState(),
                director.setlistState(),
            ) { session, playback, track, setlist ->
                // Persistence only needs the track-id order; slot ids are in-memory identity that's
                // re-minted on restore, so flatten the entries to their track ids here.
                val setlistPosition = setlist.indexOfFirst { it.active }.takeIf { it >= 0 }
                Snapshotable(
                    session = session,
                    state = playback.state,
                    positionMs = playback.position,
                    trackId = setlistPosition?.let { setlist[it].trackId } ?: track?.id,
                    setlist = setlist.map { it.trackId },
                    setlistPosition = setlistPosition,
                )
            }
                .collect { current ->
                    latest = current
                    when (current.state) {
                        // Genuine playback resumed — cancel any teardown suppression so a later stop
                        // clears normally (e.g. a backgrounded session that plays its setlist to the end).
                        PlayerState.PLAYING -> {
                            tearingDown = false
                            saved = null
                        }

                        // Don't clear on a STOPPED that's just the player being released during
                        // teardown — that would wipe the snapshot snapshotNow() wrote. A real
                        // stop arrives with tearingDown == false (reset on the preceding PLAYING).
                        PlayerState.STOPPED -> {
                            saved = null
                            if (!tearingDown) store.clear()
                        }

                        PlayerState.PAUSED -> current.toSnapshot()
                            ?.takeIf { it.currentTrackId != null && it != saved }
                            ?.let {
                                store.save(it)
                                saved = it
                            }

                        else -> Unit
                    }
                }
        }
    }

    override fun snapshotNow(teardown: Boolean) {
        val current = latest ?: return
        val snapshot = current.toSnapshot() ?: return
        if (current.state == PlayerState.STOPPED || current.state == PlayerState.IDLE) return
        // Mark teardown BEFORE the save so the STOPPED the collector sees when the player is
        // released next can't race ahead and clear what we're about to write. A non-teardown flush
        // (web visibility change, page still alive) leaves the guard alone so a real stop clears.
        if (teardown) tearingDown = true
        store.save(snapshot)
    }

    override fun resumeAfterTeardown() {
        // The host didn't actually end (a BFCache `pageshow`, or any resume after a flush): a real
        // stop from here on must clear the snapshot again.
        tearingDown = false
    }

    /** The slice of the observed streams a snapshot is built from, combined into one value. */
    private data class Snapshotable(
        val session: Session?,
        val state: PlayerState,
        val positionMs: Long,
        val trackId: Long?,
        val setlist: List<Long>,
        val setlistPosition: Int?,
    ) {
        fun toSnapshot(): SessionSnapshot? =
            session?.let { snapshotOf(it, trackId, positionMs, setlist, setlistPosition) }
    }
}
