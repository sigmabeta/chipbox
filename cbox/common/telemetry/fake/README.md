# `:cbox:common:telemetry:fake`

> In-memory test doubles for `:cbox:common:telemetry:api`.

Kotlin Multiplatform, `commonMain`. Used by unit tests (`SettingsPrivacyTest`,
`ChipboxAppUiViewModelTest`) and by the UI-test harness graph (`TestAppGraph`).

## Contents

| File | What it is |
| --- | --- |
| `FakeTelemetryConsent.kt` | An already-loaded consent setting (default on). `stored` is what a real store would hold, so a test can re-read it after driving the UI; `setEnabledCalls` records every write. |
| `FakeChipboxTelemetry.kt` | Records each call in `calls` (`AppOpen`, `ScreenView(destination)`, `Crash`, `Error(operation)`, `Play`, `Search`, `Action`, `RescanFinished`); `screenViews` lists the destinations. Sends nothing and applies no consent or de-duplication. |

## Module facts

- **Plugins:** `sage.kmp`, `sage.kmp.js`
- **Dependencies:** `api(:cbox:common:telemetry:api)`, `kotlinx-coroutines-core`
