package net.sigmabeta.chipbox.uitest

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metrox.viewmodel.MetroViewModelFactory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.common.appui.api.ChipboxAppUi
import net.sigmabeta.chipbox.common.appui.api.toShellTarget
import net.sigmabeta.chipbox.common.playerstatus.api.PLAYER_STATUS_TAG
import net.sigmabeta.chipbox.common.ui.components.api.ProvideChipboxText
import net.sigmabeta.chipbox.features.nowplaying.real.NowPlayingState
import net.sigmabeta.chipbox.features.nowplaying.real.NowPlayingViewModel
import net.sigmabeta.chipbox.models.Artist
import net.sigmabeta.chipbox.models.Game
import net.sigmabeta.chipbox.models.Track
import net.sigmabeta.chipbox.player.common.PlaybackError
import net.sigmabeta.chipbox.player.common.PlaybackErrorReason
import net.sigmabeta.chipbox.player.common.Session
import net.sigmabeta.chipbox.player.director.ChipboxPlaybackState
import net.sigmabeta.chipbox.player.director.PlayerErrorEvent
import net.sigmabeta.chipbox.player.director.PlayerState
import net.sigmabeta.chipbox.player.director.SessionRequest
import net.sigmabeta.chipbox.repository.Data
import net.sigmabeta.chipbox.repository.RawGame
import net.sigmabeta.chipbox.repository.RawTrack
import net.sigmabeta.chipbox.scanner.fake.CountingScanner
import net.sigmabeta.chipbox.scanner.state.ScannerEvent
import net.sigmabeta.chipbox.scanner.state.ScannerState
import net.sigmabeta.chipbox.uitest.harness.createTestAppGraph
import net.sigmabeta.chipbox.webroutes.ChipboxDeepLink
import net.sigmabeta.chipbox.webroutes.ChipboxTarget
import net.sigmabeta.chipbox.webroutes.RouteUrl
import net.sigmabeta.chipbox.webroutes.allowsNavigation
import net.sigmabeta.sage.components.ListModel
import net.sigmabeta.sage.components.NameCaptionCheckboxListModel
import net.sigmabeta.sage.logging.Hatchet
import net.sigmabeta.sage.telemetry.ScreenViewRecorder
import net.sigmabeta.sage.testing.uitest.SageUiTest
import net.sigmabeta.sage.testing.uitest.UiTestConfig
import net.sigmabeta.sage.testing.uitest.runSageUiTest
import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.tabshell.MutableShellDeepLinkSource
import net.sigmabeta.sage.viewmodel.factory.SageMetroViewModelFactory
import org.junit.Assume
import kotlin.reflect.KClass
import kotlin.time.TimeSource

/**
 * Entry point for the Chipbox UI test DSL. Hosts the real `ChipboxAppUi` shell over the fake
 * [net.sigmabeta.chipbox.uitest.harness.TestAppGraph] (pre-populated with a deterministic random
 * library) and exposes the verbs a test scripts against:
 *
 * ```
 * runChipboxUiTest {
 *     startAtScreen(GameDetail(gameId("Iron Quest")))
 *     assertTitle("Iron Quest")
 * }
 * ```
 *
 * The specs live in `src/jvmTest` (so Android Studio shows + runs them) and are mirrored onto
 * `androidDeviceTest`, so the same scripts run on the desktop JVM and on-device. See
 * arch-docs/architecture/ui-test-dsl.md.
 *
 * On any failure inside [block], the harness dumps a screenshot + semantics tree of the live scene
 * (paths logged) before rethrowing — see [runSageUiTest].
 *
 * Pass `-Pchipbox.uitest.actionDelayMs=1500` to insert a real 1.5s pause before each click verb and
 * before the test ends, so the actions are observable on-device (`connectedAndroidDeviceTest`).
 * Omitted or zero → no delay.
 */
@OptIn(ExperimentalTestApi::class)
fun runChipboxUiTest(
    deepLink: String? = null,
    block: ChipboxUiTest.() -> Unit,
) = runSageUiTest(
    config = UiTestConfig.fromPlatform(propertyPrefix = "chipbox.uitest"),
    create = { ChipboxUiTest(it, deepLink) },
    block = block,
)

/** The tab labels (strings-appui.xml), shown on the bottom bar or the rail. */
internal val TAB_LABELS = listOf("Home", "Library", "Search")

/** Matches the navigation item (bottom bar or rail) for the tab labelled [label]. */
internal fun tabNode(label: String): SemanticsMatcher =
    hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

