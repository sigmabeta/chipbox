package net.sigmabeta.chipbox.common.appui.api

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScope
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.tab.Tab
import cafe.adriel.voyager.navigator.tab.TabNavigator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import net.sigmabeta.chipbox.appcomm.ChipboxEvent
import net.sigmabeta.chipbox.capabilities.AppCapabilities
import net.sigmabeta.chipbox.features.nowplaying.NowPlaying
import net.sigmabeta.chipbox.features.settings.Settings
import net.sigmabeta.sage.appcomm.ActionSink
import net.sigmabeta.sage.appcomm.SageAction
import net.sigmabeta.sage.ui.Icon as SageIcon
import net.sigmabeta.sage.ui.vector
import net.sigmabeta.chipbox.common.playerstatus.api.PlayerStatus
import net.sigmabeta.chipbox.common.playerstatus.api.PlayerStatusReservedHeight
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalChipboxEventSink
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalChromeController
import net.sigmabeta.chipbox.common.ui.chrome.api.LocalTitleBarController
import net.sigmabeta.sage.ui.composables.CrossfadeText
import net.sigmabeta.sage.ui.composables.LocalAnimationScale
import net.sigmabeta.sage.ui.composables.tabSwitchSpec
import net.sigmabeta.sage.ui.composables.tabSwitchTransition
import net.sigmabeta.sage.ui.composables.ReExpandTopBarOnRouteChange
import net.sigmabeta.sage.ui.composables.rememberTopBarScroll
import net.sigmabeta.sage.ui.composables.topBarNestedScroll
import net.sigmabeta.sage.ui.composables.showSageSnackbar
import net.sigmabeta.chipbox.webroutes.allowsNavigation
import net.sigmabeta.sage.appcomm.SageEvent
import net.sigmabeta.sage.ui.list.LocalListBottomInset
import net.sigmabeta.sage.ui.list.LocalListSideInsets

private val NAV_RAIL_MIN_WIDTH = 552.dp

/** The [SageEvent.NavigateBack] source for a back the shell escalates to the outer Navigator. */
private const val BACK_EVENT_SOURCE = "Shell"

/**
 * Root of the outer Voyager Navigator owned by [ChipboxAppUi]. Renders the chrome
 * (TopAppBar + NavigationSuiteScaffold + PlayerStatus overlay) and a [TabNavigator] for
 * the top-level tabs (Home/Library/Search). Settings is reached via the top-bar
 * hamburger button (see [ChipboxTopBar]), pushed onto the active tab's deep stack.
 *
 * Deep navigation *within* a tab is handled by each tab's inner Navigator (see
 * `TabNavigatorContent` in [ChipboxScreens]); the inner sink rebind there short-circuits
 * `NavigateTo` / `NavigateBack` to the tab's own stack before the outer sink ever sees
 * the event. [NowPlayingScreen] is pushed onto the active tab's inner Navigator too, so it
 * renders *inside* this Scaffold's content — [LocalChromeController] then hides the top bar
 * and PlayerStatus while leaving the nav bar in place (the pre-Voyager shell behavior).
 */
internal object ChipboxTabsScreen : Screen {
    override val key: ScreenKey = "ChipboxTabsScreen"

