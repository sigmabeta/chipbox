# `:features:settings:real`

> The settings screen's ViewModel and shared-host Route — app logic on SAGE's shared settings screen.

> The app's contribution and value types live in `:features:settings:api`; this module holds the ViewModel, Route and runtime helpers.

The `:real` half of the `settings` feature: `SettingsViewModel` and the `SettingsRoute`
composable that host Chipbox's contribution inside SAGE's shared settings screen
(`:common:ui:settings-screen`). `:real` modules hold the screen implementation (a
`SageSettingsViewModel` wired into the Metro `AppScope` graph, Compose content); the app
includes this module. Its screenshot companion is `:features:settings:screenshot`.

The ViewModel subclasses `SageSettingsViewModel<SettingsState>` with
`chipboxSettingsContribution`, so SAGE owns the theme dropdown, About rows, developer
visibility and list-item overlay toggle, while Chipbox observes its own settings/debug
flows into `SettingsState`, persists app selections, runs clear-library / clear-history
operations (`LCE` states), starts library scans, and translates navigation actions into
`ChipboxEvent.NavigateTo` (manage library, rescan status, playback status, error log,
crash log, component library). It also keeps the debug-only **snapshot import** inline
path field that reads a `library-snapshot.json` and upsert-merges it through
`Repository.importLibrarySnapshot`, reporting counts in a snackbar.

Two debug-only rows check telemetry on a device: **Log a test error** logs one error through
the injected `Hatchet`, and **Force a crash** calls the injected `CrashTrigger` (default
`BackgroundCrashTrigger`, an `expect`/`actual` that throws on a background thread). Tests
pass their own trigger. Both are inert unless the host shows the debug section and the
shared developer-options toggle is on.

The **Privacy** section is SAGE's: the VM hands it a `SageTelemetrySetting` over the injected
`TelemetryConsent`, with chipbox's own caption. It is shown on every host, after chipbox's sections.

Each app Settings entry a user can change reports `setting_changed` through
`Telemetry.recordAction` — theme (wrapped around SAGE's `ThemeSelected`), resampler,
brand and plain fonts, the audio toggles — and adding a library folder reports `folder_added`. The
Privacy toggle is reported from the stored consent, so only turning it on can be sent. The hidden
debug switches send nothing.

Host policy comes from `AppCapabilities` (injected). It seeds
`canManageLibrary` / `showDebugSection` / `showErrorLog` in `SettingsState` and is enforced
at the action seam: on a host that does not manage its library, every admin action is a
no-op, and when the debug section is hidden the shared debug actions (build-date taps,
overlay toggle, component library) and app debug-only actions are inert. The Error Log is
not a debug action — it stays reachable from the Diagnostics row.

## Contents

- **ViewModel** — `SettingsViewModel` (`@ContributesIntoMap`+`@ViewModelKey`+`@Inject`): subclasses `SageSettingsViewModel`, collecting `ChipboxSettingsManager` / Chipbox `DebugSettingsManager` / `LibrarySource` / `Scanner` flows into `SettingsState`, handling app actions and guarding actions by capability. The Telemetry consent is in SAGE's `SageSettingsState`, which the superclass fills from the `SageTelemetrySetting`; the VM collects `TelemetryConsent` only to report the switch. Injects SAGE's `GeneralSettingsManager`, `DebugSettingsManager`, `SageDispatchers` and `AppInfo`.
- **Route** (`expect`/`actual`) — `SettingsRoute` is `expect` in `commonMain` with a `SettingsEntry.kt` shared `SageSettingsEntry` (reports title, lifecycle, collects `uiEvents`, renders `SageSettingsContent`) and `routeSettingsEvent` (maps `PickFolder` and `OpenComponentLibrary`). Each actual resolves the VM with `metroViewModel()`: `androidMain` and `jvmMain` push the in-app `:features:folder-picker` screen; `jsMain` forwards events to the outer sink.

## Why depend on this module

Only the app's navigation wiring (`ChipboxScreens.kt`) depends on `:real`, to map the
`Settings` route key to a Voyager `Screen` calling `SettingsRoute`. Everything else depends
on `:api` for the route key, actions, state and contribution. The VM registers itself into
the Metro graph via `@ContributesIntoMap`, so no `:di` module is needed. `:real` also pulls
in the route keys of the screens settings navigates to (`playback-status`, `error-log`,
`crash-log`, `component-library`, `manage-library`, `rescan-status`, and `folder-picker` per
platform).

## Using it

```kotlin
// In ChipboxScreens.kt:
Settings -> SettingsDeepScreen    // SettingsRoute(onEvent = LocalChipboxEventSink.current)
```

## Module facts

- **Plugin:** `chipbox.feature.real` + `chipbox.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (VM, shared entry, `expect` Route); `androidMain` / `jvmMain` / `jsMain` Route actuals; `commonTest` for `SettingsViewModelTest`, `SettingsCapabilitiesTest`, `SettingsPrivacyTest`, `SettingsTelemetryTest` and `SettingsDropdownsTest`
- **SAGE/module dependencies:** `:features:settings:api`; SAGE's `sage.common.ui.settingsScreen`, `sage.common.settings.general`, `sage.common.coroutines`, `sage.common.list`, `sage.common.ui.listScreens`, `sage.common.ui.voyager`, `sage.common.appinfo`, `sage.common.ui.components`; `:cbox:common:ui:chrome:api`, `:cbox:common:ui:fonts:api`, `:cbox:common:appcomm:api`, `:cbox:common:capabilities:api`, `:cbox:common:strings:api`, `:cbox:common:settings:api`, `:cbox:common:debug:api`, `:cbox:common:repository:api`, `:cbox:common:history:api`, `:cbox:common:scanner:api`, `:cbox:common:contentsource:api`, `:cbox:common:telemetry`; the `:api` route keys of `:features:playback-status`, `:error-log`, `:crash-log`, `:component-library`, `:manage-library`, `:rescan-status`, and `:folder-picker` (android/jvm); `kotlinx.collections.immutable`
