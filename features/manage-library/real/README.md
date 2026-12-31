# `:features:manage-library:real`

> The Manage Library screen: SAGE's screen, over Chipbox's library folders.

SAGE's `:common:library-screens` has the screen itself: "Add folder to library", then the folders,
each removed by a tap ([README](../../../sage/common/library-screens/README.md)). This module gives
it what is Chipbox's own, and the app includes it to show the screen. Everyone else navigates to it
with the `:features:manage-library:api` route key.

## Contents

| File | What it is |
| --- | --- |
| `ManageLibraryViewModel.kt` | SAGE's `ManageLibraryViewModel` over Chipbox's `LibrarySource`, contributed to the app's Metro graph. Reports `folder_removed` once a folder is out of the library, and sets the icon of an empty one. |
| `ManageLibraryRoute.kt` | The Compose route. |
| `ManageLibraryViewModelTest.kt` | The Event and the icon. |

"Add folder to library" emits SAGE's `LibraryScreenEvent.OpenFolderPicker`. The screen's event sink
(`buildScreenSink` in `:cbox:common:appui:api`) turns it into the `FolderPicker` route. The picker adds
the folder and starts the scan itself.

## Why depend on this module

Only the app's navigation wiring (`ChipboxScreens.kt`) does, to map the `ManageLibrary` route key to a
screen.

## Using it

```kotlin
// in ChipboxScreens.kt the route key maps to a screen that calls:
ManageLibraryRoute(onEvent = LocalChipboxEventSink.current)
```

## Module facts

- **Plugin:** `chipbox.plugins.feature.real` + `chipbox.plugins.kmp.test`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source sets:** `commonMain`, `commonTest`
- **SAGE/module dependencies:** `:features:manage-library:api`, SAGE `library-screens`,
  `:cbox:common:ui:list:api`, `:cbox:common:contentsource:api`, `:cbox:common:telemetry`