    @OptIn(ExperimentalMaterial3Api::class)
    @Suppress("LongMethod")
    @Composable
    override fun Content() {
        // Outer ChipboxEvent sink + shared SnackbarHostState live in [ChipboxAppUi]; the
        // sink survives tab switches and the Scaffold below renders the shared host.
        val outerSink = LocalChipboxEventSink.current
        val snackbarHostState = LocalAppSnackbarHostState.current

        // Tracks the active tab's inner Navigator so back routing can pop deep destinations
        // within a tab — see [ActiveTabNavigator] for the registration shape.
        val activeTabNavigator = remember { ActiveTabNavigator() }

        // Tracks the outer TabNavigator so the back handler (created here, outside the
        // TabNavigator content block) can read/mutate the current tab — see [TabRouter].
        val tabRouter = remember { TabRouter() }

        // The web host's browser-history bridge, if this host has one. Desktop/Android pass null,
        // so every report below compiles away to a no-op and nothing changes for them.
        val browserNavigation = LocalBrowserNavigation.current
        val shellNavigation = remember(activeTabNavigator, tabRouter) {
            ShellNavigationImpl(activeTabNavigator, tabRouter)
        }

        // Announce the shell once both navigators exist, so the host can apply a deep link or a
        // refreshed URL. Guarded by `shellAnnounced`: switching tabs replaces the active-tab
        // Navigator, and re-announcing would replay the initial target on every switch.
        val activeNavigator = activeTabNavigator.navigator
        val tabNavigator = tabRouter.tabNavigator
        var shellAnnounced by remember { mutableStateOf(false) }
        LaunchedEffect(browserNavigation, activeNavigator, tabNavigator) {
            if (!shellAnnounced && browserNavigation != null && activeNavigator != null && tabNavigator != null) {
                shellAnnounced = true
                browserNavigation.onShellReady(shellNavigation)
            }
        }
        DisposableEffect(browserNavigation) {
            onDispose { browserNavigation?.onShellDisposed() }
        }

        // The shell's current location as a browser target: the active tab root, or the route key
        // that produced the top deep screen (null when it was pushed without a route key).
        val currentTarget: () -> ShellTarget? = remember(activeTabNavigator, tabRouter) {
            {
                val tabNav = tabRouter.tabNavigator
                val nav = activeTabNavigator.navigator
                if (tabNav == null || nav == null) {
                    null
                } else {
                    val tab = tabNav.current.asShellTab()
                    val top = nav.lastItem
                    if (top.key == tabRootKey(tab)) {
                        ShellTarget.Tab(tab)
                    } else {
                        activeTabNavigator.destinations[top.key]?.let(ShellTarget::Deep)
                    }
                }
            }
        }

        // The single back-routing handler for the whole shell. Both back affordances report
        // *what happened* — `AppBack` from the TopAppBar up arrow, `DeviceBack` from each tab
        // Navigator's `onBackPressed` (see `TabNavigatorContent`) — and this decides the
        // navigation: pop the active tab's deep stack, else (if on a non-Home tab root)
        // switch to the Home tab, else fall back to the outer Navigator.
        val appActionSink = remember(
            activeTabNavigator,
            tabRouter,
            outerSink,
            browserNavigation,
            currentTarget,
        ) {
            ActionSink { action ->
                when (action) {
                    SageAction.AppBack, SageAction.DeviceBack -> {
                        // Browser history is the source of truth on web: when it has an app entry
                        // behind this one, let it drive the pop (the resulting popstate applies
                        // the target). Escape/up-arrow/device-back all funnel here.
                        if (browserNavigation?.onBackRequested() != true) {
                            val tabNav = activeTabNavigator.navigator
                            val outerTabNav = tabRouter.tabNavigator
                            when {
                                tabNav != null && tabNav.canPop -> {
                                    tabNav.pop()
                                    currentTarget()?.let { browserNavigation?.onRouteChanged(it, push = false) }
                                }

                                outerTabNav != null &&
                                    outerTabNav.current.key == SearchTab.key -> {
                                    tabNav?.popAll()
                                    outerTabNav.current = HomeTab
                                    browserNavigation?.onRouteChanged(
                                        ShellTarget.Tab(ShellTab.HOME),
                                        push = false,
                                    )
                                }

                                else -> outerSink(SageEvent.NavigateBack(source = BACK_EVENT_SOURCE))
                            }
                        }
                    }

                    else -> Unit
                }
            }
        }

        // Peripheral "back" inputs (Escape, Backspace, mouse back button) feed the same handler as
        // the TopAppBar up arrow and Android system back. Keyboard keys arrive as a flow from the
        // platform's window/activity-level handler (see [LocalPlatformBackKeys]) so they work any
        // time the window is focused; the mouse back button is handled in-composition below (pointer
        // events don't need focus).
        val onBack = remember(appActionSink) { { appActionSink.sendAction(SageAction.DeviceBack) } }
        val platformBackKeys = LocalPlatformBackKeys.current
        if (platformBackKeys != null) {
            LaunchedEffect(platformBackKeys, onBack) {
                platformBackKeys.collect { onBack() }
            }
        }

        // Programmatic navigation into the active tab (UI tests / future deep-links) — push each
        // requested destination onto the active tab's Navigator, the same place an in-tab
        // `NavigateTo` lands, so the pushed screen renders with this scaffold's chrome around it.
        // See [LocalActiveTabDestinations].
        val activeTabDestinations = LocalActiveTabDestinations.current
        val navigationObserver = LocalNavigationObserver.current
        val capabilities = LocalAppCapabilities.current
        if (activeTabDestinations != null) {
            LaunchedEffect(
                activeTabDestinations,
                activeTabNavigator,
                navigationObserver,
                browserNavigation,
                capabilities,
            ) {
                activeTabDestinations.collect { destination ->
                    if (capabilities.allowsNavigation(destination)) {
                        val navigator = activeTabNavigator.navigator ?: return@collect
                        val screen = screenFor(destination)
                        activeTabNavigator.destinations[screen.key] = destination
                        navigationObserver?.invoke(destination)
                        navigator.push(screen)
                        browserNavigation?.onRouteChanged(
                            ShellTarget.Deep(destination),
                            push = true,
                        )
                    }
                }
            }
        }

        val titleBar = LocalTitleBarController.current.state
        val chrome = LocalChromeController.current.state

        val topBarScroll = rememberTopBarScroll()

        // Held as a State object, not read here: only [PlayerStatusListInset] reads it, so the mini
        // player appearing or hiding recomposes that provider and the lists under it, not this shell.
        val playerStatusVisible = remember { mutableStateOf(false) }

        // `BoxWithConstraints` is the cross-platform replacement for
        // `LocalConfiguration.current.screenWidthDp` (Android-only) — the latter has no
        // analog on the JVM/desktop target. The reported `maxWidth` is the available width
        // inside this composable, which is the full window once `Box` fills it.
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .backMouseButton(onBack),
        ) {
            val layoutType = if (maxWidth >= NAV_RAIL_MIN_WIDTH) {
                NavigationSuiteType.NavigationRail
            } else {
                NavigationSuiteType.NavigationBar
            }

            CompositionLocalProvider(
                LocalActiveTabNavigator provides activeTabNavigator,
                LocalAppActionSink provides appActionSink,
            ) {
                TabNavigator(HomeTab) { tabNavigator ->
                    // Expose the TabNavigator to [appActionSink] so back-handling above can
                    // read the current tab and switch tabs.
                    DisposableEffect(tabNavigator) {
                        tabRouter.tabNavigator = tabNavigator
                        onDispose {
                            if (tabRouter.tabNavigator === tabNavigator) {
                                tabRouter.tabNavigator = null
                            }
                        }
                    }

                    // Re-extend the TopAppBar on *any* navigation — tab switch, deep push, or
                    // pop. Keyed on the active route (current tab + the active tab's top screen),
                    // so it fires whenever the visible screen changes, not just on tab switch.
                    // `lastItem` reads the tab Navigator's SnapshotStateList, so a push/pop within
                    // a tab recomposes this and re-runs the effect (the reactive read `navItems`
                    // already relies on).
                    val activeRouteKey = activeTabNavigator.navigator?.let { nav ->
                        "${tabNavigator.current.key}/${nav.lastItem.key}"
                    } ?: tabNavigator.current.key
                    // Push the visible route into the app-level VM so cross-cutting policy
                    // (e.g. event-honour decisions) can read it. The composed key carries
                    // both the active tab and the top of its deep stack.
                    val appUiViewModel = LocalChipboxAppUiViewModel.current
                    LaunchedEffect(activeRouteKey) {
                        appUiViewModel.setCurrentRoute(activeRouteKey)
                        // Telemetry's one screen_view observation point: every tab root and deep
                        // screen, list or freeform, passes through here once per change.
                        appUiViewModel.onScreenShown(currentTarget())
                    }
                    ReExpandTopBarOnRouteChange(topBarScroll, activeRouteKey)

                    // Selecting a tab clears that tab's stack and starts a new one. We pop the
                    // *outgoing* (currently active) tab to its root before switching: because
                    // every switch resets the tab being left, each tab's saved state stays at
                    // just its root, so the tab you arrive at is always fresh. Re-tapping the
                    // current tab pops it to root in place. `popAll()` keeps the root and —
                    // unlike `popUntilRoot()` — doesn't reach up into the tab/outer navigators.
                    val selectTab: (Tab) -> Unit = { target ->
                        activeTabNavigator.navigator?.popAll()
                        if (tabNavigator.current.key != target.key) {
                            tabNavigator.current = target
                        }
                        // Tab roots are history entries too (Library/Search/Home), so Back returns
                        // through them. Re-tapping the selected tab at its root encodes to the same
                        // URL and the host skips a duplicate entry.
                        browserNavigation?.onRouteChanged(
                            ShellTarget.Tab(target.asShellTab()),
                            push = true,
                        )
                    }

                    NavigationSuiteScaffold(
                        navigationSuiteItems = navItems(tabNavigator, activeTabNavigator, selectTab),
                        layoutType = if (chrome.showNavBar) {
                            layoutType
                        } else {
                            NavigationSuiteType.None
                        },
                    ) {
                        Scaffold(
                            topBar = {
                                ChipboxTopBar(
                                    title = titleBar.title.orEmpty(),
                                    shouldShowBack = titleBar.shouldShowBack,
                                    visible = chrome.showTopBar,
                                    scroll = topBarScroll,
                                    onBack = { appActionSink.sendAction(SageAction.AppBack) },
                                    onMenu = {
                                        activeTabNavigator.navigator?.push(SettingsDeepScreen)
                                        activeTabNavigator.destinations[SettingsDeepScreen.key] = Settings
                                        browserNavigation?.onRouteChanged(
                                            ShellTarget.Deep(Settings),
                                            push = true,
                                        )
                                    },
                                )
                            },
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            contentWindowInsets = WindowInsets(0, 0, 0, 0),
                            modifier = Modifier.topBarNestedScroll(topBarScroll),
                        ) { padding ->
                            // Lists read raw window insets, not the ones this scaffold consumes, so
                            // they're told which sides still need clearing for cutouts and a
                            // landscape navigation bar. While the rail is showing at the start edge
                            // it (and the TopAppBar, via the insets NavigationSuiteScaffold
                            // consumes) already clears Start, so only End is left.
                            val railShowing = chrome.showNavBar && layoutType == NavigationSuiteType.NavigationRail
                            val sideInsets = WindowInsets.safeDrawing.only(
                                if (railShowing) WindowInsetsSides.End else WindowInsetsSides.Horizontal,
                            )
                            CompositionLocalProvider(LocalListSideInsets provides sideInsets) {
                                PlayerStatusListInset(
                                    playerStatusVisible = playerStatusVisible,
                                    showPlayerStatus = chrome.showPlayerStatus,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(padding),
                                    ) {
                                        AnimatedCurrentTab(tabNavigator)
                                        AnimatedVisibility(
                                            visible = chrome.showPlayerStatus,
                                            enter = slideInVertically(initialOffsetY = { it }),
                                            exit = slideOutVertically(targetOffsetY = { it }),
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                // Clears the bottom bar and any side cutout or
                                                // landscape nav bar. Beside a rail, the Start inset the
                                                // scaffold already consumed isn't applied twice.
                                                .windowInsetsPadding(
                                                    WindowInsets.safeDrawing.only(
                                                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                                                    ),
                                                ),
                                        ) {
                                            PlayerStatus(
                                                onVisibleChange = { playerStatusVisible.value = it },
                                                // Push onto the *active tab's* inner Navigator so
                                                // NowPlaying renders inside this Scaffold's content
                                                // (nav bar stays; the chrome controller hides the
                                                // top bar + PlayerStatus) — the pre-Voyager shape.
                                                // No-op if no tab is registered yet.
                                                onClick = {
                                                    activeTabNavigator.navigator
                                                        ?.push(NowPlayingScreen)
                                                    activeTabNavigator.destinations[NowPlayingScreen.key] = NowPlaying
                                                    browserNavigation?.onRouteChanged(
                                                        ShellTarget.Deep(NowPlaying),
                                                        push = true,
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Provides [LocalListBottomInset] for [content]: room for the mini player (and the navigation bar
 * under it) while it is visible and [showPlayerStatus] allows it, otherwise none.
 *
 * The inset changes in one step, not in an animation. An animated inset relaid out every list
 * on each frame of the mini player's slide-in, at the moment playback starts. The visibility is
 * read here, from [playerStatusVisible], so a change recomposes this provider and the lists that
 * read the inset rather than the shell around it.
 */
@Composable
internal fun PlayerStatusListInset(
    playerStatusVisible: State<Boolean>,
    showPlayerStatus: Boolean,
    content: @Composable () -> Unit,
) {
    val navBarBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val bottomInset = if (playerStatusVisible.value && showPlayerStatus) {
        PlayerStatusReservedHeight + navBarBottomInset
    } else {
        0.dp
    }
    CompositionLocalProvider(LocalListBottomInset provides bottomInset, content = content)
}

/**
 * Renders the active tab's content, cross-fading between tabs on switch. Replaces Voyager's
 * [cafe.adriel.voyager.navigator.tab.CurrentTab], which swaps tabs with no transition. We
 * reuse Voyager's per-tab [TabNavigator.saveableState] (keyed by tab) so each tab keeps its
 * own saved state across the animation, exactly as `CurrentTab` does. The transition is SAGE's
 * tab switch (the outgoing tab slides down and fades out while the incoming one slides in from
 * the start edge), stretched by [LocalAnimationScale]; it is deliberately different from the
 * in-hierarchy horizontal slide.
 */
@Composable
internal fun AnimatedCurrentTab(tabNavigator: TabNavigator) {
    val density = LocalDensity.current
    val animationScale = LocalAnimationScale.current
    AnimatedContent(
        targetState = tabNavigator.current,
        contentKey = { it.key },
        transitionSpec = { tabSwitchTransition(tabSwitchSpec(animationScale), density) },
        label = "TabSwitch",
    ) { tab ->
        tabNavigator.saveableState("currentTab", tab) {
            tab.Content()
        }
    }
}

private fun navItems(
    tabNavigator: TabNavigator,
    activeTabNavigator: ActiveTabNavigator,
    onSelectTab: (Tab) -> Unit,
): NavigationSuiteScope.() -> Unit = {
    // A pushed [TablessScreen] (e.g. NowPlaying) isn't owned by any tab, so show no tab as
    // selected while one is on top of the active tab's stack. Reading the active navigator's
    // `lastItem` here keeps the highlight reactive to push/pop within the tab.
    val onTablessScreen = activeTabNavigator.navigator?.lastItem is TablessScreen
    AllTabs.forEach { tab ->
        item(
            selected = !onTablessScreen && tabNavigator.current.key == tab.key,
            onClick = { onSelectTab(tab) },
            // `Tab.options` is `@Composable get` — read it inside the composable closures
            // (icon/label), not in the outer non-composable lambda body.
            icon = { Icon(painter = tab.options.icon!!, contentDescription = null) },
            label = { CrossfadeText(tab.options.title) },
        )
    }
}

/**
 * Builds the outer (app-level) event sink: [ChipboxEvent]s plus SAGE's own
 * [SageEvent.NavigateBack] and [SageEvent.ShowSnackbar]. Platform-side effects come in as
 * callbacks ([onOpenUrl], [onCopyToClipboard]) so this composable lives in commonMain;
 * each host app fills in the Android (`Intent.ACTION_VIEW` / `ClipboardManager`) or
 * JVM (`Desktop.browse` / `Toolkit.getDefaultToolkit().systemClipboard`) implementation.
 *
 * `NavigateTo` / `NavigateBack` push/pop the *outer* Navigator — the per-tab sink
 * override in `TabNavigatorContent` short-circuits these for deep destinations so they
 * stay inside a tab; only screens explicitly pushed onto the outer Navigator
 * (NowPlaying) ride this sink for their own NavigateBack.
 *
 * [SageEvent] is open, so the dispatch ends in an `else` that hands anything else to
 * [onUnhandled] (the host logs it). `OuterSinkTest` names every [ChipboxEvent] so one that falls
 * through to that `else` fails a test instead of vanishing.
 */
@Suppress("LongParameterList")
internal fun buildOuterSink(
    snackbarHostState: SnackbarHostState,
    snackbarScope: CoroutineScope,
    capabilities: AppCapabilities,
    serverManagedLibraryMessage: String,
    onNavigateTo: (Any) -> Unit,
    onNavigateBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onCopyToClipboard: (label: String, text: String) -> Unit,
    onRequestMiniPlayerVisibility: (Boolean) -> Unit,
    onRequestTopBarVisibility: (Boolean) -> Unit,
    onUnhandled: (SageEvent) -> Unit,
): (SageEvent) -> Unit = { event ->
    when (event) {
        is ChipboxEvent.NavigateTo -> {
            if (capabilities.allowsNavigation(event.destination)) onNavigateTo(event.destination)
        }

        is SageEvent.NavigateBack -> onNavigateBack()

        is ChipboxEvent.OpenUrl -> onOpenUrl(event.url)

        is SageEvent.ShowSnackbar -> snackbarScope.launch {
            snackbarHostState.showSageSnackbar(event, SnackbarDuration.Short)
        }

        is ChipboxEvent.CopyToClipboard -> {
            onCopyToClipboard(event.label, event.text)
            snackbarScope.launch {
                snackbarHostState.showSnackbar(
                    message = "${event.label} copied to clipboard",
                    withDismissAction = true,
                    duration = SnackbarDuration.Short,
                )
            }
        }

        // Forwarded to the caller — the sink doesn't decide whether to honour the request.
        // Today the host (ChipboxAppUi) just sets the chrome controller's `showPlayerStatus`
        // unconditionally, but the indirection lets a future host gate it (e.g. ignore
        // hide-requests while a "pin mini-player" debug toggle is on).
        is ChipboxEvent.RequestMiniPlayerVisibility -> onRequestMiniPlayerVisibility(event.visible)

        is ChipboxEvent.RequestTopBarVisibility -> onRequestTopBarVisibility(event.visible)

        // Screen-local effects intercepted by their owning route (see SettingsRoute on Android —
        // SAF folder picker). On a host that does not manage its library there is nowhere for this
        // to go, so explain the server-side flow instead of silently dead-ending.
        ChipboxEvent.PickFolder -> if (!capabilities.canManageLibrary) {
            snackbarScope.launch {
                snackbarHostState.showSnackbar(
                    message = serverManagedLibraryMessage,
                    duration = SnackbarDuration.Short,
                )
            }
        }

        // SageEvent is open: a SAGE event chipbox does not act on is logged, not dropped silently.
        else -> onUnhandled(event)
    }
}

/**
 * The shell side of [BrowserNavigation]. The web host calls [navigateTo] from `popstate` and from
 * the initial canonicalisation; tab targets select a tab (clearing the outgoing stack, like tapping
 * the nav bar), deep targets pop the active tab to an existing screen when possible and push
 * otherwise (Forward to a screen the reset tab stack no longer holds).
 */
private class ShellNavigationImpl(
    private val activeTabNavigator: ActiveTabNavigator,
    private val tabRouter: TabRouter,
) : ShellNavigation {

    override fun navigateTo(route: ShellTarget) {
        when (route) {
            is ShellTarget.Tab -> selectTab(route.tab)
            is ShellTarget.Deep -> show(route.destination)
        }
    }

    private fun selectTab(tab: ShellTab) {
        val tabNavigator = tabRouter.tabNavigator ?: return
        activeTabNavigator.navigator?.popAll()
        val target = tab.toTab()
        if (tabNavigator.current.key != target.key) {
            tabNavigator.current = target
        }
    }

    private fun show(destination: Any) {
        val navigator = activeTabNavigator.navigator ?: return
        val screen = screenFor(destination)
        if (navigator.items.any { it.key == screen.key }) {
            navigator.popUntil { it.key == screen.key }
        } else {
            activeTabNavigator.destinations[screen.key] = destination
            navigator.push(screen)
        }
    }
}
