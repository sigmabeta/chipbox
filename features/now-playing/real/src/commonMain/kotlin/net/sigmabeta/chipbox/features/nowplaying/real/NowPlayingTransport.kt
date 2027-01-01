package net.sigmabeta.chipbox.features.nowplaying.real

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.sigmabeta.chipbox.common.ui.components.api.playPauseContentDescription
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.appcomm.ActionSink
import net.sigmabeta.sage.time.ClockHours
import net.sigmabeta.sage.time.formatClock
import net.sigmabeta.sage.ui.Icon
import net.sigmabeta.sage.ui.composables.CrossfadeText
import net.sigmabeta.sage.ui.composables.text
import net.sigmabeta.sage.ui.vector
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

private val TransportPlayPauseSize = 80.dp
private val TransportSkipSize = 64.dp
private val TransportToggleSize = 48.dp
private val CacheBarHeight = 15.dp

/** How long an ordinary progress tick takes to glide to the next one, matching its 1 s cadence. */
private const val PROGRESS_TWEEN_MS = 1000

/** How long a jump (seek, track change, pause) or a shrinking cache fill takes to settle. */
private const val SHORT_TWEEN_MS = 300

/**
 * Largest forward distance the bar may still trail its target and still be treated as ordinary
 * playback progress rather than a seek: in steady playback the bar trails its target by up to
 * about a second of tween plus the newly arrived second.
 */
private const val ORDINARY_PROGRESS_MAX_LAG_MS = 2_500f

