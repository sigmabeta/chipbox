package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.tab.Tab
import cafe.adriel.voyager.navigator.tab.TabOptions
import cafe.adriel.voyager.transitions.SlideTransition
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
import net.sigmabeta.chipbox.webroutes.allowsNavigation
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.sage.appcomm.ActionSink
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.ui.Icon as SageIcon
import net.sigmabeta.sage.ui.vector
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.chipbox.strings.api.text
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalChipboxEventSink
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalChromeController
import net.sigmabeta.chipbox.common.ui.chrome.api.ScreenChrome
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.ui.voyager.WithPerScreenViewModelStore

/**
 * Maps a `ChipboxEvent.NavigateTo(destination)` payload (still the existing `data object` /
 * `data class` markers in each feature's `:api`) to a Voyager [Screen]. Each anonymous
 * wrapper pulls [LocalChipboxEventSink] from the local tab Navigator scope and threads it
 * to the per-feature `XxxRoute` composable.
 *
 * Throws on unknown destinations rather than no-op'ing — silent navigation drops were a
 * frequent source of confusion under the AndroidX nav graph.
 */
internal fun screenFor(destination: Any): Screen = when (destination) {
    Home -> HomeDeepScreen
    Library -> LibraryDeepScreen
    Search -> SearchDeepScreen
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

/**
 * Composable scaffolding shared by every tab root and pushed screen: reset [ScreenChrome]
 * to its default on entry so a screen that wants non-default chrome can override it inside
 * `content` and its `LaunchedEffect` composes after this one (deterministic order across
 * navigation + config change — same invariant the AndroidX `chipboxComposable` wrapper kept).
 */
@Composable
private fun Screen.ScreenScaffold(content: @Composable () -> Unit) {
    val controller = LocalChromeController.current
    LaunchedEffect(Unit) { controller.set(ScreenChrome.Default) }
    // [WithPerScreenViewModelStore] gives each Screen its own ViewModelStore on JVM/JS (where
    // Voyager doesn't); androidMain is a passthrough since Voyager already does it via
    // AndroidScreenLifecycleOwner. Without this, all screens in the JVM Navigator share the
    // Window's ViewModelStore and `metroViewModel<VM>()` returns the same cached instance —
    // pushing GamesForPlatform(DREAMCAST) then GamesForPlatform(GENESIS) reuses Dreamcast.
    // Passing `this` (the Screen) lets the JVM/JS actual scope the store to the screen's
    // back-stack lifetime, so state survives navigating away and back (e.g. Home's modules,
    // Search's query) instead of being torn down the moment the screen stops being on top.
    WithPerScreenViewModelStore(this) {
        content()
    }
}

// region Tabs ----------------------------------------------------------------------------------

/**
 * Each [Tab] hosts its own [Navigator] so per-tab back stacks are preserved when the user
 * switches between tabs (AndroidX equivalent: `popUpTo(start) + saveState + restoreState`).
 * The tab rebinds [LocalChipboxEventSink] so feature VMs emitting `NavigateTo` / `NavigateBack`
 * push/pop the *local* tab Navigator while system events (snackbar/clipboard/openUrl/picker)
 * bubble to the app-level sink set up in [ChipboxTabsScreen].
 */
internal object HomeTab : Tab {

    override val key: ScreenKey = "HomeTab"

    override val options: TabOptions
        @Composable get() = TabOptions(
            index = HOME_TAB_INDEX,
            title = ChipboxStringId.APPUI_TAB_HOME.text(),
            icon = rememberTabIcon(SageIcon.Home.vector()),
        )

    @Composable
    override fun Content() {
        TabNavigatorContent(HomeTabRoot, ShellTab.HOME)
    }
}

internal object LibraryTab : Tab {

    override val key: ScreenKey = "LibraryTab"

    override val options: TabOptions
        @Composable get() = TabOptions(
            index = LIBRARY_TAB_INDEX,
            title = ChipboxStringId.APPUI_TAB_LIBRARY.text(),
            icon = rememberTabIcon(SageIcon.Library.vector()),
        )

    @Composable
    override fun Content() {
        TabNavigatorContent(LibraryTabRoot, ShellTab.LIBRARY)
    }
}

internal object SearchTab : Tab {

    override val key: ScreenKey = "SearchTab"

    override val options: TabOptions
        @Composable get() = TabOptions(
            index = SEARCH_TAB_INDEX,
            title = ChipboxStringId.APPUI_TAB_SEARCH.text(),
            icon = rememberTabIcon(SageIcon.Search.vector()),
        )

    @Composable
    override fun Content() {
        TabNavigatorContent(SearchTabRoot, ShellTab.SEARCH)
    }
}

internal val AllTabs: List<Tab> = listOf(HomeTab, LibraryTab, SearchTab)

private const val HOME_TAB_INDEX: UShort = 0u
private const val LIBRARY_TAB_INDEX: UShort = 1u
private const val SEARCH_TAB_INDEX: UShort = 2u

@Composable
private fun rememberTabIcon(imageVector: ImageVector) = rememberVectorPainter(imageVector)

/**
 * Per-tab Navigator that bridges [LocalChipboxEventSink] from the app-level outer sink
 * (provided in [ChipboxTabsScreen]) to one that pushes/pops the local tab Navigator.
 * `SlideTransition` matches the AndroidX nav-compose default forward/backward animation.
 *
 * `onBackPressed` routes the Android system back through [LocalAppActionSink] as a
 * `DeviceBack` instead of letting Voyager pop directly — so device back and the app-bar up
 * arrow (`AppBack`) share one handler. Returning `false` declines Voyager's built-in pop,
 * leaving the actual navigation to that handler. Voyager only invokes this while the tab
 * (or its parent) `canPop`, so at a tab root the system back still falls through to exit.
 */
@Composable
private fun TabNavigatorContent(root: Screen, shellTab: ShellTab) {
    val appActionSink = LocalAppActionSink.current
    Navigator(
        root,
        onBackPressed = {
            appActionSink.sendAction(SageAction.DeviceBack)
            false
        },
    ) { navigator ->
        val outerSink = LocalChipboxEventSink.current
        val activeTabNavigator = LocalActiveTabNavigator.current
        val navigationObserver = LocalNavigationObserver.current
        val browserNavigation = LocalBrowserNavigation.current
        val capabilities = LocalAppCapabilities.current

        // Expose this tab's Navigator to the chrome ([ChipboxTabsScreen]) so the shell's
        // back handler ([LocalAppActionSink]) can pop the deep stack from outside the tab's
        // scope. On tab switch, Voyager unmounts the old tab's UI (firing onDispose) before
        // mounting the new tab's, so the registration tracks the currently-rendered tab.
        DisposableEffect(navigator) {
            activeTabNavigator.navigator = navigator
            onDispose {
                if (activeTabNavigator.navigator === navigator) {
                    activeTabNavigator.navigator = null
                }
            }
        }

        // Report an in-app pop that the shell performed itself (the browser had no entry to go
        // back to). The host replaces the current history entry instead of adding one.
        val notifyPopped: () -> Unit = remember(
            browserNavigation,
            navigator,
            shellTab,
            activeTabNavigator,
            root,
        ) {
            {
                if (browserNavigation != null) {
                    val top = navigator.lastItem
                    val target = if (top.key == root.key) {
                        ShellTarget.Tab(shellTab)
                    } else {
                        activeTabNavigator.destinations[top.key]?.let(ShellTarget::Deep)
                    }
                    if (target != null) browserNavigation.onRouteChanged(target, push = false)
                }
            }
        }

        val sink: (SageEvent) -> Unit = remember(
            navigator,
            outerSink,
            appActionSink,
            navigationObserver,
            browserNavigation,
            notifyPopped,
            capabilities,
        ) {
            buildTabSink(
                navigator = navigator,
                activeTabNavigator = activeTabNavigator,
                outerSink = outerSink,
                appActionSink = appActionSink,
                navigationObserver = navigationObserver,
                browserNavigation = browserNavigation,
                notifyPopped = notifyPopped,
                capabilities = capabilities,
            )
        }
        CompositionLocalProvider(LocalChipboxEventSink provides sink) {
            SlideTransition(navigator)
        }
    }
}

/**
 * Builds a tab's event sink: [ChipboxEvent.NavigateTo] and [SageEvent.NavigateBack] push and pop
 * this tab's [navigator]; everything else bubbles to [outerSink].
 *
 * A top bar request only passes while this tab is the active one ([activeTabNavigator]). A tab
 * switch clears the tab being left while it is still on screen for the exit animation, so a root
 * that was under a deep screen composes again there; the Search root then asks to hide the top bar.
 * That request travels through the app's effects and lands after the arriving tab has reset the
 * chrome, so it would leave Home with no top bar. The arriving tab registers its navigator before
 * any screen's effect runs, so by the time the old root asks, its tab is no longer the active one.
 */
@Suppress("LongParameterList")
internal fun buildTabSink(
    navigator: Navigator,
    activeTabNavigator: ActiveTabNavigator,
    outerSink: (SageEvent) -> Unit,
    appActionSink: ActionSink,
    navigationObserver: ((Any) -> Unit)?,
    browserNavigation: BrowserNavigation?,
    notifyPopped: () -> Unit,
    capabilities: AppCapabilities,
): (SageEvent) -> Unit = { event ->
        when (event) {
            is ChipboxEvent.NavigateTo -> {
                if (capabilities.allowsNavigation(event.destination)) {
                    val screen = screenFor(event.destination)
                    activeTabNavigator.destinations[screen.key] = event.destination
                    navigationObserver?.invoke(event.destination)
                    navigator.push(screen)
                    // Mirror the push into the browser URL. The host skips the report when
                    // it is itself applying a popstate (see BrowserNavigation).
                    browserNavigation?.onRouteChanged(
                        ShellTarget.Deep(event.destination),
                        push = true,
                    )
                }
            }

            // VM-driven back: pop the deep stack if we can; otherwise escalate to
            // the shell back handler so we share its logic with system back / the
            // TopAppBar up arrow (Search tab root → Home, every other tab root → outer).
            // On web, browser history is the source of truth: if it has an app entry
            // behind us, the host runs history.back() and the popstate applies the pop.
            is SageEvent.NavigateBack -> {
                val browserHandled = browserNavigation?.onBackRequested() == true
                if (!browserHandled) {
                    if (navigator.pop()) {
                        notifyPopped()
                    } else {
                        appActionSink.sendAction(SageAction.AppBack)
                    }
                }
            }

            // Chrome belongs to the screen on show: drop a request from a tab that is leaving.
            is ChipboxEvent.RequestTopBarVisibility -> {
                if (activeTabNavigator.navigator === navigator) outerSink(event)
            }

            else -> outerSink(event)
        }
    }

// endregion

// region Tab root screens (top of each tab's per-tab back stack) -------------------------------

private object HomeTabRoot : Screen {
    override val key: ScreenKey = "HomeTabRoot"

    @Composable
    override fun Content() = ScreenScaffold {
        HomeRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object LibraryTabRoot : Screen {
    override val key: ScreenKey = "LibraryTabRoot"

    @Composable
    override fun Content() = ScreenScaffold {
        LibraryRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object SearchTabRoot : Screen {
    override val key: ScreenKey = "SearchTabRoot"

    @Composable
    override fun Content() = ScreenScaffold {
        SearchRoute(onEvent = LocalChipboxEventSink.current)
    }
}

// endregion

// region Shell tab mapping ----------------------------------------------------------------------

/** The Voyager [Tab] for a host-facing [ShellTab]. */
internal fun ShellTab.toTab(): Tab = when (this) {
    ShellTab.HOME -> HomeTab
    ShellTab.LIBRARY -> LibraryTab
    ShellTab.SEARCH -> SearchTab
}

/** The host-facing tab for a Voyager [Tab] (only the three shell tabs exist). */
internal fun Tab.asShellTab(): ShellTab = when (key) {
    LibraryTab.key -> ShellTab.LIBRARY
    SearchTab.key -> ShellTab.SEARCH
    else -> ShellTab.HOME
}

/** The [ScreenKey] of a tab's root screen, used to tell "at tab root" from "on a deep screen". */
internal fun tabRootKey(tab: ShellTab): ScreenKey = when (tab) {
    ShellTab.HOME -> HomeTabRoot.key
    ShellTab.LIBRARY -> LibraryTabRoot.key
    ShellTab.SEARCH -> SearchTabRoot.key
}

// endregion

// region Deep screens — pushed by `screenFor()` --------------------------------------------------

/**
 * `Home`/`Library`/`Search` as a *deep push* (not a tab switch): a VM emits
 * `NavigateTo(Library)` and the current tab's Navigator stacks the same root composable.
 * Rare in practice (TopLevelDestinations are usually reached via the tab bar), but kept
 * for parity with the AndroidX graph that registered them as composables. `Settings`
 * isn't a tab anymore — it's reached via the top-bar hamburger button, which pushes
 * [SettingsDeepScreen] onto the active tab's stack.
 */
private object HomeDeepScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        HomeRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object LibraryDeepScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        LibraryRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object SearchDeepScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        SearchRoute(onEvent = LocalChipboxEventSink.current)
    }
}

internal object SettingsDeepScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        SettingsRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Library-folder management, pushed from the Settings "Manage Library" row (which replaces the
 * "Add folder to library" row once at least one folder exists). Lists the user's folders and
 * removes one on tap; its own "Add folder to library" CTA reuses the SAF/Swing picker.
 */
private object ManageLibraryScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        ManageLibraryRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * In-app folder picker for platforms without (or opting out of) an OS-delegated picker — JVM and
 * pre-SAF Android. Self-contained: on "Add this folder" it commits the picked path to
 * [LibrarySource] and routes to [RescanStatusScreen] like ManageLibrary's `FolderPicked` flow.
 */
private object FolderPickerScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        FolderPickerRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Live scan progress, auto-pushed when a folder is added (from Settings or Manage Library, both of
 * which kick off a scan) and reachable from the Settings "scan in progress" row while a scan runs.
 */
private object RescanStatusScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        RescanStatusRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Debug-only playback diagnostics, reached from the Settings debug section (which is itself
 * gated behind the `shouldShowDebug` toggle). Always registered here — the route is only
 * reachable when the gated Settings row emits `NavigateTo(PlaybackStatus)`.
 */
private object PlaybackStatusScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        PlaybackStatusRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Debug-only error log, reached from the Settings debug section (gated behind `shouldShowDebug`).
 * Surfaces the Hatchet's in-memory recent-errors buffer; the route is only reachable when the
 * gated Settings row emits `NavigateTo(ErrorLog)`.
 */
private object ErrorLogScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        ErrorLogRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Debug-only crash log, reached from the Settings debug section (gated behind `shouldShowDebug`).
 * Surfaces the fatal-exception reports RealCrashReporter persisted to disk; the route is only
 * reachable when the gated Settings row emits `NavigateTo(CrashLog)`.
 */
private object CrashLogScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        CrashLogRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Debug-only component gallery, reached from the Settings debug section (gated behind
 * `shouldShowDebug`). A single screen: SAGE's component library switches list, grid and columns in
 * place, with Chipbox's own cards appended.
 */
private object ComponentLibraryScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        ComponentLibraryRoute(onEvent = LocalChipboxEventSink.current)
    }
}

/**
 * Marker for a pushed [Screen] that isn't owned by any tab. While one is on top of the
 * active tab's stack, the navigation bar shows no tab as selected (see `navItems` in
 * [ChipboxTabsScreen]) — the screen still lives in that tab's back stack; this only clears
 * the selected highlight.
 */
internal interface TablessScreen

/**
 * Pushed onto the *active tab's* inner Navigator (see `PlayerStatus.onClick` in
 * [ChipboxTabsScreen]) so it renders inside the tabs' Scaffold content — the pre-Voyager
 * shape. `NowPlayingRoute` sets [ScreenChrome] to hide the top bar + PlayerStatus while
 * leaving the nav bar, and the Scaffold's own snackbar slot renders snackbars, so this
 * screen needs neither its own bars nor its own host. As a [TablessScreen] it deselects all
 * tabs in the nav bar while it's on top.
 */
internal object NowPlayingScreen : Screen, TablessScreen {
    override val key: ScreenKey = "NowPlaying"

    @Composable override fun Content() = ScreenScaffold {
        NowPlayingRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object BrowseByGameScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        BrowseByGameRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object BrowseByPlatformScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        BrowseByPlatformRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object BrowseAllTracksScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        BrowseAllTracksRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object BrowseByArtistScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        BrowseByArtistRoute(onEvent = LocalChipboxEventSink.current)
    }
}

private object FavoritesScreen : Screen {
    @Composable override fun Content() = ScreenScaffold {
        FavoritesRoute(onEvent = LocalChipboxEventSink.current)
    }
}

// Browse mode and each picker invocation get distinct keys (so they don't share a ViewModelStore +
// its baked-in @Assisted pendingTrackIds) — see the GameDetailDeepScreen note.
private data class PlaylistsDeepScreen(
    val pendingTrackIds: List<Long>,
    val suggestedName: String?,
) : Screen {
    override val key: ScreenKey = "Playlists:${pendingTrackIds.hashCode()}:${suggestedName.hashCode()}"

    @Composable override fun Content() = ScreenScaffold {
        PlaylistsRoute(
            pendingTrackIds = pendingTrackIds,
            suggestedName = suggestedName,
            onEvent = LocalChipboxEventSink.current,
        )
    }
}

private data class PlaylistDetailDeepScreen(val playlistId: Long) : Screen {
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
private data class GameDetailDeepScreen(val gameId: Long) : Screen {
    override val key: ScreenKey = "GameDetail:$gameId"

    @Composable override fun Content() = ScreenScaffold {
        GameDetailRoute(gameId = gameId, onEvent = LocalChipboxEventSink.current)
    }
}

private data class ArtistDetailDeepScreen(val artistId: Long) : Screen {
    override val key: ScreenKey = "ArtistDetail:$artistId"

    @Composable override fun Content() = ScreenScaffold {
        ArtistDetailRoute(artistId = artistId, onEvent = LocalChipboxEventSink.current)
    }
}

private data class GamesForPlatformDeepScreen(val platform: Platform) : Screen {
    override val key: ScreenKey = "GamesForPlatform:${platform.name}"

    @Composable override fun Content() = ScreenScaffold {
        GamesForPlatformRoute(platform = platform, onEvent = LocalChipboxEventSink.current)
    }
}

private data class TracksForArtistDeepScreen(val artistId: Long, val artistName: String) : Screen {
    override val key: ScreenKey = "TracksForArtist:$artistId"

    @Composable override fun Content() = ScreenScaffold {
        TracksForArtistRoute(artistId = artistId, artistName = artistName, onEvent = LocalChipboxEventSink.current)
    }
}

// endregion
