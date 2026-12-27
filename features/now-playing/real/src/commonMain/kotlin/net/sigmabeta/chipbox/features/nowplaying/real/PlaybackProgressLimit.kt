package net.sigmabeta.chipbox.features.nowplaying.real

import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.player.director.ChipboxPlaybackState
import net.sigmabeta.chipbox.player.director.PlayerState

/** The width of one position bucket: progress ticks inside a bucket are withheld unless needed. */
private const val POSITION_BUCKET_MS = 1000L

/** How long a withheld tick waits before the latest one is emitted in a non-advancing state. */
private const val PENDING_PROGRESS_DELAY_MS = 1000L

/**
 * Throttles a high-rate playback state flow to at most one ordinary progress update per second.
 *
 * - A tick whose non-progress fields changed (state, speed, skip availability, error) is emitted
 *   immediately, so play/pause, buffering and errors are never delayed.
 * - A tick whose position crossed into another whole-second bucket is emitted immediately, which
 *   keeps the elapsed label moving one second at a time and shows seeks and track changes at once.
 * - While the position is advancing ([PlayerState.PLAYING], [PlayerState.ENDING]) the remaining
 *   ticks are dropped.
 * - In any other state the latest withheld tick is emitted [PENDING_PROGRESS_DELAY_MS] after the
 *   first withheld one, so a cache that grows while paused still shows up. A tick emitted under
 *   either rule above cancels the pending one, so an older state can never follow a newer one.
 */
internal fun Flow<ChipboxPlaybackState>.limitPlaybackProgress(): Flow<ChipboxPlaybackState> =
    channelFlow {
        var lastEmitted: ChipboxPlaybackState? = null
        var pendingTick: ChipboxPlaybackState? = null
        var pendingJob: Job? = null

        suspend fun emitNow(tick: ChipboxPlaybackState) {
            pendingJob?.cancel()
            pendingJob = null
            pendingTick = null
            lastEmitted = tick
            send(tick)
        }

        collect { tick ->
            val previous = lastEmitted
            val nonProgressChanged = previous == null ||
                tick.withoutProgress() != previous.withoutProgress()
            val positionBucketChanged = previous == null ||
                tick.position / POSITION_BUCKET_MS != previous.position / POSITION_BUCKET_MS

            when {
                nonProgressChanged || positionBucketChanged -> emitNow(tick)

                tick.state == PlayerState.PLAYING || tick.state == PlayerState.ENDING -> Unit

                else -> {
                    pendingTick = tick
                    if (pendingJob == null) {
                        pendingJob = launch {
                            delay(PENDING_PROGRESS_DELAY_MS)
                            pendingJob = null
                            val latest = pendingTick
                            pendingTick = null
                            if (latest != null) {
                                lastEmitted = latest
                                send(latest)
                            }
                        }
                    }
                }
            }
        }
    }

/** [this] with its progress fields zeroed, leaving only the non-progress state to compare. */
private fun ChipboxPlaybackState.withoutProgress(): ChipboxPlaybackState =
    copy(position = 0L, generatorProducedMs = 0L, cachedMs = 0L)
