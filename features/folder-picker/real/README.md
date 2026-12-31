# `:features:folder-picker:real`

> The in-app folder picker: SAGE's screen, over Chipbox's library folders and scanner.

SAGE's `:common:library-screens` has the picker itself: its state, actions, folder listing and
behaviour ([README](../../../sage/common/library-screens/README.md)). This module gives it what
is Chipbox's own, and the app includes it to show the screen. Everyone else navigates to it with the
`:features:folder-picker:api` route key.

## Contents

| File | What it is |
| --- | --- |
| `FolderPickerViewModel.kt` | SAGE's `FolderPickerViewModel` over Chipbox's `LibrarySource`, `Scanner` and `FileSystem`, contributed to the app's Metro graph. Reports `folder_added` once a folder is in the library. |
| `FolderPickerRoute.kt` | The Compose route. SAGE's `StorageAccessGate` asks for file access on Android, with Chipbox's reason for it, before the ViewModel is created. |
| `androidMain/AndroidStorageVolumeBindings.kt` | Binds the volumes to choose between: the phone's storage and its cards. |
| `jvmMain/JvmStorageVolumeBindings.kt` | The desktop has none. The web app binds the same in its own `WebModules.kt`. |
| `FolderPickerViewModelTest.kt` | The scan and the Event that follow an added folder, and neither for a refused one. |

"Add this folder" emits SAGE's `LibraryScreenEvent.OpenScanStatus`. The screen's event sink
(`buildScreenSink` in `:cbox:common:appui:api`) turns it into the `RescanStatus` route.

## File access on Android

The picker browses, and the scanner later reads, plain paths. That takes All Files Access from
API 30 and `READ_EXTERNAL_STORAGE` below it. API 29 also needs
`android:requestLegacyExternalStorage` in the app's manifest. `FolderPickerPermissionTest` in
`:cbox:common:uitest` drives the request on a device.

## Why depend on this module

Only the app's navigation wiring (`ChipboxScreens.kt`) does, to map the `FolderPicker` route key to a
screen. Each app's DI module binds the `FileSystem` it lists folders with.

## Using it

```kotlin
// in a ViewModel: navigate to the picker
emit(ChipboxEvent.NavigateTo(FolderPicker))

// in ChipboxScreens.kt the route key maps to a screen that calls:
FolderPickerRoute(onEvent = LocalChipboxEventSink.current)
```

## Module facts

- **Plugin:** `chipbox.feature.real` + `chipbox.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`. In a browser the route shows nothing.
- **Source sets:** `commonMain`, `androidMain` / `jvmMain` (the volume bindings), `commonTest`
- **SAGE/module dependencies:** `:features:folder-picker:api`, SAGE `library-screens` and
  `ui/library-composables`, `:cbox:common:ui:list:api`, `:cbox:common:strings:api`,
  `:cbox:common:contentsource:api`, `:cbox:common:scanner:api`, `:cbox:common:telemetry`, `okio`
