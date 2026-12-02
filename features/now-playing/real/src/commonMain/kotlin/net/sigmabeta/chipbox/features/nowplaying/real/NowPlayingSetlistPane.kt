package net.sigmabeta.chipbox.features.nowplaying.real

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.flow.collect
import net.sigmabeta.sage.ui.composables.DraggableListItem
import net.sigmabeta.sage.ui.composables.IconNameListItem
import net.sigmabeta.sage.ui.composables.NameCaptionValueListItem
import net.sigmabeta.sage.ui.composables.SwipeToRemoveBox
import net.sigmabeta.sage.ui.list.ReorderableColumn
import net.sigmabeta.sage.ui.list.rememberReorderableListState
import net.sigmabeta.sage.appcomm.ActionSink
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.components.NameCaptionValueListModel
import net.sigmabeta.sage.ui.Icon

// Don't yank the viewport to the playing track if the user touched the list this recently; assume
// they're browsing the queue and leave them where they are.
private val USER_SCROLL_GRACE = 5.seconds

// Rows of lead-in to keep above the playing track, so it lands as the 3rd visible row rather than
// pinned to the very top (clamped near the start of the list, where there's no room above).
private const val PLAYING_ROW_LEAD_IN = 2

/**
 * The current play queue rendered in place of the whole [InfoContainer] — the setlist button toggles
 * this swap at the column level, a peer of InfoContainer (which keeps its own TrackInfo↔ContextMenu
 * swap internally). A bounded, scrollable, drag-to-reorder panel built on sage's [ReorderableColumn]
 * and [SwipeToRemoveBox], with [DraggableListItem] (the handle) and [NameCaptionValueListItem] (the
 * row) — the same pieces the standalone setlist screen uses.
 *
 * On drop it emits [SageAction.Reorder]; the VM owns the canonical order. A row swiped away emits
 * [NowPlayingAction.SetlistTrackRemoved]; the playing row can be reordered but not removed.
 */
@Composable
internal fun NowPlayingSetlist(
    model: NowPlayingModel,
    actionSink: ActionSink,
    listState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    // The optional add-to-playlist header is a non-reorderable row ahead of the setlist rows; the
    // state subtracts it from the list's own indices. listState is hoisted by the caller so scroll
    // position survives the pane moving between layouts.
    val headerCount = if (model.canAddSetlistToPlaylist) 1 else 0
    val reorderState = rememberReorderableListState(
        source = model.setlist,
        onReorder = { from, to -> actionSink.sendAction(SageAction.Reorder(from, to)) },
        listState = listState,
        leadingItemCount = headerCount,
    )
    val items = reorderState.items

    // Wall-time of the user's most recent touch on the list. Updated from the list's own interaction
    // stream (drags/presses) so programmatic auto-scrolls below never count as "the user scrolled".
    var lastUserScroll by remember { mutableStateOf<TimeSource.Monotonic.ValueTimeMark?>(null) }
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start, is DragInteraction.Stop, is DragInteraction.Cancel,
                is PressInteraction.Press, is PressInteraction.Release, is PressInteraction.Cancel ->
                    lastUserScroll = TimeSource.Monotonic.markNow()
            }
        }
    }

    // Whenever the playing track changes, scroll it to the 3rd visible row. Keyed on the active
    // row's slot id so reorders (which move it but don't change which slot plays) don't scroll.
    val activeSlotId = model.setlist.firstOrNull { it.active }?.dataId
    LaunchedEffect(activeSlotId) {
        if (activeSlotId == null) return@LaunchedEffect

        // Defer to a user who's actively browsing the queue.
        val mark = lastUserScroll
        if (mark != null && mark.elapsedNow() < USER_SCROLL_GRACE) return@LaunchedEffect

        val activeIndex = items.indexOfFirst { it.active }
        if (activeIndex < 0) return@LaunchedEffect
        // The optional add-to-playlist header is item 0 when present, shifting every row down one.
        val targetIndex = activeIndex + if (model.canAddSetlistToPlaylist) 1 else 0
        // Scroll the row two slots below the top so the playing track reads as the 3rd visible row.
        val desiredTop = (targetIndex - PLAYING_ROW_LEAD_IN).coerceAtLeast(0)

        // Already parked there → nothing to do.
        if (listState.firstVisibleItemIndex == desiredTop && listState.firstVisibleItemScrollOffset == 0) {
            return@LaunchedEffect
        }

        // Snap rather than animate: an animated scroll fights the reorderable list's own scroll
        // handling and produces a one-off settle-bounce of the whole list.
        listState.scrollToItem(desiredTop)
    }

    ReorderableColumn(
        state = reorderState,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        modifier = modifier
            .widthIn(min = NowPlayingPanelMinWidth, max = NowPlayingPanelMaxWidth)
            .clip(RoundedCornerShape(NowPlayingPanelCornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainer),
        // A non-reorderable header row to capture the whole setlist into a playlist. Hidden for the
        // All Tracks session (and an empty queue) — see [NowPlayingModel.canAddSetlistToPlaylist].
        leadingContent = {
            if (model.canAddSetlistToPlaylist) {
                item(key = "setlist-add-to-playlist", contentType = "setlist-add-to-playlist") {
                    IconNameListItem(
                        name = model.setlistAddToPlaylistLabel,
                        icon = Icon.QueueMusic,
                        clickAction = NowPlayingAction.AddSetlistToPlaylistClicked,
                        active = false,
                        actionSink = actionSink,
                        modifier = Modifier.testTag(NOW_PLAYING_SETLIST_ADD_PLAYLIST_TAG),
                        padding = NowPlayingRowPadding,
                    )
                }
            }
        },
    ) { row, _, dragHandle ->
        if (row.active) {
            // The playing track can be reordered but not removed.
            SetlistRow(row, dragHandle, actionSink)
        } else {
            SwipeToRemoveBox(
                onRemove = { actionSink.sendAction(NowPlayingAction.SetlistTrackRemoved(row.dataId)) },
                backgroundColor = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                SetlistRow(row, dragHandle, actionSink)
            }
        }
    }
}

/** A single setlist row: the track info plus the reorder handle ([dragHandle]). */
@Composable
private fun SetlistRow(
    row: NameCaptionValueListModel,
    dragHandle: Modifier,
    actionSink: ActionSink,
) {
    DraggableListItem(dragHandle = dragHandle, modifier = Modifier) {
        NameCaptionValueListItem(
            model = row,
            actionSink = actionSink,
            modifier = Modifier,
            padding = NowPlayingRowPadding,
        )
    }
}
