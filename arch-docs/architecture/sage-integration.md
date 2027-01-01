# Chipbox ↔ SAGE integration

SAGE is a reusable app scaffold vendored as a git **submodule** at `sage/`.
Chipbox builds on top of it: SAGE supplies the build logic, version catalog,
logging, the list/state UI framework, navigation/string/icon contracts, and DI
scope marker; chipbox supplies the domain (player core, features, screens).

## Submodule + build wiring

`sage/` is a separate repo (`.gitmodules` → `github.com:sigmabeta/sage.git`).
It is **not** a Maven publication — it's pulled in as Gradle composite builds in
`settings.gradle.kts`:

```kotlin
pluginManagement {
    // Listed here because sage.settings itself brings the Android and Kotlin plugins.
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    includeBuild("sage/sage-build-logic/sage-settings") // the sage.settings settings plugin
}
plugins { id("sage.settings") }   // repos, the `libs` catalog, sage/local.properties copy
sageSettings {
    publishBuildScansOnCi()
}
includeBuild("build-logic")
includeBuild("sage/sage-build-logic")   // the sage.* convention plugins
includeBuild("sage")                     // the sage library modules
```

`sage.settings` creates the `libs` catalog from `sage/gradle/libs.versions.toml`;
chipbox adds only its own `chipbox` catalog (`gradle/chipbox.versions.toml`).
It also turns on the remote build cache when the `GRADLE_CACHE_URL` environment
variable (in CI, the repository variable of that name) or the
`sage.buildCache.url` Gradle property is set, e.g.
`GRADLE_CACHE_URL=https://cache.example/cache/`. Everyone reads anonymously; only
CI pushes, with `GRADLE_CACHE_PASSWORD` set.

So: the **single version catalog** for the whole project is
`sage/gradle/libs.versions.toml`. Bumping a dependency happens there. Changes to
sage build logic / libraries are **separate commits in the sage submodule**; a
chipbox commit that depends on them must also stage the updated submodule pointer
(`git add sage`). After cloning: `git submodule update --init --recursive`.

## What SAGE provides

`sage/common/*` (KMP, mostly hoisted to `commonMain`):

- `logging` — `Hatchet` logger interface (+ `BasicHatchet`/`BluntHatchet`).
- `appcomm` — `SageAction` (sealed action base), `ActionSink`, `LCE<T>`
  (Loading/Content/Error/Uninitialized).
- `list` — `ListState` (abstract), `ListStateActual`, `ColumnType`, `WidthClass`.
- `ui/components` — `ListModel` sealed hierarchy + `TitleBarModel`,
  `LoadingItemListModel`, `ErrorStateListModel`, `IconNameValueListModel`, etc.
- `ui/composables` — the shared `ListModel` renderer suite (`ListModel.Content`
  dispatch, `SageRenderers`/`ProvideSageRenderers`, `CrossfadeText`/`CrossfadeImage`
  and the row composables). Chipbox plugs its own rows in via `contentFor`.
- `ui/list-screens` — the `ListScreen` / `GridScreen` Compose-Multiplatform
  renderers + `LocalListBottomInset`.
- `ui/strings` — `StringProvider` interface + `SageStringId`.
- `ui/icons-api` — `Icon` contract (Compose-free).
- `di` — `AppScope` marker class (private ctor) referenced by FQCN in Metro
  annotations. Lives in sage to avoid a sage→chipbox cycle.
- `library-folders` — the folders a user added, the rule that they can't overlap, and the
  walk over their files. `LibrarySource` (`:cbox:common:contentsource:api`) extends its
  `LibraryFolderSource`; `LocalFileContentSource` delegates to its
  `LocalLibraryFolderSource`. What a file means, and scanning, stay in chipbox.
- `library-scan`, `library-screens` and `ui/library-composables` — the folder picker, Manage
  Library, the scan status screen, the Home scan card and Android's request for file access.
  `Scanner.asLibraryScanner()` (`:cbox:common:scanner:api`) is chipbox's scanner as they see
  it. Chipbox keeps its words, icons, captions, routes and Telemetry; see `feature-screens.md`.
