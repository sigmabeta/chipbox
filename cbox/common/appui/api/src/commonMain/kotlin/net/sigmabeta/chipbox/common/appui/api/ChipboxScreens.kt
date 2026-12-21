package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.features.artistdetail.ArtistDetail
import net.sigmabeta.chipbox.features.artistdetail.ArtistDetailRoute
import net.sigmabeta.chipbox.features.browsealltracks.BrowseAllTracks
import net.sigmabeta.chipbox.features.browsealltracks.BrowseAllTracksRoute
import net.sigmabeta.chipbox.features.browsebyartist.BrowseByArtist
import net.sigmabeta.chipbox.features.browsebyartist.BrowseByArtistRoute
import net.sigmabeta.chipbox.features.browsebygame.BrowseByGame
import net.sigmabeta.chipbox.features.browsebygame.BrowseByGameRoute
import net.sigmabeta.chipbox.features.browsebyplatform.BrowseByPlatform
import net.sigmabeta.chipbox.features.browsebyplatform.BrowseByPlatformRoute
import net.sigmabeta.chipbox.features.favorites.Favorites
import net.sigmabeta.chipbox.features.favorites.FavoritesRoute
import net.sigmabeta.chipbox.features.playlists.Playlists
import net.sigmabeta.chipbox.features.playlists.PlaylistsRoute
import net.sigmabeta.chipbox.features.playlistdetail.PlaylistDetail
import net.sigmabeta.chipbox.features.playlistdetail.PlaylistDetailRoute
import net.sigmabeta.chipbox.features.componentlibrary.ComponentLibrary
import net.sigmabeta.chipbox.features.componentlibrary.real.ComponentLibraryRoute
import net.sigmabeta.chipbox.features.gamedetail.GameDetail
import net.sigmabeta.chipbox.features.gamedetail.GameDetailRoute
import net.sigmabeta.chipbox.features.gamesforplatform.GamesForPlatform
import net.sigmabeta.chipbox.features.gamesforplatform.GamesForPlatformRoute
import net.sigmabeta.chipbox.features.tracksforartist.TracksForArtist
import net.sigmabeta.chipbox.features.tracksforartist.TracksForArtistRoute
import net.sigmabeta.chipbox.features.home.Home
import net.sigmabeta.chipbox.features.home.HomeRoute
import net.sigmabeta.chipbox.features.library.Library
import net.sigmabeta.chipbox.features.library.LibraryRoute
import net.sigmabeta.chipbox.features.folderpicker.FolderPicker
import net.sigmabeta.chipbox.features.folderpicker.FolderPickerRoute
import net.sigmabeta.chipbox.features.managelibrary.ManageLibrary
import net.sigmabeta.chipbox.features.managelibrary.ManageLibraryRoute
import net.sigmabeta.chipbox.features.rescanstatus.RescanStatus
import net.sigmabeta.chipbox.features.rescanstatus.RescanStatusRoute
import net.sigmabeta.chipbox.features.nowplaying.NowPlaying
import net.sigmabeta.chipbox.features.nowplaying.real.NowPlayingRoute
import net.sigmabeta.chipbox.features.playbackstatus.PlaybackStatus
import net.sigmabeta.chipbox.features.playbackstatus.real.PlaybackStatusRoute
import net.sigmabeta.chipbox.features.errorlog.ErrorLog
import net.sigmabeta.chipbox.features.errorlog.real.ErrorLogRoute
import net.sigmabeta.chipbox.features.crashlog.CrashLog
import net.sigmabeta.chipbox.features.crashlog.real.CrashLogRoute
import net.sigmabeta.chipbox.features.search.Search
import net.sigmabeta.chipbox.features.search.real.SearchRoute
import net.sigmabeta.chipbox.features.settings.Settings
import net.sigmabeta.chipbox.features.settings.SettingsRoute
import net.sigmabeta.chipbox.models.Platform
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.webroutes.allowsNavigation
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalChipboxEventSink
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalScreenTitleReporter
import net.sigmabeta.chipbox.common.ui.chrome.api.ScreenTitleReporter
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.components.TitleBarModel
import net.sigmabeta.sage.ui.navscaffold.ShellChrome
import net.sigmabeta.sage.ui.tabshell.LocalShellNavigator
import net.sigmabeta.sage.ui.tabshell.ReportShellTitle
import net.sigmabeta.sage.ui.tabshell.RequestShellChrome
import net.sigmabeta.sage.ui.tabshell.ShellChromeScreen
import net.sigmabeta.sage.ui.tabshell.ShellNavigator
import net.sigmabeta.sage.ui.tabshell.ShellTarget
import net.sigmabeta.sage.ui.tabshell.TablessScreen