@OptIn(ExperimentalTestApi::class)
class ChipboxUiTest internal constructor(
    compose: ComposeUiTest,
    initialDeepLink: String? = null,
) : SageUiTest(compose) {
    private val graph = createTestAppGraph()
    private val deepLinks = MutableShellDeepLinkSource(
        initialDeepLink?.let { ChipboxDeepLink.targetFor(it)?.toShellTarget() },
    )
    private val navigations = mutableListOf<Any>()

    init {
        graph.uiTestSetUps.forEach { it.run() }
    }

    override val hatchet: Hatchet get() = graph.hatchet

    private var nowPlaying: NowPlayingViewModel? = null

    /** The test graph's factory, except that it keeps the Now Playing view model for [awaitNowPlaying]. */
    override val viewModelFactory: MetroViewModelFactory = SageMetroViewModelFactory(
        viewModelProviders = graph.viewModelProviders + (
            NowPlayingViewModel::class to {
                graph.viewModelProviders.getValue(NowPlayingViewModel::class)()
                    .also { nowPlaying = it as NowPlayingViewModel }
            }
        ),
        assistedFactoryProviders = graph.assistedFactoryProviders,
        manualAssistedFactoryProviders = graph.manualAssistedFactoryProviders,
    )

    /** The running Compose test, for device-only specs that measure the scene's semantics bounds. */
    internal val composeTest: ComposeUiTest get() = compose

    /** The real shell, on the Home tab, over the test graph. */
    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    override fun Content() {
        // A mouse click in the test scene focuses the clicked row; as the outgoing screen slides
        // away, the row's changed bounds make its ContentInViewNode scroll the old screen, which
        // collapses the shared top bar over the arriving screen. Bring-into-view scrolling is not
        // part of what these specs exercise, so keep it from moving the content.
        CompositionLocalProvider(LocalBringIntoViewSpec provides NoScrollBringIntoViewSpec) {
            val showListItemOverlay by graph.listItemOverlayProvider.showListItemOverlayFlow.collectAsState()
            ProvideChipboxText(
                stringProvider = graph.stringProvider,
                showListItemDebugOverlay = showListItemOverlay,
            ) {
                ChipboxAppUi(
                    onOpenUrl = {},
                    onCopyToClipboard = { _, _ -> },
                    deepLinks = deepLinks,
                    onNavigate = { navigations += it },
                )
            }
        }
    }

    override fun onHosted() = awaitScanStatusSubscription()

    /**
     * Block until the Home scan-status card's collectors are actually subscribed to the scanner.
     *
     * [HomeViewModel] launches a `module.state().collect {}` for every module at construction
     * (the scan-status card included, even while hidden), but that `viewModelScope.launch` is
     * dispatched and can still be pending when [launchShell]'s `waitForIdle` returns. The scanner's
     * state/event streams are `replay = 1` / `DROP_OLDEST` and `onStart`-replay only the *last*
     * event, so a scan event driven before the collector attaches is lost — a folder heartbeat
     * pushed just before a file one can never be recovered. That loss is one of the two races behind
     * the intermittent scan-status spec failures (the other — cross-flow ordering — is handled by
     * [driveScan]). Waiting for a live subscription here closes it. Harmless for non-scan specs:
     * Home always hosts the (hidden) card, so the subscription always materialises.
     */
    private fun awaitScanStatusSubscription() {
        compose.waitUntil(timeoutMillis = LOAD_TIMEOUT_MS) {
            graph.countingScanner.stateSubscribers.value > 0 &&
                graph.countingScanner.eventSubscribers.value > 0
        }
    }

    /** The id of the artist named [name] in the library (e.g. to assert a navigation target). */
    fun artistId(name: String): Long = runBlocking {
        withTimeout(LOAD_TIMEOUT_MS) {
            val data = graph.memoryRepository
                .getAllArtists(withTracks = false, withGames = false)
                .first { it is Data.Succeeded }
            @Suppress("UNCHECKED_CAST")
            (data as Data.Succeeded<List<Artist>>).data.first { it.name == name }.id
        }
    }

    /** The id of the game titled [title] in the pre-populated library — to drive to a specific known
     *  game without seeding one. */
    fun gameId(title: String): Long = runBlocking {
        withTimeout(LOAD_TIMEOUT_MS) {
            val data = graph.memoryRepository
                .getAllGames(withTracks = false, withArtists = false)
                .first { it is Data.Succeeded }
            @Suppress("UNCHECKED_CAST")
            (data as Data.Succeeded<List<Game>>).data.first { it.title == title }.id
        }
    }

    /** The id of the track titled [title] in the pre-populated library (e.g. to favorite it). */
    fun trackId(title: String): Long = runBlocking {
        withTimeout(LOAD_TIMEOUT_MS) {
            val data = graph.memoryRepository
                .getAllTracks(withGame = false, withArtists = false)
                .first { it is Data.Succeeded }
            @Suppress("UNCHECKED_CAST")
            (data as Data.Succeeded<List<Track>>).data.first { it.title == title }.id
        }
    }

    /**
     * A snapshot of the library's tracks — exactly what the screens see (the fake repository latches
     * its track list on first read, so tracks `seedGame`'d after the shell launches won't appear here;
     * pick from these existing tracks to seed a playlist/favorites with real, renderable content).
     */
    fun libraryTracks(): List<Track> = runBlocking {
        withTimeout(LOAD_TIMEOUT_MS) {
            val data = graph.memoryRepository
                .getAllTracks(withGame = true, withArtists = false)
                .first { it is Data.Succeeded }
            @Suppress("UNCHECKED_CAST")
            (data as Data.Succeeded<List<Track>>).data
        }
    }

    /** Mark the library track with [id] as a favorite, before opening a screen that reads favorites. */
    fun favoriteTrack(id: Long) = runBlocking { graph.fakeFavoritesRepository.setTrackFavorite(id, true) }

    /** Mark the library game with [id] as a favorite. */
    fun favoriteGame(id: Long) = runBlocking { graph.fakeFavoritesRepository.setGameFavorite(id, true) }

    /** Mark the library artist with [id] as a favorite. */
    fun favoriteArtist(id: Long) = runBlocking { graph.fakeFavoritesRepository.setArtistFavorite(id, true) }

    /** Whether the track with [id] is currently favorited — to assert a toggle took effect. */
    fun isTrackFavorited(id: Long): Boolean = runBlocking { graph.fakeFavoritesRepository.isTrackFavorite(id).first() }

    /** The Settings → Privacy choice as the (fake) consent store holds it, re-read after the UI wrote it. */
    fun storedTelemetryConsent(): Boolean = graph.fakeTelemetryConsent.stored

    /**
     * The destinations the shell has recorded a `screen_view` for, in order. Waits first, because a
     * screen counts only once it has stayed on display for a moment.
     */
    fun recordedScreenViews(): List<Any> {
        val asked = TimeSource.Monotonic.markNow()
        compose.waitUntil(timeoutMillis = LOAD_TIMEOUT_MS) { asked.elapsedNow() >= SCREEN_SETTLED }
        return graph.fakeTelemetry.screenViews
    }

    /**
     * Asserts the captioned checkbox row reading [name] is shown [checked], by the state it
     * announces to accessibility services (the row, not its inner checkbox, carries it).
     */
    fun assertCheckboxRow(name: String, checked: Boolean) {
        revealItem<NameCaptionCheckboxListModel>(name)
        val state = graph.stringProvider.getString(
            if (checked) SageComponentStringId.ACCY_ST_DESC_CHECKED else SageComponentStringId.ACCY_ST_DESC_UNCHECKED,
        )
        val row = hasTestTag(NameCaptionCheckboxListModel::class.simpleName!!) and
            (hasText(name) or hasAnyDescendant(hasText(name)))
        compose.onNode(row)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, state))
    }

    /** Seed a playlist named [name] holding [trackIds] (in order) and return its id — for opening a
     *  playlist screen, or driving the "Add to Playlist" picker to a known target. */
    fun seedPlaylist(name: String, trackIds: List<Long> = emptyList()): Long =
        graph.fakePlaylistsRepository.seed(name, trackIds)

    /** The id of the seeded playlist named [name] — e.g. to assert a navigation to its detail. */
    fun playlistId(name: String): Long = runBlocking {
        graph.fakePlaylistsRepository.playlists().first().first { it.name == name }.id
    }

    /** The ordered track ids stored in the playlist with [id] — to assert an add/remove/reorder. */
    fun playlistTrackIds(id: Long): List<Long> = runBlocking { graph.fakePlaylistsRepository.trackIds(id).first() }

    /** The names of every playlist currently stored — to assert a creation took effect. */
    fun playlistNames(): List<String> = runBlocking {
        graph.fakePlaylistsRepository.playlists().first().map { it.name }
    }

    /** Poll (pumping the clock) until the playlist with [id] holds exactly [count] tracks. A VM that
     *  adds/removes tracks does so in a coroutine, so the repo settles a beat after the click does. */
    fun waitForPlaylistTrackCount(id: Long, count: Int) {
        compose.waitUntil(timeoutMillis = LOAD_TIMEOUT_MS) { playlistTrackIds(id).size == count }
    }

    /** Poll until a playlist named [name] exists, then return its id — for a creation that lands in a
     *  VM coroutine after a "New Playlist" click. */
    fun waitForPlaylistNamed(name: String): Long {
        compose.waitUntil(timeoutMillis = LOAD_TIMEOUT_MS) { name in playlistNames() }
        return playlistId(name)
    }

    /**
     * Add a game to the library and return its id. Convenience over the populated default — use it
     * when a test needs a screen with known content to assert on.
     */
    fun seedGame(
        title: String,
        tracks: List<String> = listOf("Track 1"),
        artists: List<String> = listOf("Composer"),
    ): Long = runBlocking {
        graph.memoryRepository.upsertGame(
            RawGame(
                title = title,
                photoUrl = null,
                folderKey = "seed/$title",
                folderSignature = "seed",
                tracks = tracks.mapIndexed { index, trackTitle ->
                    RawTrack(
                        path = "/$title/$index",
                        source = "",
                        title = trackTitle,
                        // Cycle artists across tracks — a game with >1 distinct artist renders its
                        // songs as NameCaptionValue rows (artist in the caption) instead of plain
                        // label/value rows.
                        artist = artists[index % artists.size],
                        game = title,
                        length = 120_000L,
                        trackNumber = index + 1,
                        fadeLengthMs = 0L,
                    )
                },
            ),
        ).gameId
    }

    /**
     * Open [destination] (a feature route key) the way a running Android app receives a new launch
     * link: when the route has a `chipbox://` link that [ChipboxDeepLink] accepts, build that real
     * link text, decode it as the hosts do, and offer the shell target to the [deepLinks] source
     * passed to [ChipboxAppUi].
     *
     * Destinations with no link on purpose — the admin and debug-only screens (`ManageLibrary`,
     * `FolderPicker`, `RescanStatus`, `PlaybackStatus`, `CrashLog`, `ComponentLibrary`), the Error
     * Log (whose web URL the native parser refuses), and picker-mode `Playlists` — are offered
     * straight as their [ChipboxTarget.Deep] shell target through the same source: the same
     * production entry point, only skipping the text form. The host's capability check still
     * applies and fails clearly if it refuses.
     */
    fun startAtScreen(destination: Any) {
        val target = deepLinkFor(destination)?.let { ChipboxDeepLink.targetFor(it) }
        if (target != null) {
            deepLinks.offer(target.toShellTarget())
        } else {
            check(AppCapabilities.Default.allowsNavigation(destination)) {
                "The host does not allow navigating to $destination"
            }
            deepLinks.offer(ChipboxTarget.Deep(destination).toShellTarget())
        }
        compose.waitForIdle()
    }

    /**
     * The `chipbox://` link text for [destination], or null when the route has no link on purpose.
     * [RouteUrl] encodes the path (and any query arguments); the scheme and authority mirror the
     * browser path.
     */
    private fun deepLinkFor(destination: Any): String? =
        RouteUrl.encode(ChipboxTarget.Deep(destination))?.let { path ->
            "${ChipboxDeepLink.SCHEME}://${path.removePrefix("/")}"
        }

    /**
     * Seed the fake director into a known playing state — [session], its current [track], and a
     * non-idle [playbackState] — the baseline any screen that renders live playback (Now Playing,
     * the mini-player) reads from. Pair with [startAtScreen] to open such a screen; without a live
     * session the Now Playing screen bounces straight back to the previous one.
     */
    fun startFromSession(
        session: Session,
        track: Track,
        playbackState: PlayerState = PlayerState.PLAYING,
    ) {
        runBlocking {
            graph.fakeDirector.emitPlayback(playbackState)
            graph.fakeDirector.emitMetadata(track)
            graph.fakeDirector.emitSession(session)
        }
    }

    /**
     * Have the fake director emit [playback], and wait until an open Now Playing screen has it.
     *
     * With [ComposeUiTest.mainClock] held (`autoAdvance = false`) the clock does not move, so a spec
     * can step a progress animation frame by frame: the next frame is the first to show [playback].
     * Now Playing withholds a tick that only moves the position within the same second, so emitting
     * one while it is open fails the wait.
     */
    fun emitPlayback(playback: ChipboxPlaybackState) {
        runBlocking { graph.fakeDirector.emitPlayback(playback) }
        awaitNowPlaying("the playback state $playback") { it.playback == playback }
    }

    /**
     * Have the fake director emit [track] metadata (for a track change mid-playback), and wait for
     * it as [emitPlayback] does.
     */
    fun emitMetadata(track: Track) {
        runBlocking { graph.fakeDirector.emitMetadata(track) }
        awaitNowPlaying("the track '${track.title}'") { it.track == track }
    }

    /**
     * Wait, in real time, until an open Now Playing screen renders from a state that [has] what was
     * just emitted. The view model collects the director on the main thread and builds the screen's
     * content on the computation dispatcher, neither of which the test clock waits for: on a phone,
     * [advanceTimeBy][androidx.compose.ui.test.MainTestClock.advanceTimeBy] can finish before the
     * emission reaches the screen.
     */
    private fun awaitNowPlaying(what: String, has: (NowPlayingState) -> Boolean) {
        val screen = nowPlaying?.takeIf { it.viewModelScope.isActive } ?: return
        compose.waitUntil("Now Playing has $what", timeoutMillis = LOAD_TIMEOUT_MS) {
            val state = screen.state.value
            has(state) && screen.uiStateActual.value == state.toActual(graph.stringProvider)
        }
        // On a device the composition collects that content on the main thread, which this waits for.
        compose.waitForIdle()
    }

    /** Have the fake director report a playback error for [track], or for the session when it's null. */
    fun emitPlaybackError(reason: PlaybackErrorReason, track: Track? = null) {
        runBlocking {
            graph.fakeDirector.emitErrorSink(PlayerErrorEvent(PlaybackError(reason, "diagnostic detail"), track))
        }
        compose.waitForIdle()
    }

    /** Seed the Now Playing setlist (queue) from library [trackIds]; [activeIndex] marks the playing slot. */
    fun emitSetlist(trackIds: List<Long>, activeIndex: Int? = null) {
        runBlocking { graph.fakeDirector.emitSetlist(trackIds, activeIndex) }
        compose.waitForIdle()
    }

    /**
     * Poll (pumping the clock) until the setlist shows at least [count] rows. The queue reaches the
     * screen asynchronously — the director's emission, then the view model resolving each slot's
     * track through the repository — so [waitForIdle][ComposeUiTest.waitForIdle] alone can return
     * before any row exists. Fails with a clear message if the rows never come.
     */
    fun waitForSetlistRows(count: Int) {
        fun rows() = compose
            .onAllNodes(hasContentDescription(SETLIST_DRAG_HANDLE_DESCRIPTION))
            .fetchSemanticsNodes()
            .size
        try {
            compose.waitUntil(timeoutMillis = LOAD_TIMEOUT_MS) { rows() >= count }
        } catch (timeout: ComposeTimeoutException) {
            throw AssertionError(
                "Expected the setlist to show $count rows within ${LOAD_TIMEOUT_MS}ms, but only ${rows()} appeared",
                timeout,
            )
        }
    }

    /**
     * Drag the Now Playing setlist row at [fromRow] (0-based among the rows, not counting any header)
     * down by [rows] rows (negative drags up) with real touch input on its drag handle.
     */
    fun dragSetlistRow(fromRow: Int, rows: Int) {
        pauseForObservation()
        val handles = compose.onAllNodes(hasContentDescription(SETLIST_DRAG_HANDLE_DESCRIPTION))
        val handle = handles[fromRow]
        // Row pitch = distance between neighbouring handles (a handle is shorter than its row).
        val neighbour = handles[if (fromRow == 0) 1 else fromRow - 1]
        val rowPitch = kotlin.math.abs(
            neighbour.fetchSemanticsNode().positionInRoot.y - handle.fetchSemanticsNode().positionInRoot.y,
        )
        handle.performTouchInput {
            down(center)
            // Move in steps so the reorderable list sees each row boundary being crossed; overshoot
            // half a row so the dragged row's centre lands inside the target slot.
            val total = rowPitch * (rows + if (rows > 0) 0.5f else -0.5f)
            repeat(DRAG_STEPS) { moveBy(Offset(0f, total / DRAG_STEPS)) }
            up()
        }
        compose.waitForIdle()
    }

    /** The (from, to) pairs of every [SessionRequest.Reorder] the fake director received, in order. */
    fun directorReorders(): List<Pair<Int, Int>> {
        compose.waitForIdle()
        return graph.fakeDirector.reorderCalls
    }

    /**
     * Swipe the Now Playing setlist row at [row] (0-based among the rows, not counting any header)
     * right-to-left with real touch input. It acts on the row's drag-handle node, which sits at the
     * row's trailing edge, and starts the gesture in local coordinates to the handle's left, i.e. on
     * the row body — so it follows the row wherever the list has scrolled it, and isn't mistaken for
     * a drag of the handle.
     */
    fun swipeSetlistRowLeft(row: Int) {
        pauseForObservation()
        val handle = compose.onAllNodes(hasContentDescription(SETLIST_DRAG_HANDLE_DESCRIPTION))[row]
        // A list that fits on screen has nothing to scroll (and exposes no scroll action); the row is
        // already in view then.
        try {
            handle.performScrollTo()
        } catch (_: AssertionError) {
        }
        handle.performTouchInput {
            down(Offset(-width * SWIPE_START_HANDLE_WIDTHS, centerY))
            repeat(DRAG_STEPS) { moveBy(Offset(-width * SWIPE_TRAVEL_HANDLE_WIDTHS / DRAG_STEPS, 0f)) }
            up()
        }
        compose.waitForIdle()
    }

    /** Assert the Now Playing setlist row at [row] is still on screen (a swiped-away row slides out of view). */
    fun assertSetlistRowDisplayed(row: Int) {
        compose.waitForIdle()
        compose.onAllNodes(hasContentDescription(SETLIST_DRAG_HANDLE_DESCRIPTION))[row].assertIsDisplayed()
    }

    /** Where every [SessionRequest.Seek] the fake director received goes to, in order. */
    fun directorSeeks(): List<Long> {
        compose.waitForIdle()
        return graph.fakeDirector.seekCalls
    }

    /** The queue positions of every [SessionRequest.RemoveTrack] the fake director received, in order. */
    fun directorRemovals(): List<Int> {
        compose.waitForIdle()
        return graph.fakeDirector.removeTrackCalls
    }

    /** Drive the fake scanner into the "scanning" state — the scan-status Home card reacts to it. */
    fun beginScan() = driveScan { pushState(ScannerState.Scanning(timeInSeconds = 1)) }

    /** Emit a per-folder scan heartbeat — surfaces as the card's "current folder" line. */
    fun scanReadingFolder(name: String) = driveScan { pushEvent(ScannerEvent.FolderScanned(name)) }

    /** Emit a per-file scan heartbeat — surfaces as the card's "currently reading" line. */
    fun scanReadingFile(name: String) = driveScan { pushEvent(ScannerEvent.FileScanned(name)) }

    /** Emit a "game added" scan change — surfaces as an entry on the card's shelf. */
    fun scanFoundGame(title: String, trackCount: Int, gameId: Long) =
        driveScan { pushEvent(ScannerEvent.GameFoundEvent(gameId, title, trackCount, null)) }

    /** Drive the scanner to a successful completion with the given totals. */
    fun completeScan(games: Int, tracks: Int) = driveScan { pushState(ScannerState.Complete(1, games, tracks, 0)) }

    /** Drive the scanner to a failure at [path]. */
    fun failScan(path: String) = driveScan { pushState(ScannerState.Failed(path)) }

    /**
     * Emit one scanner state/event, then advance virtual time so the card fully absorbs and renders
     * it before the verb returns — making a sequence of scan verbs deterministic.
     *
     * Two production traits make back-to-back driving lossy, so each input must land on its own:
     *  - The scanner's `scanEvents()` stream is `replay = 1` / `DROP_OLDEST` — it buffers only one
     *    un-collected event. A folder heartbeat emitted just before a file one is dropped unless the
     *    collector consumes the folder in between (even with a live subscriber).
     *  - The card throttles its render with `sample(REFRESH_MS)`, so the visible card lags the
     *    reduced state by up to one sample window; an assertion fired before the next tick sees stale
     *    content. `waitForIdle` alone does not cross that window — only advancing the clock does.
     *
     * Advancing past [SCAN_SETTLE_MS] (> the card's REFRESH_MS) on every emission both lets the
     * collector consume this input before the next is emitted and forces a fresh sampled render.
     * Pairs with [awaitScanStatusSubscription], which guarantees a live collector to absorb into.
     */
    private fun driveScan(emit: suspend CountingScanner.() -> Unit) {
        runBlocking { graph.countingScanner.emit() }
        compose.mainClock.advanceTimeBy(SCAN_SETTLE_MS)
        compose.waitForIdle()
    }

    /**
     * Scroll the Home list so the scan-status card is on screen. The card is prepended at the top of
     * an already-laid-out Home list, so the lazy grid anchors it just above the fold; bring it into
     * view before asserting it's displayed or tapping it. Call only when the card is present.
     */
    fun revealScanCard() = scrollToTag("ScanStatusCardListModel")

    /**
     * Home-specific: click the *first* card in the horizontal scroller of the Home section titled
     * [sectionName] (e.g. `clickFirstCardInHomeSection("Games of the day")`). Home lays each section
     * out as a `SectionHeaderListModel` row followed by a `HorizontalScrollerListModel` sibling whose
     * children are the cards; the first card is always at the scroller's start, so it's reliably
     * on-screen regardless of viewport width or the section's (date-shuffled) order — unlike clicking
     * a card by name, which can be scrolled off a narrow device's viewport.
     */
    fun clickFirstCardInHomeSection(sectionName: String) {
        pauseForObservation()
        val header = hasTestTag("SectionHeaderListModel") and hasAnyDescendant(hasText(sectionName))
        val list = compose.onNode(header).onParent()
        val rows = list.onChildren()
        var headerIndex = rows.fetchSemanticsNodes().indexOfFirst { header.matches(it) }
        check(headerIndex >= 0) { "No Home section header found for '$sectionName'" }
        if (headerIndex + 1 >= rows.fetchSemanticsNodes().size) {
            // On a phone the header can sit at the bottom edge with its carousel not composed yet:
            // scroll the list until the header is at its top, as a user would to see the row.
            val headerTop = compose.onNode(header).fetchSemanticsNode().boundsInRoot.top
            val listTop = list.fetchSemanticsNode().boundsInRoot.top
            list.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy ->
                val _ = scrollBy(0f, headerTop - listTop)
            }
            compose.waitForIdle()
            headerIndex = rows.fetchSemanticsNodes().indexOfFirst { header.matches(it) }
        }
        // The scroller is the header's next sibling. It wraps a lazy row, whose first child is the first card.
        val lazyRow = rows[headerIndex + 1].onChildren().onFirst()
        lazyRow.onChildren().onFirst().performClick()
        compose.waitForIdle()
    }

    /** Asserts the mini-player and every tab's navigation item (bottom bar or rail) are on screen. */
    fun assertMiniPlayerAndTabsShown() {
        compose.onNode(hasTestTag(PLAYER_STATUS_TAG)).assertIsDisplayed()
        for (label in TAB_LABELS) {
            compose.onNode(tabNode(label)).assertIsDisplayed()
        }
    }

    /** Asserts the bottom bar / rail's tab labelled [label] is the selected one. */
    fun assertTabSelected(label: String) {
        compose.onNode(tabNode(label)).assertIsSelected()
    }

    /**
     * Poll (pumping the clock) until the mini-player's card is on screen. Waiting for the track's
     * title is not enough: the All Tracks row shows the same title, so that wait can end before
     * the player status state has reached the UI and the card has composed and slid in.
     */
    fun waitForMiniPlayerShown() {
        compose.waitUntil(timeoutMillis = LOAD_TIMEOUT_MS) {
            // isDisplayed throws when no node matches; treat that as "not shown yet".
            runCatching { compose.onNode(hasTestTag(PLAYER_STATUS_TAG)).isDisplayed() }.getOrDefault(false)
        }
    }

    /**
     * Clicks the node announced with the accessibility content description [description], e.g. a
     * top-bar button.
     */
    fun clickContentDescription(description: String) {
        pauseForObservation()
        compose.onNode(hasContentDescription(description)).performClick()
        compose.waitForIdle()
    }

    /** Asserts a node announced with the accessibility content description [description] is on screen. */
    fun assertContentDescriptionShown(description: String) {
        compose.onNode(hasContentDescription(description)).assertIsDisplayed()
    }

    /**
     * Poll until the node carrying [tag] announces [description] — the same match
     * [assertContentDescription] asserts. Waiting for the track title is not enough: the Home
     * card and mini-player show the same title outside a screen that draws its own transport.
     */
    fun waitForContentDescription(tag: String, description: String) {
        compose.waitUntil(timeoutMillis = LOAD_TIMEOUT_MS) {
            compose.onAllNodes(hasTestTag(tag) and hasContentDescription(description))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    /** Scrolls the outermost vertical list to its end, as a user flinging to the bottom would. */
    fun scrollListToEnd() {
        val list = compose.onAllNodes(VERTICAL_SCROLLER).onFirst()
        repeat(MAX_SCROLL_TO_END_STEPS) {
            val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
            if (range.value() >= range.maxValue()) return
            list.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy ->
                val _ = scrollBy(0f, SCROLL_TO_END_STEP_PX)
            }
            compose.waitForIdle()
        }
        error("The list did not reach its end in $MAX_SCROLL_TO_END_STEPS steps")
    }

    /** Asserts the outermost vertical list's last visible row ends above the mini-player's card. */
    fun assertListEndsAboveMiniPlayer() {
        val miniPlayerTop = compose.onNode(hasTestTag(PLAYER_STATUS_TAG)).fetchSemanticsNode().boundsInRoot.top
        val rows = compose.onAllNodes(VERTICAL_SCROLLER).onFirst().onChildren().fetchSemanticsNodes()
        check(rows.isNotEmpty()) { "The list shows no rows" }
        val lastBottom = rows.maxOf { it.boundsInRoot.bottom }
        check(lastBottom <= miniPlayerTop) {
            "The list's last row ends at $lastBottom px, below the mini-player's top at $miniPlayerTop px"
        }
    }

    /**
     * Scrolls the outermost vertical list until a node displaying [text] is on screen, whatever kind
     * of row it is. On a phone most of a detail screen is below the fold; prefer
     * [scrollToItem][net.sigmabeta.sage.testing.uitest.SageUiTest.scrollToItem] where the kind matters.
     */
    fun scrollToText(text: String) {
        compose.onAllNodes(VERTICAL_SCROLLER).onFirst().performScrollToNode(hasText(text))
        compose.waitForIdle()
    }

    /**
     * Brings the row of model type [T] reading [name] fully on screen the way a user would: scrolls
     * the page to it, or, where the row sits in a horizontal carousel (a phone lays a detail screen's
     * artists out as one), scrolls the page to the carousel and swipes the carousel along to it.
     *
     * Scrolls by the row's own layout position rather than with `performScrollToNode`, which trusts
     * clipped bounds: a carousel row composed just below the fold has empty bounds, so it passes for
     * already in view and nothing scrolls.
     */
    inline fun <reified T : ListModel> revealItem(name: String) = revealItem(T::class, name)

    fun revealItem(type: KClass<out ListModel>, name: String) {
        val tag = requireNotNull(type.simpleName) { "A row needs a named model type to be found by" }
        val row = hasTestTag(tag) and (hasText(name) or hasAnyDescendant(hasText(name)))
        val page = compose.onAllNodes(VERTICAL_SCROLLER).onFirst()
        if (!isComposed(row)) {
            // Not composed yet: further down the page, or further along a carousel.
            val _ = runCatching { page.performScrollToNode(row) }
            if (!isComposed(row)) composeFromACarousel(page, row)
        }
        check(isComposed(row)) { "No '$tag' row reading '$name' on the page or in a carousel" }
        scrollIntoView(page, row, horizontal = false)
        carouselHolding(row)?.let { carousel -> scrollIntoView(carousel, row, horizontal = true) }
        compose.waitForIdle()
    }

    private fun composeFromACarousel(page: SemanticsNodeInteraction, row: SemanticsMatcher) {
        // The page search above left the page at its end; start again from the top.
        val _ = runCatching {
            page.performSemanticsAction(SemanticsActions.ScrollToIndex) { scrollTo ->
                val _ = scrollTo(0)
            }
        }
        compose.waitForIdle()
        val _ = runCatching { page.performScrollToNode(HORIZONTAL_SCROLLER) }
        compose.waitForIdle()
        val carousels = compose.onAllNodes(HORIZONTAL_SCROLLER)
        for (index in carousels.fetchSemanticsNodes().indices) {
            scrollIntoView(page, carouselMatcher(carousels[index].fetchSemanticsNode().id), horizontal = false)
            val _ = runCatching { carousels[index].performScrollToNode(row) }
            if (isComposed(row)) return
        }
    }

    /** Scrolls [container] along one axis until the first node matching [target] lies inside it. */
    private fun scrollIntoView(container: SemanticsNodeInteraction, target: SemanticsMatcher, horizontal: Boolean) {
        repeat(REVEAL_ATTEMPTS) {
            val node = compose.onAllNodes(target).onFirst().fetchSemanticsNode()
            val viewport = container.fetchSemanticsNode().boundsInRoot
            val start = if (horizontal) node.positionInRoot.x else node.positionInRoot.y
            val end = start + if (horizontal) node.size.width else node.size.height
            val viewStart = if (horizontal) viewport.left else viewport.top
            val viewEnd = if (horizontal) viewport.right else viewport.bottom
            val delta = when {
                start < viewStart -> start - viewStart
                end > viewEnd -> minOf(end - viewEnd, start - viewStart)
                else -> return
            }
            // Through the top bar's nested scroll, as a swipe is: part of the delta may go to collapsing it.
            container.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy ->
                val _ = if (horizontal) scrollBy(delta, 0f) else scrollBy(0f, delta)
            }
            compose.waitForIdle()
        }
    }

    private fun carouselHolding(row: SemanticsMatcher): SemanticsNodeInteraction? {
        var node = compose.onAllNodes(row).onFirst().fetchSemanticsNode().parent
        while (node != null && SemanticsProperties.HorizontalScrollAxisRange !in node.config) node = node.parent
        return node?.let { compose.onNode(carouselMatcher(it.id)) }
    }

    private fun carouselMatcher(id: Int) = SemanticsMatcher("semantics id $id") { it.id == id }

    private fun isComposed(matcher: SemanticsMatcher) = compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()

    /** Whether a node tagged [tag] is composed, for a control that only one layout (wide or phone) has. */
    fun hasTag(tag: String): Boolean = compose.onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    /** Asserts whether the node tagged [tag] exposes a click action (is tappable). */
    fun assertTagClickable(tag: String, clickable: Boolean) {
        val node = compose.onNode(hasTestTag(tag)).fetchSemanticsNode()
        val hasClickAction = SemanticsActions.OnClick in node.config
        check(hasClickAction == clickable) {
            "Row '$tag' expected clickable=$clickable but hasClickAction=$hasClickAction"
        }
    }

    /**
     * Whether Now Playing is in its wide two-panel layout (setlist pinned), decided by the layout
     * width rather than by probing for a control. Mirrors `WideLayoutBreakpoint` in `:features:now-playing:real`.
     */
    fun isWideNowPlayingLayout(): Boolean = layoutWidthDp > WIDE_NOW_PLAYING_BREAKPOINT_DP

    /** Skips the spec (JUnit assumption) unless Now Playing is in the wide layout. */
    fun assumeWideNowPlayingLayout() = Assume.assumeTrue(
        "Needs the wide Now Playing layout (> $WIDE_NOW_PLAYING_BREAKPOINT_DP.dp); this run is $layoutWidthDp.dp wide",
        isWideNowPlayingLayout(),
    )

    /** Skips the spec (JUnit assumption) unless Now Playing is in the phone layout. */
    fun assumePhoneNowPlayingLayout() = Assume.assumeTrue(
        "Needs the phone Now Playing layout (<= $WIDE_NOW_PLAYING_BREAKPOINT_DP.dp); " +
            "this run is $layoutWidthDp.dp wide",
        !isWideNowPlayingLayout(),
    )

    /**
     * Shows the Now Playing setlist. The wide layout pins it as a panel already; on a phone it
     * replaces the track info only after a tap on the transport's setlist toggle, which this does.
     */
    fun showSetlist() {
        if (hasTag(SETLIST_BUTTON_TAG)) clickTag(SETLIST_BUTTON_TAG)
    }

    /**
     * Type [query] into the screen's text field (e.g. the Search field) and let the query settle.
     * Targets the single editable node (`hasSetTextAction`), then advances the test clock past the
     * search debounce (`waitForIdle` alone wouldn't — a scheduled debounce delay reads as "idle") so
     * results are loaded before the next assertion.
     */
    fun typeSearch(query: String) {
        compose.onNode(hasSetTextAction()).performTextInput(query)
        // The query debounce runs on the VM's coroutine scope (real time here, not the compose frame
        // clock), so let real time pass, then render the results.
        Thread.sleep(SEARCH_DEBOUNCE_WAIT_MS)
        compose.waitForIdle()
    }

    /**
     * Assert the shell navigated to [destination] (a typed route key) at some point. Route keys are
     * data classes, so this matches on value — e.g. `assertNavigationEvent(ArtistDetail(3023))`.
     */
    fun assertNavigationEvent(destination: Any) {
        compose.waitForIdle()
        check(destination in navigations) {
            "Expected a navigation to $destination, but saw: $navigations"
        }
    }

    /** Assert the shell navigated to a route of type [T], when the exact args aren't predictable —
     *  e.g. `assertNavigationEventOfType<GameDetail>()` for a "random game" jump. */
    inline fun <reified T : Any> assertNavigationEventOfType() = assertNavigationEventOfType(T::class)

    fun assertNavigationEventOfType(type: KClass<*>) {
        compose.waitForIdle()
        check(navigations.any { type.isInstance(it) }) {
            "Expected a navigation to a ${type.simpleName}, but saw: $navigations"
        }
    }

    /** Snapshot of the route keys the shell has navigated to (for [lastNavigationOfType]). */
    fun recordedNavigations(): List<Any> {
        compose.waitForIdle()
        return navigations.toList()
    }

    /** The most recent navigation of route type [T], or null — for asserting a route's *payload* when
     *  the args aren't predictable (e.g. the `Playlists` picker's pendingTrackIds / suggestedName). */
    inline fun <reified T : Any> lastNavigationOfType(): T? =
        recordedNavigations().filterIsInstance<T>().lastOrNull()

    /**
     * Assert the [Director] received [request] (by value) — e.g.
     * `assertDirectorReceived(SessionRequest.Play)`. For requests carrying a value you don't want
     * to spell out (a `Start` with a whole `Session`), use the type-only overload below.
     */
    fun assertDirectorReceived(request: SessionRequest) {
        compose.waitForIdle()
        check(request in graph.fakeDirector.requests) {
            "Expected the director to receive $request, but saw: ${graph.fakeDirector.requests}"
        }
    }

    /** Assert the [Director] received any request of type [T] — e.g.
     *  `assertDirectorReceived<SessionRequest.Start>()` for "playback started". */
    inline fun <reified T : SessionRequest> assertDirectorReceived() =
        assertDirectorReceivedOfType(T::class)

    fun assertDirectorReceivedOfType(type: KClass<out SessionRequest>) {
        compose.waitForIdle()
        val received = graph.fakeDirector.requests
        check(received.any { type.isInstance(it) }) {
            "Expected the director to receive a ${type.simpleName} request, but saw: $received"
        }
    }

    /**
     * Assert the [Director] was asked to start a [Session] satisfying [predicate] — for pinning *which*
     * session a control kicked off (its [type][Session.type], shuffle flag, starting position) when the
     * full `Session` value is impractical to spell out. [description] is shown if no match is found.
     */
    fun assertStartedSession(description: String = "a matching session", predicate: (Session) -> Boolean) {
        compose.waitForIdle()
        val started = graph.fakeDirector.requests.filterIsInstance<SessionRequest.Start>().map { it.session }
        check(started.any(predicate)) {
            "Expected the director to start $description, but saw started sessions: $started"
        }
    }

    private object NoScrollBringIntoViewSpec : BringIntoViewSpec {
        override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = 0f
    }

    private companion object {
        const val LOAD_TIMEOUT_MS = 10_000L
        val SCREEN_SETTLED = ScreenViewRecorder.SETTLE_TIME * 3

        // NowPlayingContent's wide-layout breakpoint (its `WideLayoutBreakpoint`, private to that module).
        const val WIDE_NOW_PLAYING_BREAKPOINT_DP = 780f

        /** Kept in sync with DRAG_HANDLE_DESCRIPTION in SAGE's DraggableListItem. */
        const val SETLIST_DRAG_HANDLE_DESCRIPTION = "Drag to reorder"

        /** Kept in sync with NOW_PLAYING_SETLIST_BUTTON_TAG in NowPlayingDimens.kt. */
        const val SETLIST_BUTTON_TAG = "NowPlayingSetlistButton"

        /** Enough steps for a row whose first scroll partly went to collapsing the top bar. */
        const val REVEAL_ATTEMPTS = 5
        val VERTICAL_SCROLLER = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val HORIZONTAL_SCROLLER = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        const val DRAG_STEPS = 10
        const val SWIPE_START_HANDLE_WIDTHS = 2f
        const val SWIPE_TRAVEL_HANDLE_WIDTHS = 8f

        /** Comfortably past the Search VM's 300ms query debounce. */
        const val SEARCH_DEBOUNCE_WAIT_MS = 500L

        /** Virtual time to advance after each scan emission ([driveScan]); comfortably past the
         *  scan-status card's 500ms `sample(REFRESH_MS)` window so the input is collected and a fresh
         *  card render is sampled before the next verb or assertion. */
        const val SCAN_SETTLE_MS = 1_000L

        /** Far more than a screen per step, so each [scrollListToEnd] step moves as far as lazy layout allows. */
        const val SCROLL_TO_END_STEP_PX = 100_000f
        const val MAX_SCROLL_TO_END_STEPS = 50
    }
}
