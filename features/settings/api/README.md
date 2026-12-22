# `:features:settings:api`

> The settings-screen app surface: route key, app action hierarchy, and the app contribution to SAGE's shared settings screen.

The `:api` half of the `settings` feature. It carries the Voyager route key, Chipbox's
app-owned `SettingsAction` hierarchy, `SettingsState` (the immutable app state behind the
shared screen), and `chipboxSettingsContribution(...)`, which builds the app's rows and
sections for SAGE's `SageSettingsContribution`. All `commonMain`, so the desktop UI builds
the same screen from the same types the Android UI does. Only `SettingsViewModel` (which
needs the runtime managers) lives in `:real`.

## Contents

| File | What it is |
| --- | --- |
| `Settings.kt` (in `:features:settings:route`, re-exported) | `@Serializable data object Settings` — the route key. |
| `SettingsAction.kt` | `sealed class SettingsAction : ChipboxAction()` — every app-owned interaction: resampler/font/debug-source selections, audio toggles, Privacy Telemetry toggle (`ShareTelemetryToggled`), library actions (add folder, manage, rescan, clear), licenses/navigation rows, the debug snapshot-import toggle and the debug telemetry checks (`LogTestErrorClicked`, `ForceCrashClicked`). Theme, dropdown expansion, component library and build-date actions are SAGE's `SageSettingsAction`s. |
| `SettingsState.kt` | `SettingsState` — app-state data class with the persisted/derived values backing Chipbox's rows: fonts, rescan/clear `LCE` states, capability flags (`canManageLibrary` / `showDebugSection` / `showErrorLog`), library-folder and audio/telemetry flags, debug source selections, identity rows and snapshot-import visibility. Theme, app info, developer visibility, overlay and dropdown expansion live in SAGE's `SageSettingsState`. |
| `SettingsContribution.kt` | `chipboxSettingsContribution(context, state)` — pure, stable function feeding SAGE's `appearanceRows` (brand/plain fonts), Audio, Library, Privacy and conditional Diagnostics sections, the About licenses row and Developer rows; `componentLibrary = true` lets SAGE render its own component-library row. |

Host policy comes from `AppCapabilities` in the ViewModel and seeds `SettingsState`:
`canManageLibrary` drops folder/rescan/clear rows, `showDebugSection` gates the debug section
and actions, and `showErrorLog` drops the Error Log row or moves it into **Diagnostics** when
debug is hidden.

## Why depend on this module

Depend on `:features:settings:api` for the route key (to navigate to or register the screen),
the `SettingsAction` types (dispatched by the `:real` ViewModel and tests), and
`SettingsState` / `chipboxSettingsContribution` (shared by screenshots and UI tests). Code that
must stay Compose/Coil-free (such as `:cbox:common:webroutes`) depends on
`:features:settings:route` directly; `:api` re-exports it. The app wires the ViewModel and route
via `:features:settings:real`.

## Using it

```kotlin
// Render the app contribution through SAGE's shared settings state:
val state = SageSettingsState(
    appState = SettingsState(),
    contributionOf = ::chipboxSettingsContribution,
    appInfo = appInfo,
)

// Navigate to the screen:
emit(ChipboxEvent.NavigateTo(Settings))
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `kotlin.serialization` (raw KMP plugins, not `feature.api` — this module declares its own dependencies and an Android namespace)
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** `sage.common.appcomm`, `sage.common.list`, `sage.common.ui.settingsScreen`, `sage.common.appinfo`, `sage.common.ui.components`, `sage.common.ui.strings`; `:features:settings:route` (re-exported), `:cbox:common:appcomm:api`, `:cbox:common:settings:api`, `:cbox:common:debug:api`, `:cbox:common:strings:api`, `:cbox:common:ui:fonts:api`; `kotlinx.serialization.core`, `kotlinx.collections.immutable`