@Composable
internal fun ColumnScope.TopBar(model: NowPlayingModel, actionSink: ActionSink) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val backDescription = ChipboxStringId.ACCY_CDESC_TOPBAR_BACK.text()
        IconButton(
            onClick = { actionSink.sendAction(NowPlayingAction.BackClicked) },
            modifier = Modifier.semantics { contentDescription = backDescription },
        ) {
            Icon(
                imageVector = Icon.Caret.vector(),
                contentDescription = null,
            )
        }

        Column(
            modifier = Modifier.weight(1.0f)
        ) {
            if (model.sessionTypeLabel.isNotEmpty()) {
                CrossfadeText(
                    text = model.sessionTypeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textModifier = Modifier.fillMaxWidth(),
                )
                if (model.sessionSourceName.isNotEmpty()) {
                    CrossfadeText(
                        text = model.sessionSourceName,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textModifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        // Temporarily hidden — kept in the layout (invisible, non-interactive) so it holds its
        // slot and the title column stays centered. Restore visibility when the overflow returns.
        IconButton(
            onClick = { actionSink.sendAction(NowPlayingAction.PlayerSettingsClicked) },
            modifier = Modifier.alpha(0f).clearAndSetSemantics {},
            enabled = false,
        ) {
            Icon(
                imageVector = Icon.Overflow.vector(),
                contentDescription = null,
            )
        }
    }
}

@Composable
internal fun ColumnScope.ProgressSection(
    model: NowPlayingModel,
    actionSink: ActionSink,
) {
    var drag by remember { mutableStateOf<SeekDrag?>(null) }
    var pendingSeek by remember { mutableStateOf<PendingSeek?>(null) }

    // Hold the bar where the finger let go until the model reports the seek (or any position or
    // length change), so it never rewinds to the pre-drag position on the way there.
    val activePending = pendingSeek?.takeIf { it.matches(model.positionMs, model.lengthMs) }
    ClearStalePendingSeek(model.positionMs, model.lengthMs, pendingSeek) { pendingSeek = null }

    val target = progressTargetFor(model, drag, activePending)
    val playedFraction = remember { Animatable(target.targetFraction) }
    val cacheFraction = remember { Animatable(target.cacheFraction) }
    val motion = remember { ProgressMotion(target.shownLengthMs) }
    val sliderState = remember(target.maxValue) {
        val shownValue = Snapshot.withoutReadObservation {
            playedFraction.value * target.maxValue
        }
        SliderState(shownValue, trackRange = 0f..target.maxValue)
    }

    PlayedProgressAnimation(target, sliderState, playedFraction, motion, drag != null, model.isPlaying)
    CacheFractionAnimation(cacheFraction, target.cacheFraction, target.maxValue)
    ProgressSlider(
        model = model,
        sliderState = sliderState,
        cacheFraction = cacheFraction,
        onDragChanged = { drag = SeekDrag(drag?.lengthMs ?: model.lengthMs, it.toLong()) },
        onDragFinished = {
            val finished = drag
            val seekTarget = finished?.target(model.lengthMs)
            drag = null
            if (seekTarget != null) {
                pendingSeek = PendingSeek(seekTarget, model.positionMs, model.lengthMs)
                actionSink.sendAction(NowPlayingAction.SeekRequested(seekTarget))
            }
        },
    )
    ProgressLabels(target.elapsedMs, target.shownLengthMs)
}

/** The bar's current target geometry, derived from the model, an in-progress drag or a seek. */
private data class ProgressTarget(
    val shownLengthMs: Long,
    val maxValue: Float,
    val elapsedMs: Float,
    val displayTargetMs: Float,
    val targetFraction: Float,
    val cacheFraction: Float,
)

private fun progressTargetFor(
    model: NowPlayingModel,
    drag: SeekDrag?,
    pending: PendingSeek?,
): ProgressTarget {
    val shownLengthMs = drag?.lengthMs ?: model.lengthMs
    val maxValue = shownLengthMs.coerceAtLeast(1L).toFloat()
    // Unanimated: elapsed shows the drag position or the model's position.
    val elapsedMs = (drag?.positionMs ?: model.positionMs).toFloat().coerceIn(0f, maxValue)
    val targetPositionMs = when {
        drag != null -> drag.positionMs
        pending != null -> pending.positionMs
        else -> model.positionMs
    }
    val displayTargetMs = targetPositionMs.toFloat().coerceIn(0f, maxValue)
    return ProgressTarget(
        shownLengthMs = shownLengthMs,
        maxValue = maxValue,
        elapsedMs = elapsedMs,
        displayTargetMs = displayTargetMs,
        targetFraction = displayTargetMs / maxValue,
        cacheFraction = (model.cachedMs.toFloat() / maxValue).coerceIn(0f, 1f),
    )
}

@Composable
private fun ClearStalePendingSeek(
    positionMs: Long,
    lengthMs: Long,
    pending: PendingSeek?,
    onClear: () -> Unit,
) {
    LaunchedEffect(positionMs, lengthMs, pending) {
        if (pending != null && !pending.matches(positionMs, lengthMs)) onClear()
    }
}

@Composable
private fun PlayedProgressAnimation(
    target: ProgressTarget,
    sliderState: SliderState,
    playedFraction: Animatable<Float, *>,
    motion: ProgressMotion,
    dragging: Boolean,
    isPlaying: Boolean,
) {
    LaunchedEffect(
        sliderState,
        target.maxValue,
        target.shownLengthMs,
        target.displayTargetMs,
        dragging,
        target.targetFraction,
        isPlaying,
    ) {
        val previousWasDrag = motion.lastWasDrag
        val previousLengthMs = motion.lastLengthMs
        val lagMs = (target.targetFraction - playedFraction.value) * target.maxValue
        val ordinaryProgress = isOrdinaryProgress(
            isPlaying = isPlaying,
            lengthMs = target.shownLengthMs,
            previousLengthMs = previousLengthMs,
            lagMs = lagMs,
        )
        motion.lastLengthMs = target.shownLengthMs
        motion.lastWasDrag = dragging

        when {
            dragging -> {
                // The bar follows the finger directly, with no animation.
                playedFraction.snapTo(target.targetFraction)
                sliderState.value = target.displayTargetMs
            }

            // A drag whose track changed length under it lands on its release position under the
            // new length instead of animating from the old length's fraction.
            previousWasDrag && target.shownLengthMs != previousLengthMs -> {
                playedFraction.snapTo(target.targetFraction)
                sliderState.value = target.displayTargetMs
            }

            target.targetFraction == playedFraction.value -> {
                sliderState.value = target.displayTargetMs
            }

            else -> {
                playedFraction.animateTo(target.targetFraction, progressTween(ordinaryProgress)) {
                    sliderState.value = value * target.maxValue
                }
                sliderState.value = target.displayTargetMs
            }
        }
    }
}

private fun isOrdinaryProgress(
    isPlaying: Boolean,
    lengthMs: Long,
    previousLengthMs: Long,
    lagMs: Float,
): Boolean {
    if (!isPlaying || lengthMs != previousLengthMs) return false
    return lagMs in 0f..ORDINARY_PROGRESS_MAX_LAG_MS
}

private fun progressTween(ordinaryProgress: Boolean) = if (ordinaryProgress) {
    tween<Float>(PROGRESS_TWEEN_MS, easing = LinearEasing)
} else {
    tween<Float>(SHORT_TWEEN_MS)
}

@Composable
private fun CacheFractionAnimation(
    cacheFraction: Animatable<Float, *>,
    targetFraction: Float,
    maxValue: Float,
) {
    LaunchedEffect(targetFraction, maxValue) {
        if (targetFraction == cacheFraction.value) return@LaunchedEffect
        val spec = if (targetFraction < cacheFraction.value) {
            tween<Float>(SHORT_TWEEN_MS)
        } else {
            tween<Float>(PROGRESS_TWEEN_MS, easing = LinearEasing)
        }
        cacheFraction.animateTo(targetFraction, spec)
    }
}

@Composable
private fun ProgressSlider(
    model: NowPlayingModel,
    sliderState: SliderState,
    cacheFraction: Animatable<Float, *>,
    onDragChanged: (Float) -> Unit,
    onDragFinished: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Slider(
            state = sliderState,
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.secondary,
            ),
            onValueChange = onDragChanged,
            onValueChangeFinished = onDragFinished,
            enabled = model.lengthMs > 0L,
        )
        CacheFillIndicator(cacheFraction = cacheFraction)
    }
}