/**
 * Maps a `ChipboxEvent.NavigateTo(destination)` payload (the `data object` / `data class` route
 * keys in each feature's `:api`) to the Voyager [Screen] pushed onto the active tab. The tab roots
 * (`Home`, `Library`, `Search`) are not screens: they select their tab (see [tabKeyFor]).
 *
 * Throws on unknown destinations rather than no-op'ing — silent navigation drops were a
 * frequent source of confusion under the AndroidX nav graph.
 */
internal fun screenFor(destination: Any): DestinationScreen = when (destination) {
    Settings -> SettingsDeepScreen
    ManageLibrary -> ManageLibraryScreen
    FolderPicker -> FolderPickerScreen
    RescanStatus -> RescanStatusScreen
    PlaybackStatus -> PlaybackStatusScreen
    ErrorLog -> ErrorLogScreen
    CrashLog -> CrashLogScreen
    ComponentLibrary -> ComponentLibraryScreen
    NowPlaying -> NowPlayingScreen
    BrowseByGame -> BrowseByGameScreen
    BrowseByPlatform -> BrowseByPlatformScreen
    BrowseAllTracks -> BrowseAllTracksScreen
    BrowseByArtist -> BrowseByArtistScreen
    Favorites -> FavoritesScreen
    is Playlists -> PlaylistsDeepScreen(destination.pendingTrackIds, destination.suggestedName)
    is PlaylistDetail -> PlaylistDetailDeepScreen(destination.id)
    is GameDetail -> GameDetailDeepScreen(destination.id)
    is ArtistDetail -> ArtistDetailDeepScreen(destination.id)
    is GamesForPlatform -> GamesForPlatformDeepScreen(destination.platform)
    is TracksForArtist -> TracksForArtistDeepScreen(destination.artistId, destination.artistName)
    else -> error("No Voyager Screen registered for destination $destination")
}

/** The tab a tab-root route key (`Home`, `Library`, `Search`) selects; null for every other key. */
internal fun tabKeyFor(destination: Any): String? = when (destination) {
    Home -> HOME_TAB_KEY
    Library -> LIBRARY_TAB_KEY
    Search -> SEARCH_TAB_KEY
    else -> null
}

/** The tab-root route key for [tabKey], the inverse of [tabKeyFor]. */
internal fun rootDestinationFor(tabKey: String): Any = when (tabKey) {
    LIBRARY_TAB_KEY -> Library
    SEARCH_TAB_KEY -> Search
    else -> Home
}

/**
 * Opens the route key [destination] if this host's [capabilities] allow it: a tab root selects its
 * tab, anything else is pushed onto the active tab. [observer] hears every destination opened.
 */
internal fun ShellNavigator.open(
    destination: Any,
    capabilities: AppCapabilities,
    observer: ((Any) -> Unit)?,
) {
    if (!capabilities.allowsNavigation(destination)) return
    observer?.invoke(destination)
    val tabKey = tabKeyFor(destination)
    if (tabKey != null) navigateTo(ShellTarget(tabKey)) else push(screenFor(destination))
}

/**
 * A pushed screen built from a feature route key. [destination] lets the URL codec and telemetry
 * name the screen; it is computed from the screen's own arguments rather than stored, so the screen
 * saves with Voyager's navigator state as before.
 */
internal interface DestinationScreen : Screen {
    val destination: Any
}

/**
 * Builds a screen's event sink: [ChipboxEvent.NavigateTo] and [SageEvent.NavigateBack] drive the
 * shell through [navigator], a mini-player request applies to this screen alone
 * ([onMiniPlayerVisibility]), and everything else bubbles to the app ([ChipboxShellHost.outerSink]).
 */
