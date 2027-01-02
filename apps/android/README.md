# `:apps:android`

> The Android app — the runnable APK that assembles every feature/`:di` module into one Metro `@DependencyGraph(AppScope)`.

The top of the Android dependency graph: a single-Activity Compose app that wires
the full Chipbox stack (repository, scanner, playback pipeline, history,
favorites, playlists, settings, content source) through Metro and renders the
shared `ChipboxAppUi`. Nothing depends on this module — it's the leaf that
produces the installable app.

## What this builds / how to run it

- **App target:** the `net.sigmabeta.chipbox` Android application (`minSdk 26`,
  `targetSdk 36`). Debug installs as `net.sigmabeta.chipbox.debug` so it can live
  alongside a release build; the artwork `ContentProvider` authority is derived
  from the applicationId at runtime so the two installs don't collide.
- **Build:** `./gradlew :apps:android:assembleDebug` (the debug APK; `release`
  and a profiling `benchmark` variant are also configured). Versioning comes from
  SAGE: `sage.compose.android.app` derives the release version code (SAGE's standard
  layout) and name (the tag itself) from the latest git tag, but only for a
  release workflow that sets `SAGE_RELEASE: 'true'` (as `release.yml` does). Every
  other build — debug, check builds, local builds — is `versionCode = 1` /
  `0.0.0-dev`, which keeps R8 and lint-vital cacheable; a release build on a tag push
  without the switch fails instead of shipping that version.
- The **`benchmark` variant** also seeds its library from a snapshot pushed to
  shared external storage (`/sdcard/Music/chipbox-test/`) at startup — see
  [`BenchmarkLibrarySeed`](src/main/kotlin/net/sigmabeta/chipbox/BenchmarkLibrarySeed.kt)
  and the `:device-bench` module. `buildConfigField("boolean", "BENCHMARK", …)` gates
  it to that variant. That variant also reports itself fully drawn the first time a
  grid cell composes (via `LocalFirstContentReporter`), so the `:device-bench` startup
  scenario can measure time-to-first-content.
- **R8:** SAGE's `sage.android.app` minifies and resource-shrinks `release` (and
  `benchmark`, which inherits it) by default, with `proguard-android-optimize.txt`,
  [`proguard-rules.pro`](proguard-rules.pro) and SAGE's shared rules (stack-trace
  attributes, `InnerClasses`, `Throwable` names, Voyager screen names). The module sets
  none of this itself. Debug is untouched. The rules file lists
  only what SAGE's shared rules and the libraries' own consumer rules don't cover, each
  with its reason: readable names for `net.sigmabeta.**` (log tags),
  resamplers and generator/speaker event types (the playback status screen and error
  messages show their `simpleName`), and the names (only) of the
  `@Serializable` route keys under `net.sigmabeta.chipbox.features`, which Telemetry's
  `screen_view` sends. The JNI emulators need no
  extra rule — the optimize defaults keep native-method classes/names, and the native
  code makes no JNI upcalls. If a change adds `external` funs, reflection
  (`Class.forName`, `getIdentifier`), `ServiceLoader`, or a persisted/displayed class
  name, re-audit and add a rule.
- **Retracing crashes:** the release build writes
  `apps/android/build/outputs/mapping/release/mapping.txt`; SAGE's `collectReleaseApks` gzips it
  as `chipbox-<version>-mapping.txt.gz` under `apps/android/build/outputs/release-apks/`, CI
  uploads it as
  the `release-mapping` artifact, and publishes it with the GitHub Release assets. To
  de-obfuscate a stack trace from a crash report (`CrashReport.stackTrace`) saved as
  `trace.txt`: `gunzip chipbox-<version>-mapping.txt.gz`, then
  `retrace mapping.txt trace.txt` (`cmdline-tools/latest/bin/retrace`, or
  `java -jar r8.jar retrace`). Use the mapping from the **same version** as the crashing
  APK.
- Don't boot an AVD to verify — build + lint, then hand device testing to the user.

## Entry points

- `ChipboxApplication` — the `Application`. Owns the `appGraph` (lazy
  `ChipboxAppGraph`), moves earlier versions' crash and Telemetry files out of the backup and then starts
  crash reporting and Telemetry (`startTelemetry()`) in `onCreate`, sets the artwork
  provider authority in `attachBaseContext`, and implements the narrow
  `ArtworkProviderGraph` / `ChipboxServiceGraph` faces that the
  `ContentProvider` / playback service cast to.
- `MainActivity` — the single `ComponentActivity`. Installs SAGE's shared launch
  theme (`installSplashScreen()` before `super.onCreate`), enables
  edge-to-edge (`ThemedSystemBars`, whose icon colours follow the app's own
  theme setting via `ChipboxAppUiViewModel.themeMode`), provides `LocalMetroViewModelFactory` / `LocalLogger`, installs the string
  and renderer locals via `ProvideChipboxText`, mounts `ChipboxAppUi`, binds the `MediaController` to
  `ChipboxPlaybackService` in `onStart` (ignoring a future cancelled by `onStop` before it connects
  and logging a real connection failure), and routes hardware back keys
  (Escape/Backspace) into the shell. It decodes native `chipbox://` launch links
  (scheme-only `VIEW`/`DEFAULT`/`BROWSABLE` intent filter, `launchMode="singleTop"`;
  a fresh `onCreate` with no saved state and no `FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY`
  — reopening a finished Activity from Recents is not a new link — and `onNewIntent`
  offer the intent's URI through `ChipboxDeepLink` to the shell's
  `MutableShellDeepLinkSource`; a link only navigates, and a plain launcher or other
  intent leaves the shell alone). Its
  manifest declares `android:theme="@style/Theme.Sage.Starting"` and
  `android:configChanges="allKnown"` so the launch window matches the theme and
  configuration changes are handled in place without recreating the Activity.

