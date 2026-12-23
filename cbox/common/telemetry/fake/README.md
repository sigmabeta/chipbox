# `:cbox:common:telemetry:fake`

> For tests only: launches of a real graph against a local collector, and the files an older chipbox left behind.

Plain `sage.jvm`. For a `Telemetry` or `TelemetryConsent` fake, use SAGE's `FakeTelemetry` and `FakeTelemetryConsent`.

| File | What it is |
| --- | --- |
| `ChipboxLaunches.kt` | `bodiesOfOneLaunch` and `bodiesOfTwoLaunches`: run an Android or desktop graph's launch the way a user would, once or twice over the same files, against SAGE's `TestCollector`, and return what arrived. `bodiesAfterACrash` crashes a launch, then runs the ones that must send the crash once. |
| `OldInstall.kt` | What the last chipbox with its own Telemetry code wrote and sent, from `src/main/resources/old-install/`: settings, a crash report, a queue and request bodies. **Never regenerate or tidy these files:** they were captured from that version, and prove that an update still reads them. |

Used by `:cbox:common:telemetry`'s `jvmTest`, `:apps:android` and `:apps:jvm`.
