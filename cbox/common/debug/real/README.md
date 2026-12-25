# `:cbox:common:debug:real`

> Production `DebugSettingsManager` and the developer-options migration into SAGE's manager.

The `:real` module for Chipbox debug settings: `RealDebugSettingsManager` backs
each `*Source` from `:cbox:common:debug:api` with a key/value entry in the shared
SAGE `Storage`. Enum sources persist by `.name` and parse back through SAGE's
`enumFlow`/`saveEnum`. `migratedDebugSettingsManager(storage, developerOptionsVisible)`
returns SAGE's shared `DebugSettingsManager` wrapped to copy Chipbox's legacy
developer-options key (`setting.debug.enabled`) once to SAGE's
`setting.debug.visible` when the new key is unset and the legacy value is an exact
boolean string. With `developerOptionsVisible = false` (the browser) reads always
come back off while the migration still runs, and the legacy key stays in place.

## Contents

| File | What it is |
| --- | --- |
| `RealDebugSettingsManager.kt` | Implements `DebugSettingsManager` over `Storage`, with `savedStringFlow` reads and `saveString` writes. Storage keys are `const`s in its companion (`setting.debug.*`). |
| `DebugSettingsMigration.kt` | Wraps a `Storage` for SAGE's debug manager: lazy legacy copy plus the hidden-host read mask, with `MigratedDebugSettingsManagerTest` covering migration precedence, invalid values and hidden hosts. |

## Why depend on this module

You normally do **not** depend on `:real` directly — depend on
`:cbox:common:debug:api` for the interface and let `:cbox:common:debug:di` bind
this implementation (and SAGE's migrated `DebugSettingsManager` + list-item overlay
provider) into `AppScope`. Depend on `:real` only to construct the manager yourself
with a `Storage`.

## Using it

```kotlin
val debug: DebugSettingsManager = RealDebugSettingsManager(storage)
val sageDebug = migratedDebugSettingsManager(storage)
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** `:cbox:common:debug:api` (api), `sage.common.settings.general` (api), `sage.common.storage.common` (impl); tests use `sage.testing.testSupport` `FakeStorage`