@Composable
private fun ProgressLabels(elapsedMs: Float, shownLengthMs: Long) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = formatMs(elapsedMs.toLong()),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.weight(1f))
        Text(
            text = formatMs(shownLengthMs),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Remembers the length and drag state last shown, to tell ordinary progress from a jump. */
private class ProgressMotion(lengthMs: Long) {
    var lastLengthMs: Long = lengthMs
    var lastWasDrag: Boolean = false
}

/** A just-released seek, held on the bar until the model's position or length changes. */
private data class PendingSeek(
    val positionMs: Long,
    val modelPositionMs: Long,
    val modelLengthMs: Long,
) {
    fun matches(positionMs: Long, lengthMs: Long): Boolean =
        modelPositionMs == positionMs && modelLengthMs == lengthMs
}

/**
 * Thin secondary track below the seek slider showing how much of the active track is rendered
 * to the local cache and instantly readable. Horizontally padded by the slider's thumb radius
 * (~10dp in Material3) so its endpoints sit under the same x-range the active slider track uses.
 * The animated fraction is read in the layout phase, never in composition.
 */
@Composable
private fun CacheFillIndicator(cacheFraction: Animatable<Float, *>) {
    val fillColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.80f)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 2.dp)
            .height(CacheBarHeight)
            .clip(RoundedCornerShape(CacheBarHeight / 2))
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .layout { measurable, constraints ->
                    val width = (constraints.maxWidth * cacheFraction.value.coerceIn(0f, 1f))
                        .roundToInt()
                        .coerceIn(constraints.minWidth, constraints.maxWidth)
                    val placeable = measurable.measure(
                        constraints.copy(minWidth = width, maxWidth = width),
                    )
                    layout(placeable.width, placeable.height) {
                        placeable.place(0, 0)
                    }
                }
                .background(fillColor),
        )
    }
}

