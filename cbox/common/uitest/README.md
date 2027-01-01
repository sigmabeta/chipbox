# `:cbox:common:uitest`

> Cross-platform Compose UI-test harness that drives the real Chipbox UI over fakes, on desktop and on-device.

A test-only module (no main source — a Gradle path with no `:api` suffix). It
hosts the **real** `ChipboxAppUi` shell over a Metro graph of **fake** bindings,
exposes a small DSL for scripting screens, and ships the actual UI test specs.
The specs live in `src/jvmTest` (so Android Studio shows and runs them) and the
`sage.compose.uitest` plugin mirrors them onto **both** the `jvmTest` (desktop
unit) and `androidDeviceTest` (instrumented) trees, so the same scripts run in
both places.

> **For agents:** you **may add** new UI tests, but you **must not modify** any
> existing test — assertions, data, name, or structure. The tests are the source
> of truth, owned by humans. If your change breaks one, stop and report it.

## Contents

**Base harness / DSL**
- `ChipboxUiTest.kt` — the entry point `runChipboxUiTest { ... }` and the `ChipboxUiTest` class. Launches the shell (and `runChipboxUiTest(deepLink = "chipbox://...")` offers a launch link before it opens), then exposes the verbs specs use: navigation (`startAtScreen` builds the route's `chipbox://` link, decodes it with `ChipboxDeepLink` and offers it to the shell as a new Android intent does; destinations with no link on purpose — admin/debug screens, picker-mode `Playlists` — or whose link the native parser refuses (the Error Log) are offered directly as their `ShellTarget`, the same production entry point skipping the text form, after the `allowsNavigation` capability check; `startFromSession`, plus the `emitPlayback(ChipboxPlaybackState)`/`emitMetadata(track)` director emitters, which wait in real time until an open Now Playing screen has the emission but leave a held `mainClock` where it is, so a spec can step animations from the next frame), seeding (`seedGame`, `seedPlaylist`, `favoriteTrack`, lookups like `gameId`/`trackId`/`artistId`), scan driving (`beginScan`/`scanReadingFile`/`completeScan`/`failScan`), interaction (`click*`, `typeSearch`, `clickTag`), and typed assertions (`assertTitle`, `assert*ItemDisplayed`, `assertSectionHeader`, `assertContentDescription`, `assertTabSelected`, `assertNavigationEvent*`, `assertDirectorReceived*`, `assertStartedSession`, and what the director got: `directorRemovals`/`directorSeeks`).

**Test app graph + DI**
- `harness/TestAppGraph.kt` — a Metro `@DependencyGraph(AppScope::class)` (extends `ViewModelGraph`) that provides the leaf bindings a real screen's ViewModel needs, all backed by fakes: `RandomMemoryRepository` (deterministic seed-1234 library of 10 games / 50 tracks / 5 artists), `FakeDirector`, `CountingScanner`, fake favorites/playlists/settings/debug repos, SAGE's `FakeTelemetryConsent` and `FakeTelemetry` (exposed as `fakeTelemetryConsent` / `fakeTelemetry`, read by the `storedTelemetryConsent()` / `recordedScreenViews()` / `assertCheckboxRow()` verbs), a `FakeFileSystem`, the **real** composeResources-backed `StringProvider` (a `MapStringProvider` preloaded via SAGE's `loadStringTable`), and `ScanRefreshInterval(0)` (disables the Home scan-status card's `sample` throttle so scan assertions don't race the next sampled frame). `createTestAppGraph()` builds a fresh one per test.
- `TestAppGraph` lists SAGE's opt-in `ViewModelFactoryBindings` container, which binds the `MetroViewModelFactory` backing `metroViewModel<T>()` in hosted screens, populated by every `@ContributesIntoMap` ViewModel on the test classpath.

**Host, shared verbs, failure artifacts, observe delay**
- All of these come from SAGE's `:testing:uitest-harness` (`runSageUiTest`, `SageUiTest`): the lifecycle/ViewModel-store/logger host, `click*`/`assert*`/`waitForContent*`/`scrollToTag` verbs, the semantics-dump + PNG failure artifacts (desktop `build/uitest-failures`; device AGP `additionalTestOutputDir`), and the observe delay. `ChipboxUiTest` extends `SageUiTest` and adds only chipbox's seeding and domain verbs. The delay is still set with `-Pchipbox.uitest.actionDelayMs` (`sageComposeUiTest { propertyPrefix("chipbox.uitest") }`).

- `harness/DeviceContext.kt` (`androidDeviceTest` only) — chipbox's own binding: contributes the instrumentation's target `Context` to the test graph, which the Android-only bindings on the device classpath (the folder picker's storage-volume provider) need.
- `harness/DeviceStorageAccess.kt` (`androidDeviceTest` only) — grants the storage access the folder picker checks before each device spec (`MANAGE_EXTERNAL_STORAGE` on API 30+, `READ_EXTERNAL_STORAGE` below) so specs normally see the picker rather than its permission prompt. Exposes helpers to suspend that up-front grant and to grant access mid-spec, for specs that exercise the permission flow itself. It never revokes: the test APK shares the instrumentation's process, and Android kills a package whose storage access is taken away (API 30+ `MANAGE_EXTERNAL_STORAGE` leaving "allow", or a `READ_EXTERNAL_STORAGE` revoke below 30). Granting does not kill.
- `harness/DeviceImeWindow.kt` (`androidDeviceTest` only) — configures Compose's test activity edge-to-edge like the app's `MainActivity` before the shell is hosted, and reads the real IME inset and window geometry from the root window insets so device-only specs can assert keyboard clearance.

**Test specs** (`src/jvmTest/*Test.kt`, mirrored to `androidDeviceTest`)
- The actual UI test cases — do not modify them. They cover browse flows (`BrowseAllTracksTest`, `BrowseByArtistTest`, `BrowseByGameTest`, `BrowseByPlatformTest`, `GamesForPlatformTest`, `GameDetailHarnessTest`), playlists (`PlaylistsTest`, `PlaylistDetailTest`, `AddToPlaylistTest`), playback (`NowPlayingTest`, `NowPlayingTransportTest`, `MiniPlayerTransportTest`, `PlaybackStatusTest`, `DirectorRequestTest`), `SearchTest`, `FavoritesTest`, `SettingsTest`, library/management (`LibraryTest`, `ManageLibraryTest`, `FolderPickerTest`), scan status (`RescanStatusTest`, `ScanStatusModuleTest`, `ScanStatusCardOpenTest`), debug screens (`CrashLogTest`, `ErrorLogTest`, `ComponentLibraryTest`), launch links (`DeepLinkTest`: a tab with its selection, a detail link with Back to Home, and an unlinkable link leaving Home shown), the full shell (`FullShellHarnessTest`, `StartAtScreenTest`, `SmokeTest`), and supporting fixtures (`SectionHeaderTest`, `ClickItemTest`, `SecondScreenDataTest`, `SecondGameDetailDataTest`, `RandomMemoryRepositoryTest`).

**Device-only specs** (`src/androidDeviceTest/*Test.kt`, not mirrored to desktop)
- `KeyboardOverlayTest` — on Search with a playing session and the real soft keyboard open, asserts the IME inset is visible and the mini-player and every bottom-bar tab sit at or above the keyboard top, with the search field and results visible above the mini-player. Checks the bottom bar on the compact phone layout; desktop `jvmTest` does not compile or run it (IME insets are zero on the host).
- `FolderPickerPermissionTest` — drives the folder picker's storage-access prompt: denied and granted paths on API 30+ (system All Files Access screen; the app op is granted through the instrumentation, so the Settings toggle tap itself is not exercised) and API < 30 (legacy runtime permission dialog answered through UiAutomator; both specs have passed on API 28 and API 29 emulators). Each spec needs storage access revoked when it starts, which only the host can do, so run them with `scripts/dev/uitest-permission-specs.sh`. Run any other way (for example inside the full `connectedAndroidDeviceTest`) after access was granted, they skip. Desktop `jvmTest` does not compile or run it.

## Why depend on this module

You don't depend on `:cbox:common:uitest` — nothing consumes it; it is the test
module itself. It pulls in `appui.api` (which `api`-exposes every feature `:real`
ViewModel) plus the `:fake` repositories and the real string provider, so the
`TestAppGraph` can satisfy every hosted screen's dependencies.

## Running it

```sh
# Desktop (JVM unit-test tree)
./gradlew :cbox:common:uitest:jvmTest

# Desktop at a phone's layout size (Pixel 7 here; take the system bars off the height)
./gradlew :cbox:common:uitest:jvmTest -Psage.uitest.viewport=1080x2220@2.625

# Compile the Android device-test sources only (no device needed; the root task covers every module)
./gradlew deviceTestCompile

# On-device (instrumented), with an observe-delay to watch each action
./gradlew :cbox:common:uitest:connectedAndroidDeviceTest -Pchipbox.uitest.actionDelayMs=1500

# The storage-permission specs: one instrumentation per spec, storage access revoked from the host
# first (ANDROID_SERIAL pins the phone)
scripts/dev/uitest-permission-specs.sh
```

A spec, for reference (do not edit existing ones):

```kotlin
@Test
fun opensGameDetail() = runChipboxUiTest {
    startAtScreen(GameDetail(gameId("Iron Quest")))
    assertTitle("Iron Quest")
    assertSectionHeader("Songs")
}
```

`-Pchipbox.uitest.actionDelayMs` inserts a real pause before each click and at
the end of a test (routed in as a JVM system property on desktop and an
instrumentation arg on-device). On desktop, failure artifacts land in
`build/uitest-failures`.

## Module facts

- **Plugin:** `sage.kmp` + `sage.compose.uitest` (the shared rails) + `metro` +
  `chipbox.plugins.kmp.test`
- **Targets:** Android device-test (`androidDeviceTest`) + JVM (`jvmTest`); no JS
- **Source set:** `jvmTest` (canonical specs + harness, mirrored to
  `androidDeviceTest`), `androidDeviceTest` (device harness bindings + device-only IME and
  permission specs; adds `androidx.test.uiautomator`, `androidx.activity.compose`,
  `androidx.core.ktx`)
- **SAGE/module dependencies:** `appui.api`; `capabilities.api`; `webroutes` (the `chipbox://` link codec); SAGE `ui.tabShell` (`ShellDeepLinkSource`); feature `:real`/`:api`
  (`gameDetail`, `artistDetail`, `favorites`, `playlists`, `playlistDetail`);
  the `:api` + `:fake` pairs for repository, history, favorites, playlists,
  director, settings, contentsource, scanner, debug, debugInfo; `strings:api` +
  `strings:real`; SAGE `di`/`logging`/`appinfo`/`ui.strings`/`ui.stringResources`/`ui.perfCompose`,
  `metrox.viewmodel`, lifecycle-runtime-compose, okio fake filesystem
