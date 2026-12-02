# `:cbox:android:storage:api`

> Metro binding of SAGE's DataStore-backed `Storage` on Android.

Android system glue (`:api`): binds SAGE's key/value `Storage` interface into `AppScope` using SAGE's
`DataStoreStorage` over a Jetpack DataStore Preferences file named `chipbox_settings` (that name is
user data and must not change). The implementation lives in SAGE; this module only owns the file name
and the binding.

## Contents

| File | What it is |
| --- | --- |
| `di/StorageModule.kt` | `@BindingContainer @ContributesTo(AppScope)` object. `@Provides @SingleIn(AppScope)` builds SAGE's `DataStoreStorage` (logging each read/write at verbose through the `Hatchet`) from a `preferencesDataStore(name = "chipbox_settings")` extension. `DataStore<Preferences>` is constructed inline (not its own binding) to sidestep a Metro 1.1.1 cross-module Provider-generation bug. |

## Why depend on this module

The app graph depends on this `:di`-bearing `:api` module so the SAGE `Storage` interface can be
resolved on Android (used by settings/debug-settings managers). Depend on the SAGE
`storage.common` module for the `Storage` type.

## Using it

```kotlin
// Resolved from the graph; settings managers consume it:
class SettingsManager @Inject constructor(storage: Storage) {
    val theme = storage.savedStringFlow("theme")
}
```

## Module facts

- **Plugin:** `sage.android` + `sage.di`
- **Targets:** Android only
- **Source set:** `src/main/java`
- **SAGE/module dependencies:** `sage.common.storage.common`, `sage.common.coroutines`, `sage.common.logging`, AndroidX DataStore Preferences
