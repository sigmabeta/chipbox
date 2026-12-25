# `:cbox:common:settings:api`

> User-facing app settings — the `ChipboxSettingsManager` interface and its enum values.

The `:api` module for Chipbox settings: it declares the `ChipboxSettingsManager`
interface (fonts, resampler mode, and a few playback toggles) plus the enums those settings
range over. Theme mode is SAGE's shared setting in `GeneralSettingsManager`. Pure types and
contracts — depend on this to read or write a setting; the app wires the production
implementation via `:cbox:common:settings:di`.

## Contents

| File | What it is |
| --- | --- |
| `ChipboxSettingsManager.kt` | The settings interface: `get*()` returns a `Flow` per setting, `set*()` writes it. Covers brand/plain font, resampler mode, and the `shuffleSkipsShortTracks` / `volumeNormalizationEnabled` / `fadeInEnabled` booleans. |
| `ResamplerMode.kt` | `OS` / `LINEAR` / `CUBIC` (default `CUBIC`) — how the player resamples emulator output to the device rate; the settings manager reads it with `enumFlow`, and `fromStorageValue()` stays for the browser app's synchronous read. |

## Why depend on this module

Depend on `:cbox:common:settings:api` whenever you need to read or change a Chipbox user
setting — e.g. the appui font reader (`ChipboxAppUiViewModel` lives in `appui` commonMain).
It carries only `kotlinx-coroutines-core`, so it stays multiplatform. The app injects
`RealChipboxSettingsManager` (`:real`) via `:di`; tests inject `FakeChipboxSettingsManager`
(`:fake`). Shared theme mode is injected separately as SAGE's `GeneralSettingsManager`.

## Using it

```kotlin
class FontReader(private val settings: ChipboxSettingsManager) {
    val brandFont: Flow<String?> = settings.getBrandFont()

    fun pick(name: String) = settings.setBrandFont(name)
}
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain`
- **SAGE/module dependencies:** `kotlinx-coroutines-core` (api)
