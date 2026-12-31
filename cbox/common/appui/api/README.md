# `:cbox:common:appui:api`

> The Chipbox app shell — the cross-platform `ChipboxAppUi()` composable over
> SAGE's tab shell, and the Voyager screen registry that maps every feature
> route key to a `Screen`.

This is the host UI module shared by Android `MainActivity`, JVM `DesktopMain`
and the web entry point. It configures SAGE's `SageTabShell` (`:common:ui:tab-shell`)
with Chipbox's three tabs (Home / Library / Search), its top bar options and the
mini-player as the bottom overlay, and holds the `screenFor(destination)` table
that turns each feature's route key into a Voyager `Screen`. The shell itself —
per-tab back stacks, rail vs. bottom bar, insets, chrome, the Back policy, tab and
push animations — is SAGE's. Despite the `:api` suffix this is mostly composables
and wiring, not pure types; it's the single place all features are wired together
for DI aggregation and navigation.

## Contents

Grouped by role (commonMain unless noted):

- **App composable** — `ChipboxAppUi.kt`: the public `ChipboxAppUi(...)` entry
  point. Resolves `ChipboxAppUiViewModel`, applies `AppTheme`, provides the
  platform Back input, browser bridge and lifecycle locals, applies native launch
  links through SAGE's `ShellDeepLinkEffect` (`deepLinks: ShellDeepLinkSource?`),
  renders `ChipboxShell`,
  and drains the VM's `effects` flow into `buildOuterSink(...)` (snackbars,
  open-URL, clipboard, and navigation sent from outside a screen). Platform side
  effects (open URL, copy to clipboard) arrive as host-supplied callbacks so the
  composable stays in `commonMain`. Its `capabilities: AppCapabilities` parameter
  (default: the full desktop surface) sets the host's visible surface; the snackbar
  copy for a `PickFolder` on a host that does not manage its own library is
  `ChipboxStringId.APPUI_SERVER_MANAGED_LIBRARY`. The `allowsNavigation(destination)`
  guard lives in `:cbox:common:webroutes` (`NavigationPolicy.kt`) so the browser's URL
  decoder and the in-app sinks share one policy. Route changes reported by the shell
  feed `setCurrentRoute`, Telemetry's `screen_view` and the browser bridge's active tab.

- **Shell** — `ChipboxShell.kt`: `ChipboxShell` builds the three `ShellTab`s (keys
  `HomeTab` / `LibraryTab` / `SearchTab`), a centred top bar whose menu button pushes
  Settings, and the mini-player (`PlayerStatus`, pushing Now Playing) as the shell's
  `bottomOverlay`; the shell measures it and reserves its height for lists. Also
  `ChipboxShellHost` (what screens need from the app), `ShellNavigatorRef` (the shell's
  navigator for callers outside the shell), the route → route-key mapping used by
  telemetry, and `buildOuterSink(...)`.

- **List inset** — `PlayerStatusListInset.kt`: the shell animates its reserved overlay
  height, which relaid out the visible list on every frame of the mini-player's slide-in as
  playback starts. Each `ScreenScaffold` instead provides `LocalListBottomInset` through
  `PlayerStatusListInset`, which snaps between `PlayerStatusReservedHeight` and zero from the
  mini-player's reported visibility (`LocalPlayerStatusVisible`, a `State` only that provider
  reads). `PlayerStatusListInsetTest` pins the one-step change.

- **Navigation / screen registration** — `ChipboxScreens.kt`: `screenFor(destination)`
  (the route-key → `Screen` table, `error()`s on unknown), `tabKeyFor` (the tab-root
  route keys select their tab rather than push a copy), `ShellNavigator.open`, the
  per-screen `ScreenScaffold` and its sink (`buildScreenSink`: `NavigateTo` and SAGE's `LibraryScreenEvent` open,
  `NavigateBack` runs the shell's Back, a mini-player request hides the overlay for that
  screen only, everything else goes to the app), the tab roots and pushed screens.
  Pushed screens are `DestinationScreen`s that can name their route key; parameterized
  ones have distinct keys (`GameDetail:$id`, etc.) and value equality. Search's root
  hides the top bar and Now Playing hides the top bar and mini-player
  (`ShellChromeScreen`); Now Playing is a `TablessScreen` (its chrome is a documented exception
  to the shared UI guidelines; see `CODING_STANDARDS.md`). Settings is also a `TablessScreen`
  and renders SAGE's shared settings screen.

