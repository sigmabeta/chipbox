# `:cbox:common:appui:api`

> The Chipbox app shell — the cross-platform `ChipboxAppUi()` composable, its
> chrome/tab scaffold, and the Voyager screen registry that maps every feature
> route key to a `Screen`.

This is the host UI module shared by Android `MainActivity` and JVM
`DesktopMain`. It owns the outer Voyager `Navigator`, the three root tabs
(Home / Library / Search) with their per-tab back stacks, the top bar (SAGE's `SageTopBar`) +
`NavigationSuiteScaffold` + mini-player chrome, the back-routing logic (system
back, up arrow, mouse back-button, keyboard Escape/Backspace), and the
`screenFor(destination)` table that turns each feature's route key into a
Voyager `Screen`. Despite the `:api` suffix this is mostly composables and shell
logic, not pure types; it's the single place all features are wired together for
DI aggregation and navigation.

## Contents

Grouped by role (commonMain unless noted):

- **App composable** — `ChipboxAppUi.kt`: the public `ChipboxAppUi(...)` entry
  point. Resolves `ChipboxAppUiViewModel`, applies `AppTheme`, provides every
  composition local, owns the outer `Navigator(ChipboxTabsScreen)`, and drains
  the VM's `effects` flow into `buildOuterSink(...)` (snackbars, open-URL,
  clipboard, chrome toggles). Platform side effects (open URL, copy to clipboard)
  arrive as host-supplied callbacks so the composable stays in `commonMain`.
  Its `capabilities: AppCapabilities` parameter (default: the full desktop
  surface) sets the host's visible surface.

