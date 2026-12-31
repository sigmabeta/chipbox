# `:cbox:common:strings:api`

> The string-resource API: a `ChipboxStringId` key enum over SAGE's `SageStringId`.

The public surface of Chipbox's multiplatform string system. It declares the
typed id for every UI string (`ChipboxStringId`) over SAGE's `ui.strings`
(`SageStringId`). This is the `:api` module: it carries the types only; the
`composeResources`-backed string values live in `:cbox:common:strings:real`, and
the Compose provider/accessors are SAGE's (`LocalSageStringProvider` and
`SageStringId.text()` from `net.sigmabeta.sage.ui.composables`).

## Contents

| File | What it is |
| --- | --- |
| `ChipboxStringId.kt` | `@Serializable enum class ChipboxStringId : SageStringId` — one entry per UI string, grouped by feature (accessibility, home, search, library, playlists, settings, now-playing, platform names, playback-status, rescan-status, …). The enum *name* (lowercased) is the resource key in `:real`'s XML. Serialization lets it travel inside persisted `Notif` state. |
| `ChipboxStringIds.kt` | `chipboxStringIds: List<SageStringId>` — every id a string table loads: `ChipboxStringId` plus SAGE's `SageComponentStringId`, `SageSettingsStringId` and `SageLibraryStringId`. |

## Why depend on this module

Depend on `:cbox:common:strings:api` from any feature/UI module that needs to
reference a `ChipboxStringId` — it is the multiplatform replacement for Android's
`stringResource` + `R.string`, so the same id resolves text on Android, JVM, and
JS. In composables, call SAGE's `.text()` helpers (from
`net.sigmabeta.sage.ui.composables`) on the id; the provider is installed once
near the Compose root via SAGE's `ProvideSageRenderers` (wrapped as
`ProvideChipboxText` in `:cbox:common:ui:components:api`). Non-composable code
(e.g. view models) resolves through the injected `StringProvider` directly
(`getString(id)` etc.).

## Using it

```kotlin
import net.sigmabeta.chipbox.strings.api.ChipboxStringId
import net.sigmabeta.sage.ui.composables.text
import net.sigmabeta.sage.ui.composables.textInt

@Composable
fun Header(trackCount: Int) {
    Text(ChipboxStringId.SEARCH_SCREEN_TITLE.text())
    Text(ChipboxStringId.PLAYLISTS_TRACK_COUNT.textInt(trackCount))
}
```

The app's startup hosts load the shared string table and install the provider
(`ProvideChipboxText(stringProvider)` from `:cbox:common:ui:components:api`, a
thin wrapper over SAGE's `ProvideSageRenderers`); everything below reads through
`LocalSageStringProvider`.

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `kotlin.serialization`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** `api(libs.sage.common.ui.strings)` (provides
  `SageStringId`), `kotlinx-serialization-core` (for `ChipboxStringId`'s
  generated serializer)