@Composable
internal fun ColumnScope.TransportRow(
    model: NowPlayingModel,
    actionSink: ActionSink,
    setlistPinned: Boolean = false,
) {
    val accentTint = MaterialTheme.colorScheme.primary
    val mutedTint = MaterialTheme.colorScheme.onSurfaceVariant

    Row(
        modifier = Modifier
            .height(72.dp)
            .fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The leftmost transport slot toggles the inline setlist — except in the wide layout, where
        // the setlist is already pinned as its own panel, so the toggle would be redundant. There we
        // surface the current track's favorite toggle instead (a duplicate of the CONTROLS row).
        if (setlistPinned) {
            TransportIconButton(
                icon = if (model.isTrackFavorite) Icon.FavoriteFilled else Icon.FavoriteEmpty,
                action = NowPlayingAction.AddToFavoritesClicked,
                actionSink = actionSink,
                size = TransportToggleSize,
                contentDescription = model.favoriteLabel,
                // Accent the button while the track is favorited, muted otherwise — same on/off
                // colouring the CONTROLS rows use for their active state.
                tint = if (model.isTrackFavorite) accentTint else mutedTint,
                modifier = Modifier.testTag(NOW_PLAYING_FAVORITES_BUTTON_TAG),
            )
        } else {
            val setlistDescription = if (model.setlistVisible) {
                ChipboxStringId.ACCY_CDESC_HIDE_SETLIST.text()
            } else {
                ChipboxStringId.ACCY_CDESC_SHOW_SETLIST.text()
            }
            TransportIconButton(
                icon = Icon.QueueMusic,
                action = NowPlayingAction.SetlistClicked,
                actionSink = actionSink,
                size = TransportToggleSize,
                contentDescription = setlistDescription,
                tint = mutedTint,
                modifier = Modifier.testTag(NOW_PLAYING_SETLIST_BUTTON_TAG),
            )
        }

        Spacer(modifier = Modifier.size(8.dp))

        TransportIconButton(
            icon = Icon.SkipPrevious,
            action = NowPlayingAction.SkipBackClicked,
            actionSink = actionSink,
            size = TransportSkipSize,
            contentDescription = ChipboxStringId.ACCY_CDESC_PREVIOUS_TRACK.text(),
        )

        Spacer(modifier = Modifier.size(16.dp))

        val isError = model.errorMessage != null
        val playPauseDescription = playPauseContentDescription(model.isPlaying)
        Box(modifier = Modifier.size(TransportPlayPauseSize)) {
            IconButton(
                onClick = { actionSink.sendAction(NowPlayingAction.PlayPauseClicked) },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(NOW_PLAYING_PLAY_PAUSE_BUTTON_TAG)
                    .semantics { contentDescription = playPauseDescription },
            ) {
                if (model.isBuffering) {
                    // Speaker is silent while the generator fills buffers. Swap the play/pause
                    // icon for a spinner so the wait reads as loading — the button still pauses
                    // on tap.
                    CircularProgressIndicator(
                        color = accentTint,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp),
                    )
                } else {
                    Icon(
                        imageVector = when {
                            isError -> Icon.Warning.vector()
                            model.isPlaying -> Icon.Pause.vector()
                            else -> Icon.Play.vector()
                        },
                        contentDescription = null,
                        tint = if (isError) MaterialTheme.colorScheme.error else accentTint,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.size(16.dp))

        TransportIconButton(
            icon = Icon.SkipNext,
            action = NowPlayingAction.SkipForwardClicked,
            actionSink = actionSink,
            size = TransportSkipSize,
            contentDescription = ChipboxStringId.ACCY_CDESC_NEXT_TRACK.text(),
            enabled = model.canSkipForward,
        )

        Spacer(modifier = Modifier.size(8.dp))

        // Where the repeat toggle used to live: opens the CONTROLS context menu (which now hosts
        // both the repeat and shuffle toggles).
        TransportIconButton(
            icon = Icon.Overflow,
            action = NowPlayingAction.MenuClicked,
            actionSink = actionSink,
            size = TransportToggleSize,
            contentDescription = ChipboxStringId.ACCY_CDESC_MORE_OPTIONS.text(),
            tint = mutedTint,
            modifier = Modifier.testTag(NOW_PLAYING_MENU_BUTTON_TAG),
        )
    }
}

/** A text-less transport button: a sized [IconButton] whose [icon] dispatches [action] on tap. */
@Composable
private fun TransportIconButton(
    icon: Icon,
    action: NowPlayingAction,
    actionSink: ActionSink,
    size: Dp,
    contentDescription: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalContentColor.current,
) {
    IconButton(
        onClick = { actionSink.sendAction(action) },
        enabled = enabled,
        modifier = modifier
            .size(size)
            .semantics { this.contentDescription = contentDescription },
    ) {
        Icon(
            imageVector = icon.vector(),
            contentDescription = null,
            tint = tint,
            modifier = Modifier
                .fillMaxSize()
                .padding(8.dp),
        )
    }
}

private fun formatMs(ms: Long): String = formatClock(ms.milliseconds, ClockHours.Never)