- plus `nav` (`RouteDescriptor`, `ArgType`), `coroutines` (`SageDispatchers`),
  `storage/common` (`Storage`), `appinfo` (`AppInfo`), `analytics`, `events`,
  `connectivity`, `perf`.

### SAGE audio modules

Chipbox uses two of `sage/common/audio/*`, both on every target including JS:

- `gain` — `VolumeProcessor` (`:cbox:common:player:common:api`) applies its gain
  through a `GainProcessor`: the asymmetric anti-click ramp, the per-frame
  application to interleaved stereo 16-bit PCM (`processPcm16`) and the clamp. The
  end-of-track fade-out goes in as a `FrameEnvelope`. Chipbox keeps what is its own:
  the fade window, the start-of-track fade-in toggle (`resetGain` to 0.5 or unity),
  normalization derived from BS.1770 loudness, the duck/master/normalization keys
  and the debug snapshot. Chipbox's writers update a compare-and-set registry and
  the speaker coroutine copies it into the `GainProcessor`'s stages, because SAGE's
  `setStage` publishes without compare-and-set and two writers on different threads
  (audio focus, the director, the speaker) could otherwise lose an update.
- `synth` — the fake emulator (`:cbox:common:player:emulators:fake`) renders each
  generated note with `Synth.render` (sine, time-based ADSR `Envelope`) and copies it
  out as 16-bit PCM.

