# `:cbox:common:settings:real`

> Production `ChipboxSettingsManager` and the theme migration into SAGE's `GeneralSettingsManager`.

The `:real` module for Chipbox settings: `RealChipboxSettingsManager` backs each
setting from `:cbox:common:settings:api` with a key/value entry in the shared
SAGE `Storage`, exposing reactive `savedStringFlow` reads and `saveString`
writes. `migratedGeneralSettingsManager(storage)` returns SAGE's shared
`GeneralSettingsManager` wrapped to copy Chipbox's legacy theme key
(`setting.theme.mode`) once to SAGE's `setting.general.theme` when the new key is
unset and the legacy value is valid; the new key always wins and the legacy key is
left in place.

## Contents

| File | What it is |
| --- | --- |
| `RealChipboxSettingsManager.kt` | Implements `ChipboxSettingsManager` over `Storage`. Enum settings persist by `.name` through SAGE's `saveEnum`/`enumFlow` (an unknown name reads as the default); the boolean toggles (`shuffleSkipsShortTracks`, `volumeNormalizationEnabled`, `fadeInEnabled`) default to `true` when unset. Storage keys are `const`s in its companion (`setting.*`). |
| `GeneralSettingsMigration.kt` | Wraps a `Storage` so SAGE's theme key lazily copies the legacy theme key on first collection, with `MigratedGeneralSettingsManagerTest` covering copy-once, precedence and invalid values. |

## Why depend on this module

You normally do **not** depend on `:real` directly — depend on
`:cbox:common:settings:api` for the interface and let `:cbox:common:settings:di`
bind this implementation (and SAGE's migrated `GeneralSettingsManager`) into
`AppScope`. Depend on `:real` only when you need to construct the manager yourself
(e.g. a custom entry point) and supply a `Storage`.

## Using it

```kotlin
val settings: ChipboxSettingsManager = RealChipboxSettingsManager(storage)
val general = migratedGeneralSettingsManager(storage)
settings.setResamplerMode(ResamplerMode.LINEAR)
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** `:cbox:common:settings:api` (api), `sage.common.settings.general` (api), `sage.common.storage.common` (impl); tests use `sage.testing.testSupport` `FakeStorage`