internal fun buildScreenSink(
    navigator: ShellNavigator,
    host: ChipboxShellHost,
    onMiniPlayerVisibility: (Boolean) -> Unit,
): (SageEvent) -> Unit = { event ->
    when (event) {
        is ChipboxEvent.NavigateTo ->
            navigator.open(event.destination, host.capabilities, host.navigationObserver)

        // The shell's one Back policy: pop the tab, else a non-home tab root returns Home; on the
        // web the browser's history owns Back first.
        is SageEvent.NavigateBack -> navigator.back()

        is ChipboxEvent.RequestMiniPlayerVisibility -> onMiniPlayerVisibility(event.visible)

        else -> host.outerSink(event)
    }
}

/**
 * Scaffolding shared by every tab root and pushed screen. It runs inside the tab shell, which
 * already gives each screen its own ViewModel store and resets the chrome to the screen's own on
 * every route change. Here the screen gets its event sink ([buildScreenSink]) and its title report
 * goes to the shell's top bar; a mini-player request hides the bottom overlay while this screen is
 * on top.
 */
@Composable
private fun Screen.ScreenScaffold(content: @Composable () -> Unit) {
    val navigator = LocalShellNavigator.current
    val host = LocalChipboxShellHost.current
    SideEffect { host.navigatorRef.current = navigator }

    var miniPlayerHidden by remember { mutableStateOf(false) }
    val declared = (this as? ShellChromeScreen)?.shellChrome ?: ShellChrome.Default
    if (miniPlayerHidden) {
        RequestShellChrome(declared.copy(showBottomOverlay = false))
    }

    val sink = remember(navigator, host) {
        buildScreenSink(navigator, host) { visible -> miniPlayerHidden = !visible }
    }
    CompositionLocalProvider(
        LocalChipboxEventSink provides sink,
        LocalScreenTitleReporter provides ShellTitleReporter,
    ) {
        // Replaces the shell's animated overlay inset with one that moves in a single step.
        PlayerStatusListInset(
            playerStatusVisible = LocalPlayerStatusVisible.current,
            showPlayerStatus = declared.showBottomOverlay && !miniPlayerHidden,
            content = content,
        )
    }
}

/** Hands a screen's title report to the tab shell's top bar. */
private object ShellTitleReporter : ScreenTitleReporter {
    @Composable
    override fun Report(model: TitleBarModel) = ReportShellTitle(model)
}

// region Tab root screens (bottom of each tab's stack) ------------------------------------------

internal object HomeTabRoot : Screen {
    override val key: ScreenKey = "HomeTabRoot"

    @Composable
    override fun Content() = ScreenScaffold {
        HomeRoute(onEvent = LocalChipboxEventSink.current)
    }
}

internal object LibraryTabRoot : Screen {
    override val key: ScreenKey = "LibraryTabRoot"

