package net.sigmabeta.chipbox.services.api

import android.content.Context
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.director.ChipboxPlaybackState
import net.sigmabeta.chipbox.player.director.Director
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.player.director.playbackErrorStringId
import net.sigmabeta.chipbox.services.api.transformers.toMediaMetadata
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.ui.StringProvider

class DirectorPlayer(
    private val director: Director,
    context: Context,
    private val hatchet: Hatchet,
    // Resolves the playback error text media controllers show for PlayerState.ERROR.
    private val stringProvider: StringProvider,
) : SimpleBasePlayer(Looper.getMainLooper()),
    AudioFocusHelper.Callbacks {

    // Main, matching the looper this SimpleBasePlayer is bound to: state updates must land there.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val audioFocusHelper = AudioFocusHelper(context, this)

    private var currentTrack: Track? = null
    private var playbackState: ChipboxPlaybackState = INITIAL_STATE
    private var requestedPlayWhenReady: Boolean = false
    private var shuffled: Boolean = false

    /** Whether we currently hold OS audio focus. Drives request-once / abandon-once in
     *  [syncAudioFocus]; toggled there and on the focus-change callbacks below. */
    private var hasAudioFocus: Boolean = false

    init {
        director.metadataState()
            .onEach { track ->
                currentTrack = track
                invalidateState()
            }
            .launchIn(scope)

        director.playbackState()
            .onEach { state ->
                playbackState = state
                requestedPlayWhenReady = when (state.state) {
                    PlayerState.PLAYING,
                    PlayerState.BUFFERING,
                    PlayerState.ENDING -> true

                    PlayerState.PAUSED,
                    PlayerState.STOPPED,
                    PlayerState.IDLE,
                    PlayerState.ERROR -> false
                }
                // Drive audio focus off the observed playback state, not just the media3 command
                // handlers. Every in-app play goes straight to Director.play()/start()
                // (PlayerStatusViewModel, NowPlayingViewModel, the detail screens) and never reaches
                // handleSetPlayWhenReady, so requesting focus only there meant UI-initiated playback
                // never acquired focus: it didn't pause other apps, and — holding no focus — never
                // heard AUDIOFOCUS_LOSS to pause for them. Observing state covers the UI and the
                // transport paths with a single rule.
                syncAudioFocus(state.state)
                invalidateState()
            }
            .launchIn(scope)

        director.sessionState()
            .onEach { session ->
                shuffled = session?.shuffled == true
                invalidateState()
            }
            .launchIn(scope)
    }

    override fun getState(): State {
        val track = currentTrack
        val builder = State.Builder()
            .setAvailableCommands(AVAILABLE_COMMANDS)
            .setPlayWhenReady(
                requestedPlayWhenReady,
                Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            )
            // Media3 rejects a non-idle state with an empty playlist; playback can become
            // non-idle before the track metadata arrives, so stay idle until a track exists.
            .setPlaybackState(
                if (track == null) {
                    Player.STATE_IDLE
                } else {
                    playbackState.state.toMedia3PlaybackState()
                },
            )
            .setPlaybackParameters(PlaybackParameters(playbackState.playbackSpeed))
            .setContentPositionMs(playbackState.position)
            .setContentBufferedPositionMs { playbackState.generatorProducedMs }
            .setShuffleModeEnabled(shuffled)
            .setAudioAttributes(AUDIO_ATTRIBUTES)

        if (playbackState.state == PlayerState.ERROR) {
            builder.setPlayerError(
                PlaybackException(
                    playbackState.error?.let { stringProvider.getString(playbackErrorStringId(it.reason)) },
                    null,
                    PlaybackException.ERROR_CODE_UNSPECIFIED,
                )
            )
        }

        if (track != null) {
            // Placeholder slots make seekToNext/Previous reachable — SimpleBasePlayer gates
            // them on the timeline having an adjacent window. They mirror the current track's
            // metadata so media3's optimistic index update doesn't flash empty UI mid-transition.
            val items = buildList {
                add(placeholderItem(PREV_PLACEHOLDER_UID, track))
                add(currentItem(track))
                if (playbackState.skipForwardAllowed) {
                    add(placeholderItem(NEXT_PLACEHOLDER_UID, track))
                }
            }
            builder.setPlaylist(items)
            builder.setCurrentMediaItemIndex(1)
        }

        return builder.build()
    }

    private fun currentItem(track: Track): MediaItemData {
        val mediaItem = MediaItem.Builder()
            .setMediaId(track.id.toString())
            .setMediaMetadata(track.toMediaMetadata())
            .build()
        return MediaItemData.Builder(track.id)
            .setMediaItem(mediaItem)
            .setDurationUs(track.trackLengthMs * MICROS_PER_MILLI)
            .setIsSeekable(true)
            .setIsDynamic(false)
            .build()
    }

    private fun placeholderItem(uid: String, mirror: Track): MediaItemData {
        val mediaItem = MediaItem.Builder()
            .setMediaId(uid)
            .setMediaMetadata(mirror.toMediaMetadata())
            .build()
        return MediaItemData.Builder(uid)
            .setMediaItem(mediaItem)
            .setDurationUs(mirror.trackLengthMs * MICROS_PER_MILLI)
            .setIsSeekable(false)
            .setIsDynamic(false)
            .setIsPlaceholder(true)
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        requestedPlayWhenReady = playWhenReady
        // Focus is acquired by the playbackState observer once Director reaches an active state —
        // see syncAudioFocus — so both this transport path and the in-app UI path get it.
        if (playWhenReady) {
            director.request(SessionRequest.Play)
        } else {
            director.request(SessionRequest.Pause)
        }
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        director.request(SessionRequest.SetShuffled(shuffleModeEnabled))
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        requestedPlayWhenReady = false
        director.request(SessionRequest.Stop)
        // The STOPPED state would also release focus via the observer, but abandon here too so
        // it's gone synchronously with the stop command.
        audioFocusHelper.abandonFocus()
        hasAudioFocus = false
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> {
        director.request(SessionRequest.Stop)
        // Release explicitly: cancelling the scope below stops the observer, so it can't react to
        // the resulting STOPPED state.
        audioFocusHelper.abandonFocus()
        hasAudioFocus = false
        scope.cancel()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> director.request(SessionRequest.SkipForward)

            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> director.request(SessionRequest.SkipBack)

            else -> {
                // Update synchronously so the next getState() reflects the seek target. Without
                // this, media3 records the pre-seek position with a fresh timestamp and extrapolates
                // forward from it, making the notification clock drift until Director's flow catches up.
                playbackState = playbackState.copy(position = positionMs)
                director.request(SessionRequest.Seek(positionMs))
            }
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        val resolvedStart = if (startIndex == C.INDEX_UNSET) 0 else startIndex
        val target = mediaItems.getOrNull(resolvedStart) ?: return Futures.immediateVoidFuture()
        try {
            IdToCommandParser.handleCommand(director, target.mediaId, hatchet)
        } catch (t: Throwable) {
            hatchet.e("Failed to parse media id ${target.mediaId}: $t")
            return Futures.immediateVoidFuture()
        }
        // Focus is acquired by the playbackState observer once Director starts playing (see
        // syncAudioFocus).
        requestedPlayWhenReady = true
        director.request(SessionRequest.Play)
        return Futures.immediateVoidFuture()
    }

    fun pauseFromBecomingNoisy() {
        if (requestedPlayWhenReady) {
            director.request(SessionRequest.Pause)
        }
    }

    /**
     * Acquire focus while audio is (about to be) flowing, release it once playback is fully
     * stopped, and HOLD it across a pause. Holding through PAUSED is what lets a transient focus
     * loss (onFocusLossTransient -> Director.pauseTemporarily) be undone by the matching
     * onFocusGain: abandoning on every pause would tear down the request, and we'd never be told
     * focus returned.
     */
    private fun syncAudioFocus(state: PlayerState) {
        when (state) {
            PlayerState.PLAYING,
            PlayerState.BUFFERING,
            PlayerState.ENDING -> if (!hasAudioFocus) {
                if (audioFocusHelper.requestFocus()) {
                    hasAudioFocus = true
                } else {
                    // Something else owns exclusive focus (a call, etc.) — don't play over it.
                    hatchet.w("Audio focus denied; pausing.")
                    director.request(SessionRequest.Pause)
                }
            }

            // Keep focus across a pause so a transient-loss resume can regain it.
            PlayerState.PAUSED -> Unit

            PlayerState.STOPPED,
            PlayerState.IDLE,
            PlayerState.ERROR -> if (hasAudioFocus) {
                audioFocusHelper.abandonFocus()
                hasAudioFocus = false
            }
        }
    }

    override fun onFocusLoss() {
        // Permanent loss: the OS gave focus to another app. Pause, then drop the request so the
        // next play re-acquires it (a permanent loss sends no onFocusGain).
        director.request(SessionRequest.Pause)
        audioFocusHelper.abandonFocus()
        hasAudioFocus = false
    }

    override fun onFocusLossTransient() {
        director.request(SessionRequest.PauseTemporarily)
    }

    override fun onFocusLossTransientCanDuck() {
        director.request(SessionRequest.Duck)
    }

    override fun onFocusGain() {
        director.request(SessionRequest.ResumeFocus)
    }

    private fun PlayerState.toMedia3PlaybackState(): Int = when (this) {
        PlayerState.IDLE,
        PlayerState.STOPPED,
        PlayerState.ERROR -> Player.STATE_IDLE

        PlayerState.BUFFERING -> Player.STATE_BUFFERING

        PlayerState.PLAYING,
        PlayerState.PAUSED,
        PlayerState.ENDING -> Player.STATE_READY
    }

    companion object {
        private const val MICROS_PER_MILLI = 1_000L

        private val INITIAL_STATE = ChipboxPlaybackState(
            state = PlayerState.IDLE,
            position = 0L,
            generatorProducedMs = 0L,
            playbackSpeed = 1.0f,
            skipForwardAllowed = false,
            error = null,
        )

        private const val PREV_PLACEHOLDER_UID = "chipbox.prev_placeholder"
        private const val NEXT_PLACEHOLDER_UID = "chipbox.next_placeholder"

        // The generic SEEK_TO_NEXT/PREVIOUS commands are required: Media3's media-notification
        // controller path (MediaSessionStub.seekTo{Next,Previous}ForControllerInfo) gates hardware
        // next/prev buttons strictly on these and, unlike the legacy stub, has no *_MEDIA_ITEM
        // fallback — without them the buttons are dropped with ERROR_PERMISSION_DENIED. handleSeek
        // funnels every SEEK_TO_PREVIOUS sub-path into Director.skipBack(), so BasePlayer's own
        // "seek to 0 if past threshold" branch is moot — Director still owns that decision.
        private val AVAILABLE_COMMANDS: Player.Commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_PREPARE,
                Player.COMMAND_STOP,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                Player.COMMAND_SEEK_TO_PREVIOUS,
                Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TIMELINE,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_AUDIO_ATTRIBUTES,
                Player.COMMAND_SET_SHUFFLE_MODE,
                Player.COMMAND_RELEASE,
            )
            .build()

        private val AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
    }
}
