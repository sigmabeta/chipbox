package net.sigmabeta.chipbox.common.playerstatus.api

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.zacsweers.metrox.viewmodel.metroViewModel
import net.sigmabeta.sage.ui.composables.subs.CrossfadeImage
import net.sigmabeta.chipbox.common.ui.components.api.playPauseContentDescription
import net.sigmabeta.sage.ui.Icon as SageIcon
import net.sigmabeta.sage.ui.vector

private val COMPACT_WIDTH_BREAKPOINT = 480.dp
private val HORIZONTAL_MARGIN = 8.dp
private val VERTICAL_MARGIN = 16.dp
private val MAX_WIDTH = 400.dp
private val CONTAINER_HEIGHT = 72.dp
private val CARD_SHAPE_RADIUS = 12.dp
private val CARD_SHADOW_ELEVATION = 6.dp
private const val SCRIM_ALPHA = 0.4f
private const val TEXT_SHADOW_ALPHA = 1f
private val TEXT_SHADOW_OFFSET_Y = 2.dp
private val TEXT_SHADOW_BLUR = 4.dp
private const val ANIM_DURATION_MS = 300

/**
 * Height the PlayerStatus measures while shown — card height plus its top and bottom margins, the
 * same height the shell's bottom-overlay slot measures. Callers that reserve list space in one step,
 * instead of following the slot's animated measurement, use this as the target.
 */
val PlayerStatusReservedHeight: Dp = CONTAINER_HEIGHT + VERTICAL_MARGIN * 2

/**
 * Test tag for the mini-player's play/pause control, so UI tests can target it via the semantics
 * click action — unlike matching by the track title/artist it shares with other surfaces.
 */
const val PLAYER_STATUS_PLAY_PAUSE_TAG: String = "PlayerStatusPlayPause"

/** Test tag for the mini-player's card, so UI tests can read where the bar sits on screen. */
const val PLAYER_STATUS_TAG: String = "PlayerStatus"

@Composable
fun PlayerStatus(
    modifier: Modifier = Modifier,
    onVisibleChange: (Boolean) -> Unit = {},
    onClick: () -> Unit = {},
    viewModel: PlayerStatusViewModel = metroViewModel(),
) {
    // Kept as a State and read in parts (see [select]): each part of the card reads only what it
    // shows, so a playback-state change such as buffering → playing recomposes just the
    // play/pause control rather than this composable and the whole card.
    val state = viewModel.state.collectAsState()
    val visible by state.select { it.visible }

    LaunchedEffect(visible) {
        onVisibleChange(visible)
    }

    // BoxWithConstraints replaces `LocalConfiguration.current.screenWidthDp` (Android-only);
    // gives us the layout's max width in dp on every target the Voyager scaffold runs on.
    BoxWithConstraints(modifier = modifier) {
        val widthModifier = if (maxWidth >= COMPACT_WIDTH_BREAKPOINT) {
            Modifier.widthIn(max = MAX_WIDTH)
        } else {
            Modifier.fillMaxWidth()
        }

        // The margins sit inside the animated content, so a hidden bar measures zero height: the
        // shell reserves list space from the overlay's measured height. The slide moves the card by
        // one and a half card heights, margins excluded.
        val verticalMarginsPx = with(LocalDensity.current) { (VERTICAL_MARGIN * 2).roundToPx() }
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(
                animationSpec = tween(ANIM_DURATION_MS),
                initialOffsetY = { (it - verticalMarginsPx) * 3 / 2 },
            ),
            exit = slideOutVertically(
                animationSpec = tween(ANIM_DURATION_MS),
                targetOffsetY = { (it - verticalMarginsPx) * 3 / 2 },
            ),
            modifier = widthModifier,
        ) {
            PlayerStatusCard(
                state = state,
                onPlayPauseClicked = {
                    viewModel.sendAction(PlayerStatusAction.PlayPauseClicked)
                },
                onClick = {
                    // Log the intent through the VM, then let the host navigate.
                    viewModel.sendAction(PlayerStatusAction.CardClicked)
                    onClick()
                },
                modifier = Modifier.padding(horizontal = HORIZONTAL_MARGIN, vertical = VERTICAL_MARGIN),
            )
        }
    }
}

/**
 * One part of the mini player's state, as a State that changes only when that part does. A
 * composable reading it is recomposed for a change to that part, not for any change to the state.
 */
@Composable
private fun <T> State<PlayerStatusState>.select(part: (PlayerStatusState) -> T): State<T> =
    remember(this) { derivedStateOf(structuralEqualityPolicy()) { part(value) } }

