# `:cbox:common:settings:real`

> Production `ChipboxSettingsManager`, and the key Chipbox's old theme setting migrates from.

The `:real` module for Chipbox settings: `RealChipboxSettingsManager` backs each
setting from `:cbox:common:settings:api` with a key/value entry in the shared
SAGE `Storage`, exposing reactive `savedStringFlow` reads and `saveString`
writes. The theme is SAGE's setting (`GeneralSettingsManager`). Chipbox used to store
it under `setting.theme.mode` (`RealChipboxSettingsManager.KEY_LEGACY_THEME_MODE`), so
every app builds that manager with SAGE's `migratedGeneralSettingsManager(storage,
legacyThemeKey)`, which copies the old value over once.

## Contents

| File | What it is |
| --- | --- |
| `RealChipboxSettingsManager.kt` | Implements `ChipboxSettingsManager` over `Storage`. Enum settings persist by `.name` through SAGE's `saveEnum`/`enumFlow` (an unknown name reads as the default); the boolean toggles (`shuffleSkipsShortTracks`, `volumeNormalizationEnabled`, `fadeInEnabled`) default to `true` when unset. Storage keys are `const`s in its companion (`setting.*`), including the legacy theme key; `MigratedGeneralSettingsManagerTest` proves that key's stored values still migrate. |

## Why depend on this module

You normally do **not** depend on `:real` directly — depend on
`:cbox:common:settings:api` for the interface and let `:cbox:common:settings:di`
bind this implementation (and SAGE's migrated `GeneralSettingsManager`) into
`AppScope`. Depend on `:real` only when you need to construct the manager yourself
(e.g. a custom entry point) and supply a `Storage`.

## Using it

```kotlin
val settings: ChipboxSettingsManager = RealChipboxSettingsManager(storage)
val general = migratedGeneralSettingsManager(storage, RealChipboxSettingsManager.KEY_LEGACY_THEME_MODE)
settings.setResamplerMode(ResamplerMode.LINEAR)
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** `:cbox:common:settings:api` (api), `sage.common.storage.common` (impl); tests use `sage.common.settings.general` and `sage.testing.testSupport` `FakeStorage`