    @Composable
    override fun Content() = ScreenScaffold {
        LibraryRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/** Search draws its own search bar in place of the app's top bar. */
internal object SearchTabRoot : Screen, ShellChromeScreen {
    override val key: ScreenKey = "SearchTabRoot"

    override val shellChrome: ShellChrome = ShellChrome(showTopBar = false)

    @Composable
    override fun Content() = ScreenScaffold {
        SearchRoute(onEvent = LocalChipboxEventSink.current)
    }
}

// endregion

// region Deep screens — pushed by `screenFor()` --------------------------------------------------

/**
 * `Settings` isn't a tab: it's reached via the top-bar menu button, which pushes it onto the active
 * tab's stack.
 */
internal object SettingsDeepScreen : DestinationScreen, TablessScreen {
    override val destination: Any get() = Settings

    @Composable override fun Content() = ScreenScaffold {
        SettingsRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Library-folder management, pushed from the Settings "Manage Library" row (which replaces the
 * "Add folder to library" row once at least one folder exists). Lists the user's folders and
 * removes one on tap; its own "Add folder to library" CTA reuses the SAF/Swing picker.
 */
private object ManageLibraryScreen : DestinationScreen {
    override val destination: Any get() = ManageLibrary

    @Composable override fun Content() = ScreenScaffold {
        ManageLibraryRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * In-app folder picker for platforms without (or opting out of) an OS-delegated picker — JVM and
 * pre-SAF Android. Self-contained: on "Add this folder" it commits the picked path to
 * [LibrarySource] and routes to [RescanStatusScreen] like ManageLibrary's `FolderPicked` flow.
 */
private object FolderPickerScreen : DestinationScreen {
    override val destination: Any get() = FolderPicker

    @Composable override fun Content() = ScreenScaffold {
        FolderPickerRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Live scan progress, auto-pushed when a folder is added (from Settings or Manage Library, both of
 * which kick off a scan) and reachable from the Settings "scan in progress" row while a scan runs.
 */
private object RescanStatusScreen : DestinationScreen {
    override val destination: Any get() = RescanStatus

    @Composable override fun Content() = ScreenScaffold {
        RescanStatusRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Debug-only playback diagnostics, reached from the Settings developer rows when the host
 * exposes the debug section (`AppCapabilities.showDebugSection`) and the shared developer-options
 * toggle is on. Always registered here — the route is only reachable when the gated Settings row
 * emits `NavigateTo(PlaybackStatus)`.
 */
private object PlaybackStatusScreen : DestinationScreen {
    override val destination: Any get() = PlaybackStatus

    @Composable override fun Content() = ScreenScaffold {
        PlaybackStatusRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Error log, reached from the Settings developer rows when the debug section is shown or from the
 * Diagnostics row on hosts that hide it (`AppCapabilities.showDebugSection = false` with
 * `showErrorLog = true`). Surfaces the Hatchet's in-memory recent-errors buffer; the route is only
 * reachable when the visible Settings row emits `NavigateTo(ErrorLog)`.
 */
private object ErrorLogScreen : DestinationScreen {
    override val destination: Any get() = ErrorLog

    @Composable override fun Content() = ScreenScaffold {
        ErrorLogRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Debug-only crash log, reached from the Settings developer rows when the host exposes the debug
 * section (`AppCapabilities.showDebugSection`) and the shared developer-options toggle is on.
 * Surfaces the fatal-exception reports RealCrashReporter persisted to disk; the route is only
 * reachable when the visible Settings row emits `NavigateTo(CrashLog)`.
 */
private object CrashLogScreen : DestinationScreen {
    override val destination: Any get() = CrashLog

    @Composable override fun Content() = ScreenScaffold {
        CrashLogRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Debug-only component gallery, reached from the shared Settings gallery row when the host
 * exposes the debug section (`AppCapabilities.showDebugSection`) and the shared developer-options
 * toggle is on. A single screen: SAGE's component library switches list, grid and columns in
 * place, with Chipbox's own cards appended.
 */
private object ComponentLibraryScreen : DestinationScreen {
    override val destination: Any get() = ComponentLibrary

    @Composable override fun Content() = ScreenScaffold {
        ComponentLibraryRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Pushed onto the active tab's stack from the mini-player (or Home's now-playing card). It uses the
 * immersive exception: while its chrome is hidden the shell drops the top bar, nav bar and
 * mini-player overlay; tapping the content emits `ShowUiChrome` to bring the chrome back, and
 * platform Back leaves the screen. As a [TablessScreen] it selects no tab.
 */
internal object NowPlayingScreen : DestinationScreen, TablessScreen, ShellChromeScreen {
    override val destination: Any get() = NowPlaying

    override val key: ScreenKey = "NowPlaying"

    override val shellChrome: ShellChrome = ShellChrome(
        showTopBar = false,
        showNavBar = false,
        showBottomOverlay = false,
    )

    @Composable override fun Content() = ScreenScaffold {
        val sink = LocalChipboxEventSink.current
        LaunchedEffect(sink) { sink(SageEvent.HideUiChrome) }
        ImmersiveChrome()
        NowPlayingRoute(onEvent = sink)
    }
}

/**
 * The immersive player keeps the shell chrome hidden by default; once the user brings it back
 * (`ShowUiChrome`), restore the top bar and nav bar while keeping the mini-player overlay hidden —
 * this screen is the player itself. Requesting while hidden leaves the declared hidden chrome in
 * place.
 */
@Composable
private fun ImmersiveChrome() {
    if (!LocalUiChromeHidden.current) {
        RequestShellChrome(ShellChrome(showBottomOverlay = false))
    }
}

private object BrowseByGameScreen : DestinationScreen {
    override val destination: Any get() = BrowseByGame

    @Composable override fun Content() = ScreenScaffold {
        BrowseByGameRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object BrowseByPlatformScreen : DestinationScreen {
    override val destination: Any get() = BrowseByPlatform

    @Composable override fun Content() = ScreenScaffold {
        BrowseByPlatformRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object BrowseAllTracksScreen : DestinationScreen {
    override val destination: Any get() = BrowseAllTracks

    @Composable override fun Content() = ScreenScaffold {
        BrowseAllTracksRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object BrowseByArtistScreen : DestinationScreen {
    override val destination: Any get() = BrowseByArtist

    @Composable override fun Content() = ScreenScaffold {
        BrowseByArtistRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object FavoritesScreen : DestinationScreen {
    override val destination: Any get() = Favorites

    @Composable override fun Content() = ScreenScaffold {
        FavoritesRoute(onEvent = LocalChipboxEventSink.current)
    }
}

// Browse mode and each picker invocation get distinct keys (so they don't share a ViewModelStore +
// its baked-in @Assisted pendingTrackIds) — see the GameDetailDeepScreen note.
private data class PlaylistsDeepScreen(
    val pendingTrackIds: List<Long>,
    val suggestedName: String?,
) : DestinationScreen {
    override val destination: Any get() = Playlists(pendingTrackIds, suggestedName)

    override val key: ScreenKey = "Playlists:${pendingTrackIds.hashCode()}:${suggestedName.hashCode()}"

    @Composable override fun Content() = ScreenScaffold {
        PlaylistsRoute(
            pendingTrackIds = pendingTrackIds,
            suggestedName = suggestedName,
            onEvent = LocalChipboxEventSink.current,
        )
    }
}

private data class PlaylistDetailDeepScreen(val playlistId: Long) : DestinationScreen {
    override val destination: Any get() = PlaylistDetail(playlistId)

    override val key: ScreenKey = "PlaylistDetail:$playlistId"

    @Composable override fun Content() = ScreenScaffold {
        PlaylistDetailRoute(playlistId = playlistId, onEvent = LocalChipboxEventSink.current)
    }
}

// Voyager's default `Screen.key` is just the class name (`this::class.multiplatformName`),
// which means two `GameDetailDeepScreen(248)` + `GameDetailDeepScreen(96)` instances share
// the same ViewModelStore (since `metroViewModel` keys the VM by class within the store).
// Result: pushing the second instance reuses the first's VM and its baked-in `@Assisted
// gameId`. Override `key` for every parameterized screen to embed the args so each instance
// gets its own store + its own VM.
private data class GameDetailDeepScreen(val gameId: Long) : DestinationScreen {
    override val destination: Any get() = GameDetail(gameId)

    override val key: ScreenKey = "GameDetail:$gameId"

    @Composable override fun Content() = ScreenScaffold {
        GameDetailRoute(gameId = gameId, onEvent = LocalChipboxEventSink.current)
    }
}

private data class ArtistDetailDeepScreen(val artistId: Long) : DestinationScreen {
    override val destination: Any get() = ArtistDetail(artistId)

    override val key: ScreenKey = "ArtistDetail:$artistId"

    @Composable override fun Content() = ScreenScaffold {
        ArtistDetailRoute(artistId = artistId, onEvent = LocalChipboxEventSink.current)
    }
}

private data class GamesForPlatformDeepScreen(val platform: Platform) : DestinationScreen {
    override val destination: Any get() = GamesForPlatform(platform)

    override val key: ScreenKey = "GamesForPlatform:${platform.name}"

    @Composable override fun Content() = ScreenScaffold {
        GamesForPlatformRoute(platform = platform, onEvent = LocalChipboxEventSink.current)
    }
}

private data class TracksForArtistDeepScreen(
    val artistId: Long,
    val artistName: String,
) : DestinationScreen {
    override val destination: Any get() = TracksForArtist(artistId, artistName)

    override val key: ScreenKey = "TracksForArtist:$artistId"

    @Composable override fun Content() = ScreenScaffold {
        TracksForArtistRoute(artistId = artistId, artistName = artistName, onEvent = LocalChipboxEventSink.current)
    }
}

// endregion
