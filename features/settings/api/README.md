# `:features:settings:api`

> The settings-screen surface: route key, action hierarchy, and the state→`ListModel` renderer.

The `:api` half of the `settings` feature. It carries the whole UI-model
surface: the Voyager route key, the full `SettingsAction` hierarchy, and
`SettingsState` — the
immutable state that renders every settings row. All `commonMain`, so the desktop
UI builds the same screen from the same types the Android UI does. Only
`SettingsViewModel` (which needs the runtime managers) lives in `:real`.

## Contents

| File | What it is |
| --- | --- |
| `Settings.kt` | `@Serializable data object Settings` — the route key. |
| `SettingsAction.kt` | `sealed class SettingsAction : ChipboxAction()` — every interaction: dropdown expand, theme/resampler/font/debug-source selections, the audio toggles, the Privacy Telemetry toggle (`ShareTelemetryToggled`), library actions (add folder, manage, rescan, clear), about-section taps (licenses, build-date, GitHub), the debug navigation rows (playback status, error log, crash log, component library), the debug snapshot-import toggle, and the debug telemetry checks (`LogTestErrorClicked`, `ForceCrashClicked`). |
| `SettingsState.kt` | `SettingsState : ListState` — holds all persisted/derived settings values and renders them into sections (appearance, audio, library, privacy, about, diagnostics, and a `shouldShowDebug`-gated debug section) via `toListItems`. Host-policy fields `canManageLibrary` / `showDebugSection` / `showErrorLog` (default `true`, seeded from `AppCapabilities`) drop the library-administration rows, hide the debug section even when the five-tap flag is on, and expose the Error Log under **Diagnostics** when debug is hidden. The debug section's Error Log row is itself gated by `showErrorLog`, so a host that withholds the log never sees an entry point. Encodes the row logic: dropdowns built with SAGE's `DropdownSettingListModel.ofEnum`/`ofEntries` (the VM toggles the open one with `toggleExpandedDropdown`, so at most one is open), rescan inline-spinner vs. status-row, add-folder-vs-manage-library swap, `LCE` loading rows for clear operations, and the snapshot-import row that swaps to an inline path field (`EditTextListModel`) while `snapshotImportVisible` (identifiers in its companion), and the two literal-label telemetry-check rows (*Log a test error*, *Force a crash*). |

## Why depend on this module

Depend on `:features:settings:api` for the route key (to navigate to or register
the screen), for the `SettingsAction` types (the `:real` ViewModel and any tests
dispatch them), and for `SettingsState` (the renderer, shared by both platforms
and exercised in screenshot/UI tests). The app wires the ViewModel via
`:features:settings:real`.

## Using it

```kotlin
// Render the screen's rows from a state instance (as ChipboxListEntry does):
val rows: List<ListModel> = SettingsState(themeMode = ThemeMode.DARK)
    .toListItems(stringProvider)

// Navigate to the screen:
emit(ChipboxEvent.NavigateTo(Settings))
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `kotlin.serialization` (raw KMP plugins, not `feature.api` — this module declares its own dependencies and an Android namespace)
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** `sage.common.appcomm`, `sage.common.list`, `sage.common.appinfo`, `sage.common.ui.components`, `sage.common.ui.strings`; `:cbox:common:appcomm:api`, `:cbox:common:capabilities:api`, `:cbox:common:settings:api`, `:cbox:common:debug:api`, `:cbox:common:strings:api`, `:cbox:common:ui:fonts:api`; `kotlinx.serialization.core`, `kotlinx.collections.immutable`