- `output-api` / `output-real` — the Android and desktop speakers
  (`:cbox:common:player:speaker:real`) play through an `AudioOutput`: Oboe
  (`AndroidAudioOutput`, with `output-native` packaged into the APK) on Android, a
  `SourceDataLine` (`DesktopAudioOutput`) on the desktop. `AudioOutputSpeaker` bridges
  `BaseSpeaker`'s push loop to the output's pull renderer through a small stereo
  PCM queue, opens the output `STEREO` so the interleaved frames keep their image,
  and builds a new output when the input rate changes (an output's rate is fixed).
  Chipbox keeps its resampler modes, seek flush, pause/resume, track switching,
  position and error events (see `playback-system.md`). `output-fake` backs the
  speaker's JVM tests.

  Android opens Oboe on the shared, non-low-latency path (performance `None`,
  sharing `Shared`, media/music, no Oboe resampler), which is the path the replaced
  `AudioTrack` used; in OS resampling mode the platform still converts a native
  rate. What differs: SAGE keeps its own ring of at least 10 ms or four bursts ahead
  of the device, so a few tens of milliseconds more audio is queued than with an
  `AudioTrack` at `getMinBufferSize` (seeks flush all of it), and a disconnect is
  handled by reopening the output rather than by `AudioTrack` re-routing. The
  desktop keeps the old total buffering (line plus queue ≈ the old 4096-frame
  line), and its 16-bit → float → 16-bit trip is exact except `-32768 → -32767`.

  The web speaker (`WebAudioSpeaker`) stays chipbox's own: the outputs have no
  browser implementation.

`sage/android/*` — Android impls: `AndroidHatchet` (logging), `ui/themes`
(`ThemedSystemBars`, `SageMaterial`), `ui/strings`, `coroutines`,
`resources`, `ui/icons-real`. `sage/fake/*` — no-op `analytics`/`perf` for the
JVM classpath.

## Key types chipbox extends

- **Logger**: every VM injects `Hatchet` (sage). Android binds `AndroidHatchet`.
- **List/state framework** (the backbone of every feature screen):
  `ChipboxListViewModel<S : ListState>` (in `cbox/common/ui/list/api`) extends
  sage's lifecycle `ViewModel`; feature `<Name>State` extends sage's `ListState`;
  feature `<Name>Action` extends sage's `SageAction`; rows are sage `ListModel`s;
  rendering goes `ListState.toActual()` → `ListStateActual` →
  `ChipboxListEntry` → sage `ListScreen`/`GridScreen` → `ListModel.Content()`
  (which consults chipbox's `chipboxRenderers(showListItemDebugOverlay).contentFor` for the
  Chipbox-owned row, `NowPlayingHomeCardListModel`, and SAGE's scan card, and falls
  through to SAGE's built-in renderers for the rest).
  See `feature-screens.md`.
- **Strings**: chipbox defines `ChipboxStringId` (enum) and injects sage's
  `StringProvider`. Android, JVM and web all build a `MapStringProvider` with SAGE's
  shared `loadStringTable(chipboxStringIds, Res.allStringResources)` from the compiled Compose Multiplatform resources
  (`:cbox:common:strings:real`); composables resolve text through SAGE's
  `LocalSageStringProvider` / `.text()` helpers. The CLI reads the same strings
  from the classpath (`CliStringLoader`).
- **Icons**: feature rows pass `Icon.*` (sage `icons-api`) into `IconNameValueListModel` via `RowGlyph.Registry`.
- **DI scope**: everything is scoped to sage's `AppScope`.

## DI — Metro (not Hilt)

> Hilt + plain Dagger + KSP were **removed** in the Metro migration
> (Milestone 6). Don't reintroduce Hilt annotations or
> `@AndroidEntryPoint`/`@HiltViewModel`.

- App graph: `apps/android/.../di/ChipboxAppGraph.kt` —
  `@SingleIn(AppScope::class) @DependencyGraph(AppScope::class) interface
  ChipboxAppGraph : ViewModelGraph`. Built lazily in `ChipboxApplication`
  (`createGraphFactory<ChipboxAppGraph.Factory>().create(this)`).
- Metro keeps the existing **Dagger-shaped** `@Inject`/`@Provides`/`@Module`/
  `@Binds` annotations recognised via `metro { interop.includeDagger() }` in
  `apps/android/build.gradle.kts`, so binding containers weren't rewritten to
  Metro-native syntax. ~21 `@ContributesTo(AppScope::class)` binding containers
  across `cbox`/`features`/`apps` aggregate into the graph automatically.
- ViewModels are multibound into the graph:
  `@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())` +
  `@ViewModelKey` (+ `@Inject` or `@AssistedInject` with a
  `ManualViewModelAssistedFactory`). Compose resolves them with
  `metroViewModel<VM>()` (from `dev.zacsweers.metrox.viewmodel`).
- **No `@AndroidEntryPoint`/`@EntryPoint`.** The four Android entry points
  (`ChipboxApplication`, `MainActivity`, `ChipboxPlaybackService`,
  `ArtworkProvider`) cast `application` to `ChipboxApplication` and read graph
  accessors directly (`app.appGraph.director`, etc.). `MainActivity` provides the
  ViewModel factory into composition via `LocalMetroViewModelFactory`.
- `apps/jvm` has its own Metro graph + JVM-side bindings (`JvmModules`, …) since it can't use the Android-only
  pieces.

## The boundary in one table

| Concern | sage provides | chipbox provides |
|---|---|---|
| Logging | `Hatchet` + `AndroidHatchet` | injects it everywhere |
| Build | `sage.*` plugins, `libs.versions.toml` | `chipbox.*` plugins layered on top |
| List UI | `ListState`, `ListModel`, `ListScreen`/`GridScreen`, the `ui/composables` renderer suite, `StringProvider`, `Icon` | `ChipboxListViewModel`, `<Name>State/Action`, `ChipboxListEntry`, `ChipboxStringId`, `chipboxRenderers` (own rows via `contentFor`, overlay flag wired by `ProvideChipboxText`) |
| DI | `AppScope` marker | `ChipboxAppGraph` + 21 binding containers (Metro) |
| Nav | `RouteDescriptor`/`ArgType` contracts | Voyager wiring in `ChipboxScreens.kt` |
| Theme | `SageTheme` (multiplatform wrapper), `ThemedSystemBars` | `ChipboxTheme` (palette, pixel fonts, swap + ripple) |