- **Capability policy** — `AppCapabilitiesPolicy.kt`: `LocalAppCapabilities`. The
  snackbar copy shown when a `PickFolder` event reaches a host that does not manage
  its own library is the localized `ChipboxStringId.APPUI_SERVER_MANAGED_LIBRARY`
  (same string-resource path as Home's copy). The `allowsNavigation(destination)` guard itself lives in
  `:cbox:common:webroutes` (`NavigationPolicy.kt`) so the browser's URL decoder and the
  in-app sinks share one policy: library-administration destinations require
  `canManageLibrary`; Playback Status / Crash Log / Component Library require
  `showDebugSection`; Error Log requires `showErrorLog` only. Component Library is a single
  route key (`ComponentLibrary`) mapped to one screen: SAGE's gallery switches layouts in place.

- **Browser-history seam** — `BrowserNavigation.kt`: `ShellTab`, `ShellTarget`
  (`Tab` / `Deep`), and typealiases of SAGE's web-shell interfaces over `ShellTarget`:
  `ShellNavigation` (host → shell: apply a decoded target) and `BrowserNavigation`
  (shell → host: `onRouteChanged` reports a forward push or an in-place pop, ask
  whether browser history owns an in-app Back, announce readiness).
  `ChipboxBrowserNavigation.kt`: `chipboxBrowserNavigation(history, capabilities)` builds the
  bridge, SAGE's `BrowserHistoryBridge` with Chipbox's route codec (`:cbox:common:webroutes`),
  the `chipbox` state tag and `?api=` kept on every written URL; the web host passes it in. Provided by
  `ChipboxAppUi(browserNavigation = …)`; null on desktop/Android and in UI tests that
  don't assert URLs, so their behaviour is unchanged.

- **Shell / chrome** — `ChipboxNavHost.kt`: `ChipboxTabsScreen` (root of the
  outer Navigator) renders `ChipboxTopBar`, `NavigationSuiteScaffold`
  (bar vs. rail by width), mini-player overlay, the `TabNavigator`, the single
  `LocalAppActionSink` back handler, tab-switch animation (`AnimatedCurrentTab`, SAGE's tab-switch spec stretched by `LocalAnimationScale`),
  the nav items, and `buildOuterSink(...)`. The bar re-expands on every route change through
  SAGE's `ReExpandTopBarOnRouteChange`.

- **Top bar** — `ChipboxTopBar.kt`: SAGE's `SageTopBar` with a centred title, a back arrow or
  the menu button at the start, both named for accessibility
  (`ACCY_CDESC_TOPBAR_BACK` / `ACCY_CDESC_TOPBAR_MENU`). `ChipboxTopBarTest` pins the names
  and the centring.

- **ViewModel** — `ChipboxAppUiViewModel.kt`: `@ContributesIntoMap` singleton VM
  that exposes theme mode, brand/plain fonts, `isDebugBuild`, and
  `forceFakeImages` as `StateFlow`s for the theme, tracks `currentRoute`, records
  Telemetry's `screen_view` through `onScreenShown(target)` (called from `ChipboxNavHost`'s
  route-change effect with the shell's current `ShellTarget`: a tab root as `Home` /
  `Library` / `Search`, a deep screen as its route key; the one observation point for list
  and freeform screens alike), and
  forwards screen events (`SageEvent`s; chipbox's own are `ChipboxEvent`s) through
  `handleEvent` → `effects`. Also
  declares `LocalChipboxAppUiViewModel` so the shell reaches the same instance.

- **Navigation / screen registration** — `ChipboxScreens.kt`: `screenFor(destination)`
  (the route-key → `Screen` table, `error()`s on unknown), the three `Tab`s and
  their `TabNavigatorContent` (each owns a `Navigator`, rebinds the event sink,
  routes `DeviceBack`), the tab-root and "deep" `Screen` objects, parameterized
  `Screen`s with distinct keys (`GameDetail:$id`, etc.), and the `TablessScreen`
  marker (NowPlaying).

- **Composition locals / state holders** — `ActiveTabNavigator.kt`
  (`ActiveTabNavigator` + `TabRouter`, exposing the active tab's `Navigator` /
  the `TabNavigator` to the shell back handler; the former also records the route
  key behind each pushed `Screen` so an in-app pop can name its new top),
  `AppActionSink.kt`
  (`LocalAppActionSink`), `AppSnackbarHostState.kt` (`LocalAppSnackbarHostState`),
  `BrowserNavigation.kt` (`LocalBrowserNavigation` + the browser seam above),
  `ActiveTabDestinations.kt` (`LocalActiveTabDestinations` + `LocalNavigationObserver`
  — programmatic-navigation / observation seams for UI tests + future deep-links),
  `PlatformBackKeys.kt` (`LocalPlatformBackKeys`).

- **Platform expect/actual** — `BackMouseButton.kt` (`Modifier.backMouseButton`;
  JVM is SAGE's `backMouseButton` (`:common:ui:desktop-window`), JS watches the pointer
  back-button itself, Android is a passthrough since it arrives as `KEYCODE_BACK`).
  Actuals live in `androidMain` / `jvmMain` / `jsMain`.
  The per-screen `ViewModelStore` (`WithPerScreenViewModelStore`) and
  `LocalScreenLifecycleOwner` come from SAGE's `:common:ui:voyager`.

- **Tests** — `commonTest/ChipboxAppUiViewModelTest.kt` covers the VM's flows,
  `handleEvent` and the `screen_view` mapping; `commonTest/AppCapabilitiesPolicyTest.kt` covers the
  capability → destination policy (defaults allow everything; the web policy
  blocks library/debug destinations but keeps Error Log). `jsTest` is
  **disabled** (see the long note in `build.gradle.kts`): the top-level
  `staticCompositionLocalOf` declarations drag in Skiko, whose JS distribution
  has no Node loader; the VM is covered on JVM.

## Why depend on this module

The two host apps (`apps/android`, `apps/jvm`) depend on this module and call
`ChipboxAppUi(...)`. Beyond the composable, this module is the **Metro aggregation
hub**: it pulls in every feature's `:real` module as `api()` (not
`implementation()`) so each feature's `@ContributesIntoMap` ViewModel binding is
re-exposed to the app graph's FIR pass — without `api()`, Metro doesn't see the
hints in the app module and VMs crash at runtime with `Unknown model class`.
`api()` on the feature `:real`s also transitively exposes their `:api` route-key
markers that `ChipboxScreens` references. Adding a new screen means adding a
`when` arm to `screenFor(...)` here and wiring its `:real` as `api()`.

## Using it

```kotlin
// Android MainActivity (and JVM DesktopMain) call the same composable:
setContent {
    ChipboxAppUi(
        onOpenUrl = { url -> startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) },
        onCopyToClipboard = { label, text ->
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        },
        // Optional: window/activity back keys, programmatic nav, a nav observer.
        backKeyEvents = null,
        activeTabDestinations = null,
        onNavigate = null,
        // Web only: mirror routes into window.history and apply popstate/deep links.
        browserNavigation = null,
        // Defaults to the full desktop surface; the browser passes the web graph's caps.
        capabilities = AppCapabilities.Default,
    )
}
```

Registering a new screen is a one-line `when` arm in `screenFor(...)`:

```kotlin
internal fun screenFor(destination: Any): Screen = when (destination) {
    Home -> HomeDeepScreen
    is GameDetail -> GameDetailDeepScreen(destination.id) // parameterized → distinct key
    // …
    else -> error("No Voyager Screen registered for destination $destination")
}
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `sage.compose.kmp` + `metro` +
  `chipbox.plugins.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js` (`jsTest`
  disabled — Skiko/Node, see `build.gradle.kts`)
- **Source set:** `commonMain` (most code) + `androidMain` / `jvmMain` / `jsMain`
  (`backMouseButton` actuals) + `commonTest`
- **SAGE/module dependencies:** every feature `:real` wired as `api()` (home,
  library, search, settings, nowplaying, browse-*, favorites, playlists,
  game/artist-detail, manage-library, folder-picker, rescan-status, and the
  debug-gated playback-status / error-log / crash-log / component-library);
  `api(:cbox:common:player-status:api)`; `:cbox:common:ui:chrome:api`,
  `:cbox:common:ui:components:api`, `:cbox:common:ui:list:api`,
  `:cbox:common:ui:theme:api`, `:cbox:common:appcomm:api`,
  `:cbox:common:capabilities:api`, `:cbox:common:webroutes` (route<->URL
  targets + the shared `allowsNavigation` policy), `:cbox:common:strings:api`,
  `:cbox:common:settings:api`, `:cbox:common:debug:api`, `:cbox:common:models:api`;
  `sage.common.di`, `sage.common.appinfo`, `sage.common.ui.listScreens`,
  `sage.common.ui.iconsReal`; Voyager (navigator / tab-navigator / transitions /
  screenmodel), Metro-X viewmodel, JetBrains Compose adaptive navigation-suite.
  Also `:cbox:common:telemetry:api` (`ChipboxTelemetry`, for `screen_view`).
  Test: `:cbox:common:settings:fake`, `:cbox:common:debug:fake`, `:cbox:common:telemetry:fake`.