@Suppress("LongMethod")
@Composable
private fun PlayerStatusCard(
    state: State<PlayerStatusState>,
    onPlayPauseClicked: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val targetArtwork by state.select { it.artwork }
    var imageLoaded by remember(targetArtwork.info) { mutableStateOf(false) }

    // Passed down as States and read where they are drawn, so their frames recompose the texts
    // and the control, not the card.
    val foregroundColor = animateColorAsState(
        targetValue = if (imageLoaded) {
            Color.White
        } else {
            MaterialTheme.colorScheme.primary
        },
        label = "PlayerStatus.foregroundColor",
    )

    val shadowAlpha = animateFloatAsState(
        targetValue = if (imageLoaded) TEXT_SHADOW_ALPHA else 0f,
        label = "PlayerStatus.textShadowAlpha",
    )

    Surface(
        shape = RoundedCornerShape(CARD_SHAPE_RADIUS),
        tonalElevation = 3.dp,
        shadowElevation = CARD_SHADOW_ELEVATION,
        modifier = modifier
            .testTag(PLAYER_STATUS_TAG)
            .fillMaxWidth()
            .height(CONTAINER_HEIGHT)
            .clickable(onClick = onClick),
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // Crossfade keyed on the artwork so the outgoing artwork (and its scrim) keeps
            // rendering during the fade-out — without this, removing the if-gate's subtree on
            // the same frame as `info` going null produces a hard cut.
            Crossfade(
                targetState = targetArtwork,
                modifier = Modifier.fillMaxSize(),
                label = "PlayerStatus.artwork",
            ) { artwork ->
                if (artwork.info != null) {
                    // Local to this branch so the scrim stays visible while the branch fades
                    // out. The outer `imageLoaded` is reset on every artwork change to drive
                    // text-color animation off of the target (not the displayed) image.
                    var branchImageLoaded by remember { mutableStateOf(false) }
                    Box(modifier = Modifier.fillMaxSize()) {
                        CrossfadeImage(
                            sourceInfo = artwork,
                            imagePlaceholder = SageIcon.MusicNote,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            onImageLoadedChange = {
                                branchImageLoaded = it
                                imageLoaded = it
                            },
                        )
                        if (branchImageLoaded) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Color.Black.copy(alpha = SCRIM_ALPHA)
                                    ),
                            )
                        }
                    }
                }
            }

            Row(modifier = Modifier.fillMaxSize()) {
                PlayerStatusCardInfo(
                    state = state,
                    foregroundColor = foregroundColor,
                    shadowAlpha = shadowAlpha,
                    modifier = Modifier
                        .weight(1f)
                        .align(Alignment.CenterVertically)
                        .padding(horizontal = 12.dp),
                )

                PlayerStatusPlayPause(
                    state = state,
                    foregroundColor = foregroundColor,
                    onClick = onPlayPauseClicked,
                )
            }
        }
    }
}

@Composable
private fun PlayerStatusCardInfo(
    state: State<PlayerStatusState>,
    foregroundColor: State<Color>,
    shadowAlpha: State<Float>,
    modifier: Modifier = Modifier,
) {
    val title by state.select { it.title }
    val artistsCaption by state.select { it.artistsCaption }
    val density = LocalDensity.current
    val textShadow = Shadow(
        color = Color.Black.copy(alpha = shadowAlpha.value),
        offset = Offset(0f, with(density) { TEXT_SHADOW_OFFSET_Y.toPx() }),
        blurRadius = with(density) { TEXT_SHADOW_BLUR.toPx() },
    )

    PlayerStatusInfo(
        name = title,
        caption = artistsCaption,
        textColor = foregroundColor.value,
        textShadow = textShadow,
        modifier = modifier,
    )
}

@Composable
private fun PlayerStatusPlayPause(
    state: State<PlayerStatusState>,
    foregroundColor: State<Color>,
    onClick: () -> Unit,
) {
    val isPlaying by state.select { it.isPlaying }
    val isBuffering by state.select { it.isBuffering }
    val isError by state.select { it.isError }
    val playPauseDescription = playPauseContentDescription(isPlaying)

    IconButton(
        onClick = onClick,
        modifier = Modifier
            .fillMaxHeight()
            .aspectRatio(1f)
            .testTag(PLAYER_STATUS_PLAY_PAUSE_TAG)
            .semantics { contentDescription = playPauseDescription },
    ) {
        if (isBuffering) {
            // Speaker is silent while buffers fill; show a spinner instead of
            // play/pause so the wait reads as loading. The button still pauses on
            // tap. Mirrors the Now Playing transport treatment.
            CircularProgressIndicator(
                color = foregroundColor.value,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
            )
        } else {
            Icon(
                imageVector = when {
                    isError -> SageIcon.Warning.vector()
                    isPlaying -> SageIcon.Pause.vector()
                    else -> SageIcon.Play.vector()
                },
                contentDescription = null,
                tint = if (isError) {
                    MaterialTheme.colorScheme.error
                } else {
                    foregroundColor.value
                },
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
            )
        }
    }
}
