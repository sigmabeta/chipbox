package net.sigmabeta.chipbox.features.componentlibrary.real

import kotlinx.collections.immutable.persistentListOf
import net.sigmabeta.chipbox.common.ui.components.api.NowPlayingHomeCardListModel
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.images.SourceInfo
import net.sigmabeta.sage.library.scan.LibraryScanChangeKind
import net.sigmabeta.sage.library.screens.ScanCardCount
import net.sigmabeta.sage.library.screens.ScanCardLine
import net.sigmabeta.sage.library.screens.ScanCardStatus
import net.sigmabeta.sage.library.screens.ScanEntryListModel
import net.sigmabeta.sage.library.screens.ScanStatusCardListModel
import net.sigmabeta.sage.ui.Icon
import net.sigmabeta.sage.ui.componentlibrary.componentLibraryExtraId

/**
 * Chipbox's own cards for the gallery's "App rows" section: the Home now-playing card (playing,
 * paused, buffering, error) and the scan-status card (scanning, complete, failed). Text is plain
 * English: this is a debug-only surface. Artwork is a synthetic [SourceInfo]; the host forces preview
 * art. Every id comes from [componentLibraryExtraId], which can't collide with the catalog's.
 */
fun chipboxSampleCards(): List<ListModel> = nowPlayingCards() + scanStatusCards()

private fun nowPlayingCards(): List<ListModel> = listOf(
    nowPlaying(index = 0, title = "Playing", isPlaying = true, progress = 0.4f),
    nowPlaying(index = 1, title = "Paused", progress = 0.75f),
    nowPlaying(index = 2, title = "Buffering", isBuffering = true),
    nowPlaying(index = 3, title = "Error", isError = true),
)

private fun nowPlaying(
    index: Int,
    title: String,
    isPlaying: Boolean = false,
    isBuffering: Boolean = false,
    isError: Boolean = false,
    progress: Float = 0f,
) = NowPlayingHomeCardListModel(
    title = title,
    artistsCaption = "Howard Drossin, Brad Buxer",
    artwork = SourceInfo("component-library/now-playing/$index"),
    isPlaying = isPlaying,
    isBuffering = isBuffering,
    isError = isError,
    progressFraction = progress,
    clickAction = SageAction.Noop,
    playPauseAction = SageAction.Noop,
    appearAction = SageAction.Noop,
    disappearAction = SageAction.Noop,
    dataId = componentLibraryExtraId(NOW_PLAYING_BASE + index),
)

private fun scanStatusCards(): List<ListModel> = listOf(
    ScanStatusCardListModel(
        status = ScanCardStatus.SCANNING,
        title = "Scanning library",
        line = ScanCardLine.Reading(folder = "Sonic the Hedgehog", file = "robotnik_theme.spc"),
        entries = persistentListOf(changedGame(0, "Green Hill Zone", newest = true)),
        dataId = componentLibraryExtraId(SCAN_STATUS_BASE),
    ),
    ScanStatusCardListModel(
        status = ScanCardStatus.COMPLETE,
        title = "Scan complete",
        line = ScanCardLine.Counts(persistentListOf(ScanCardCount("12", "Tracks found"))),
        entries = persistentListOf(changedGame(1, "Green Hill Zone")),
        dismissAction = SageAction.Noop,
        dataId = componentLibraryExtraId(SCAN_STATUS_BASE + 1),
    ),
    ScanStatusCardListModel(
        status = ScanCardStatus.FAILED,
        title = "Scan failed",
        line = ScanCardLine.Message("Couldn't read bad-folder/track.spc."),
        dismissAction = SageAction.Noop,
        dataId = componentLibraryExtraId(SCAN_STATUS_BASE + 2),
    ),
)

private fun changedGame(index: Int, name: String, newest: Boolean = false) = ScanEntryListModel(
    dataId = componentLibraryExtraId(SCAN_ROW_BASE + index),
    name = name,
    caption = "Added · 12 tracks",
    kind = LibraryScanChangeKind.ADDED,
    kindLabel = "Added",
    sourceInfo = SourceInfo("component-library/scan-entry/$index"),
    imagePlaceholder = Icon.Album,
    newest = newest,
)

private const val NOW_PLAYING_BASE = 0
private const val SCAN_STATUS_BASE = 10
private const val SCAN_ROW_BASE = 20
