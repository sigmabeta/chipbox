# `:cbox:common:ui:chrome:api`

> The per-screen title report and `ChipboxEvent` sink.

The seams a feature screen uses to talk to the app shell without depending on it: where it
reports its title, and the composition local it emits navigation/system events into. The shell that
provides them lives in `:cbox:common:appui:api`; top bar, navigation bar and mini-player visibility
belong to SAGE's tab shell there, not to this module.

## Contents

| File | What it is |
| --- | --- |
| `ScreenTitleReporter.kt` | `ScreenTitleReporter` + `LocalScreenTitleReporter`. Screen entries call `Report(TitleBarModel)` while they compose; the shell's reporter hands it to the top bar. Defaults to `None` (dropped), so screens render outside the shell. |
| `LocalChipboxEventSink.kt` | `LocalChipboxEventSink: (SageEvent) -> Unit` — the per-screen sink feature VMs emit into (`ChipboxEvent`s plus SAGE's `NavigateBack`/`ShowSnackbar`). The shell provides one per screen: navigation and chrome requests act on the shell, everything else bubbles to the app. |

## Why depend on this module

Depend on `:cbox:common:ui:chrome:api` when a screen entry reports a title or needs the
`ChipboxEvent` sink. Keeping these seams here keeps feature and list modules free of the
navigation shell, so they render in previews and tests without it.

## Using it

```kotlin
@Composable
fun SomeEntry(state: SomeState) {
    LocalScreenTitleReporter.current.Report(state.title)
    // …emit navigation/system events through the per-screen sink:
    // LocalChipboxEventSink.current(SageEvent.NavigateBack(source = "Some"))
}
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js` + `sage.compose.kmp`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` only
- **SAGE/module dependencies:** `sage.common.ui.components` (`TitleBarModel`),
  `:cbox:common:appcomm:api` (`ChipboxEvent`) — both exposed via `api()`.