- **Browser-history seam** — `ChipboxBrowserNavigation.kt`: `ChipboxBrowserNavigation`
  (built by `chipboxBrowserNavigation(history, capabilities)`), SAGE's
  `BrowserHistoryBridge` over the shell's `ShellTarget` with Chipbox's route codec
  (`:cbox:common:webroutes`), the `chipbox` state tag and `?api=` kept on every written URL.
  A screen's URL names no tab, so it opens on the tab the shell is showing. The web host
  passes it as `ChipboxAppUi(browserNavigation = …)`; null on desktop/Android and in UI
  tests that don't assert URLs. `ChipboxTarget.toShellTarget(activeTabKey)` is the shared
  conversion from a decoded `ChipboxTarget` to the shell's `ShellTarget`, used here and by
  the native hosts' launch links (decoded with `ChipboxDeepLink` in `:cbox:common:webroutes`).
  Native hosts use the default Home tab, so a pushed screen opens on Home even when another tab is
  showing.

- **Platform Back** — `PlatformShellBack.kt` + actuals: the host's Escape/Backspace stream
  added to the platform's Back input (`BackKeysShellPlatformBack` over Android's system Back
  and the web's no-op); on JVM, SAGE's `DesktopShellPlatformBack`, which adds the mouse
  back button.

- **ViewModel** — `ChipboxAppUiViewModel.kt`: `@ContributesIntoMap` singleton VM
  that exposes theme mode (from SAGE's `GeneralSettingsManager`), brand/plain fonts,
  `isDebugBuild`, and `forceFakeImages` as `StateFlow`s for the theme, tracks `currentRoute`, reports
  Telemetry's `screen_view` through `onScreenShown(destination)` (a tab root as `Home` /
  `Library` / `Search`, a pushed screen as its route key;
  SAGE's `ScreenViewRecorder` counts it once it has stayed for half a second), shows every playback
  error (`Director.errorEvents()`) as a snackbar on whatever screen is open, and forwards screen events
  (`SageEvent`s; chipbox's own are `ChipboxEvent`s) through `handleEvent` → `effects`.

- **Tests** — `commonTest/ChipboxAppUiViewModelTest.kt` covers the VM's flows,
  `handleEvent` and `screen_view`; `commonTest/AppCapabilitiesPolicyTest.kt` covers the
  capability → destination policy. `jvmTest`: `ScreenSinkTest` (a screen's sink and the
  route → route-key mapping), `OuterSinkTest` (every `ChipboxEvent` reaches a named
  handler), `ChipboxBrowserNavigationTest` (URLs, `?api=`, history entries) and
  `PlayerStatusListInsetTest` (the list inset moves in one step). The full
  shell is driven by `:cbox:common:uitest`. `jsTest` is **disabled** (see the note in
  `build.gradle.kts`): Compose types drag in Skiko, whose JS distribution has no Node
  loader; the VM is covered on JVM.

## Why depend on this module

The host apps (`apps/android`, `apps/jvm`, `apps/js`) depend on this module and call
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
        // Optional: window/activity back keys, native launch links, a nav observer.
        backKeyEvents = null,
        deepLinks = null,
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
internal fun screenFor(destination: Any): DestinationScreen = when (destination) {
    Settings -> SettingsDeepScreen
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
  (`rememberPlatformShellBack` actuals) + `commonTest` + `jvmTest`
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
  `sage.common.ui.iconsReal`, `sage.common.ui.tabShell` + `sage.common.ui.navScaffold`
  (the shell), `sage.common.ui.voyager`; Voyager navigator (screens), Metro-X viewmodel.
  Also `:cbox:common:telemetry` (with it, SAGE's `ScreenViewRecorder` for `screen_view`) and
  `:cbox:common:player:director:api` / `:cbox:common:player:common:api` (playback errors).
  Test: `:cbox:common:settings:fake`, `:cbox:common:debug:fake`, `:cbox:common:player:director:fake`.