## The graph it assembles

`ChipboxAppGraph` (`di/ChipboxAppGraph.kt`) is the `@DependencyGraph(AppScope::class)`
root — it extends `ViewModelGraph` so `metroViewModel<T>()` resolves, exposes the
accessors the entry points read (`repository`, `director`, `libraryBrowser`,
`crashReporter`, etc.), and binds `Context` from `Application`. Its factory takes the `Application`,
the `AppInfo` (SAGE's `readAppInfo`) and the Telemetry endpoint. `AndroidAppModule`
is the `@ContributesTo(AppScope::class)` `@BindingContainer` supplying the
Android-specific bindings (`AndroidHatchet`, the `MapStringProvider`-backed `StringProvider`,
`LocalFileContentSource` as `LibrarySource`, `FileSystem.SYSTEM`). The crash reporter and store come from
SAGE's `CrashBindings`, over the directory `AndroidTelemetryBindings` names. Every other
binding comes from the contributed `:di` modules listed in `dependencies {}`.

Telemetry: the graph lists SAGE's `TelemetryBindings`, `StoredTelemetryConsentBindings`,
`CrashBindings` and `ExitInfoCrashBindings` (native crashes and ANRs, Android 11 and later);
[`:cbox:common:telemetry`](../../cbox/common/telemetry/README.md) has the reporter and the launch
order, and `di/AndroidTelemetryBindings.kt` what is Android's own: the OkHttp engine, and the queue
and crash files in `noBackupFilesDir`. `TelemetryFilesMove.kt` takes both out of `filesDir`, where
earlier versions kept them and Android backs them up. The endpoint and write token come from the
`telemetry.properties` asset SAGE's plugin generates (`telemetryEndpoint = true`) from
`SAGE_TELEMETRY_BUILD_URL` / `SAGE_TELEMETRY_BUILD_TOKEN`. Only the `release` build type gets them:
any other build, or one without them, sends nothing. Only release and nightly builds send Telemetry;
development builds never do. `scripts/ci/verify-silent-benchmark.sh` checks
that. See `PRIVACY.md`.

## Contents

| File | What it is |
| --- | --- |
| `ChipboxApplication.kt` | `Application`; owns `appGraph`, installs crash handler, sets artwork authority; seeds the benchmark library. |
| `BenchmarkLibrarySeed.kt` | `benchmark`-variant only: ingests the pushed library snapshot (fixed shared external storage location) at startup. |
| `TelemetryFilesMove.kt` | Moves earlier versions' crash reports and unsent Events out of Android's backup. |
| `MainActivity.kt` | Single `ComponentActivity`; mounts `ChipboxAppUi`, binds the media service. |
| `di/ChipboxAppGraph.kt` | `@DependencyGraph(AppScope)` root extending `ViewModelGraph`. |
| `di/AndroidAppModule.kt` | `@ContributesTo(AppScope)` `@BindingContainer` with Android-specific bindings. |
| `di/AndroidTelemetryBindings.kt` | What Telemetry and crash reporting need from Android: engine, device facts, and files in `noBackupFilesDir`. |
| `src/main/AndroidManifest.xml` | Permissions (storage, foreground-service media playback), the single-top launcher activity with the `chipbox://` deep-link filter, Android Auto descriptor. |
| `src/main/res/` | Launcher icons and strings, and the launch window's background colours and `sage_launch_icon` alias. The app's icon files are generated; don't edit them by hand. |
| `src/debug/res/values/strings.xml` | The debug app name, `Chipbox Debug`. |

## Module facts

- **Plugin:** `sage.compose.android.app` (AGP application + Compose, SDK levels,
  Java/Kotlin 25, detekt + ktlint, `<variant>PrintTestApk`, git-tag release
  versioning) + `metro`. Metro runs `interop.includeDagger()` so the Dagger-shaped
  `@Inject`/`@Provides`/`@Module` annotations on contributed modules keep working.
- **Targets:** Android only.
- **Source set:** `src/main/kotlin` (+ `src/main/res`, `src/debug/res`).
- **SAGE/module dependencies:** the full app composition — feature `:api`/`:real`,
  the shared `cbox/common/*` and `cbox/android/*` `:di`/`:api` modules (database,
  repository, scanner, player chain, history, favorites, playlists, settings,
  telemetry, strings, services, artwork provider, debug), plus `sage.common.*` /
  `sage.android.*` (di, list, appcomm, analytics, logging, coroutines, ui themes —
  including SAGE's shared launch theme and splash-screen artifact — appinfo) and
  AndroidX Compose / Activity / Lifecycle and `metrox.viewmodel`.
  Also `:testing:bench-results`, for the fixed device-benchmark layout the benchmark-only
  seed rebases onto.
