package net.sigmabeta.chipbox.player.director

import net.sigmabeta.chipbox.player.common.PlaybackError

/**
 * Snapshot of the player's observable state, emitted by [Director.playbackState] whenever
 * any field changes.
 *
 * @property state High-level lifecycle. See [PlayerState].
 * @property position Current playback position in milliseconds within the active track.
 * @property generatorProducedMs Generator's high-water mark within the active track, in ms.
 *           [generatorProducedMs] − [position] is how much PCM has been produced but not yet
 *           played — the visible play-out buffer.
 * @property cachedMs How much of the active track is already rendered to local cache and
 *           instantly readable, in ms from its first sound, as [position] is. Reflects
 *           [net.sigmabeta.chipbox.player.cache.PcmTrackSource.cachedFrames]: cached-file sources
 *           report the whole track; render-ahead sources report the writer's watermark;
 *           uncached emulator sources stay at 0. Drives the now-playing screen's cached-portion
 *           overlay on the seek bar.
 * @property playbackSpeed Multiplier applied to generation rate; 1.0 is normal speed.
 * @property skipForwardAllowed False when the current track is the last in the setlist; the UI
 *           uses this to disable the "next" affordance.
 * @property error Set when [state] is [PlayerState.ERROR], otherwise null. Show its reason through
 *           [playbackErrorStringId]; its detail is diagnostic text for logs and debug surfaces.
 */
data class ChipboxPlaybackState(
    val state: PlayerState,
    val position: Long,
    val generatorProducedMs: Long,
    val playbackSpeed: Float,
    val skipForwardAllowed: Boolean,
    val error: PlaybackError? = null,
    val cachedMs: Long = 0L,
)
