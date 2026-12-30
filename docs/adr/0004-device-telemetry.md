# Device telemetry is self-hosted, opt-out and content-free

Chipbox ships release builds from GitHub, and the maintainer cannot see whether a
release crashes or which screens people use. A product-analytics SDK is the
obvious answer, but the app has no accounts, no consent infrastructure, and the
libraries it plays are personal. We therefore send **Telemetry** to a
Grafana/Loki stack the maintainer hosts, through a reporter module shared from
SAGE; there is no third-party SDK and no Firebase.

Telemetry is on by default and can be switched off in Settings → Privacy. It
carries crash reports, error events, and a small usage vocabulary: app opens,
screen views, **Recorded play**s, searches (result counts only), and an
allowlist of feature actions. Library content never leaves: tracks travel as
**Track pseudonym**s and artists as **Artist pseudonym**s, and crash and error
Events leave message text out (`PRIVACY.md` names the rare exception for a
crash): a crash sends the exception type, the thread, the
stack's code locations and the logger tags of recent errors, and an error sends
only its operation. Every **Event** carries a random **Install id**,
never a stable device or person.

The endpoint and its write token are supplied at build time; a build without
them binds SAGE's no-op implementation, so development builds and fresh clones
stay silent. That keeps the host out of this public repository, at the cost of
rotating the token requiring a release.

## Considered options

- **Firebase Analytics via SAGE's `:android:analytics`** — rejected: third-party
  processing, google-services configuration in public CI, and Android only.
- **Aggregates on `chipbox-server`** — rejected: that server is one per
  installation, unauthenticated, and intended for loopback or trusted-LAN use.
- **Statistics computed only on the device** — rejected: that answers a
  listener's question, not a maintainer's, and needs no off-device pipeline.

## Consequences

Retention is 365 days. The web bundle contains the write token, which is a
write-only abuse guard rather than a secret. There is no per-user deletion path
beyond clearing app or site data. Adding an event kind is a code change reviewed
like any other, and the SAGE module stays generic so other apps can adopt the
same pipeline.

## Update: the pipeline is SAGE's

The reporter, consent, queue, crash files and build-time endpoint that started here are now SAGE's
`:common:telemetry` and `:common:crash`, which every SAGE app shares. How they work and why is in
[SAGE's own record](https://github.com/sigmabeta/sage/blob/main/docs/adr/0001-telemetry-is-shared-and-silent-by-default.md). The
decision above still holds for chipbox; chipbox keeps only its own Events and pseudonyms
(`:cbox:common:telemetry`). Only release and nightly builds send Telemetry and crash reports;
development builds never do.
