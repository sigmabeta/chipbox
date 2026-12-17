# `:cbox:common:strings:real`

> The `composeResources`-backed string values — the single source of all Chipbox UI text.

The `:real` half of the string system. It holds the string *values themselves*
(XML under `src/commonMain/composeResources/values/`). The shared loader is
SAGE's (`loadStringTable` from `:common:ui:string-resources`), the preview
provider lives beside the previews in `:cbox:android:ui:previews`, and the id
type lives in `:cbox:common:strings:api` (`ChipboxStringId`).

## Contents

**String value resources** (`commonMain/composeResources/values/`)
- 20 per-feature `strings-*.xml` files, the single source of every UI string value, with `<string name=...>` keys matching the lowercased `ChipboxStringId` or `SageComponentStringId` enum names: `strings-accessibility.xml`, `strings-appui.xml`, `strings-cli.xml` (the desktop CLI's menus and output; shared terminal chrome comes from SAGE's `TuiStrings`), `strings-component-library.xml` (the screen title only: the gallery's own labels live in SAGE), `strings-crash-log.xml`, `strings-error-log.xml`, `strings-favorites.xml`, `strings-folder-picker.xml`, `strings-home.xml`, `strings-library.xml`, `strings-manage-library.xml`, `strings-notif.xml`, `strings-now-playing.xml`, `strings-platform.xml`, `strings-playback-errors.xml` (playback failures, shared by every surface that reports one), `strings-playback-status.xml`, `strings-playlists.xml`, `strings-rescan-status.xml`, `strings-search.xml`, `strings-settings.xml`.

**Coverage test** (`jvmTest`)
- `ChipboxStringsTest.kt` — loads every `ChipboxStringId` and `SageComponentStringId`
  through SAGE's `loadStringTable(ids, Res.allStringResources)` and asserts with
  SAGE's `assertStringTableCovers` that each resolves to non-blank text.

## Why depend on this module

Most modules should depend on `:cbox:common:strings:api` for the id type. Wire
`:real` only where the string table is loaded (the app graphs, the server/CLI
and the UI-test harness, which preload the real provider so screens render actual
text). `:real` `api`-exposes `:api` transitively and publishes the generated
`Res` class. Add a new string by adding a `ChipboxStringId` entry in `:api` and a
matching `<string>` value here.

## How the values reach each platform

The Compose Multiplatform plugin (`compose.multiplatform`) does the
string-resource codegen: it generates a `Res` class (package
`net.sigmabeta.chipbox.common.strings.real.generated.resources`) and the
`Res.allStringResources` map that SAGE's `loadStringTable(ids, Res.allStringResources)`
indexes by `SageStringId.stringResourceKey()` (the lowercased enum name). A
missing key fails the load naming both the id and the key. AGP 9's KMP-library
plugin ships with Android resource processing off, so the build re-enables
`androidResources` to make the generated `.cvr` value resources reach the
APK/AAR assets (otherwise a runtime `MissingResourceException`). For Paparazzi,
the build also publishes a `composeResourcesElementsJar` (`compose-resources`
classifier) exposing the prepared `composeResources` in classpath shape, which
the `:features:*:screenshot` modules add to their test classpath so previews
resolve real text.

## Using it

```kotlin
// Startup (app or test graph): preload once, then bind synchronously.
import net.sigmabeta.chipbox.common.strings.real.generated.resources.Res
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.ui.SageComponentStringId
import net.sigmabeta.sage.ui.strings.loadStringTable

val provider: StringProvider = MapStringProvider(
    loadStringTable(ChipboxStringId.entries + SageComponentStringId.entries, Res.allStringResources),
)
```

The preview/Paparazzi provider (`rememberChipboxStringProvider`) lives in
`:cbox:android:ui:previews` on SAGE's `rememberPreviewStringProvider`.

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `sage.compose.kmp` + `compose.multiplatform`
  (for `compose.desktop.currentOs` in `jvmTest`)
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (XML values), `jvmTest` (coverage test)
- **SAGE/module dependencies:** `api(projects.cbox.common.strings.api)`,
  `implementation(libs.jetbrains.compose.resources)`; `jvmTest` adds
  `libs.sage.common.ui.stringResources`, `libs.sage.testing.testSupport`,
  `kotlin("test")` and `compose.desktop.currentOs` (Skiko for Compose `getString`)
