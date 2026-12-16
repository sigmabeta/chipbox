# Some build logic stays in chipbox until SAGE covers it

SAGE apps are one app with different features, so a build plugin the other apps
could not use counts as a divergence to fix. Chipbox's `build-logic` has two
groups of plugins that SAGE does not replace. This record explains why each one
stays and what would let it go.

## Decision

**Emulator and native build plugins stay.** `chipbox.emulator.native`,
`chipbox.emulator.real`, `chipbox.native.host`, `NativeEmulators` and the
cacheable `BuildEmulatorNativeLib` task build the vendored sound-chip cores
under `cbox/native` for each Android ABI and for the desktop host (Linux, macOS,
and Windows cross-compiled with MinGW). They know the emulator list, the NDK
pin, the JNI bridge and the `liblog` shim. No other SAGE app ships native code,
so none of this is shared work SAGE could do for every app.

**`chipbox.build.identity` stays, for Android and the device benchmark only.**
Versioning already comes from SAGE on every platform (`sage.app.versioning`,
`sage.android.app`), and the desktop and web apps already read their branch,
commit and build time from SAGE's generated `DesktopBuildInfo` and
`WebBuildInfo`. Two uses are left:

- The Android app's `build-info.properties` asset (branch and commit time for
  `AppInfo`). SAGE generates no Android build info. Another SAGE app builds the
  same asset by hand in its app build script, so the gap is SAGE's: it belongs in
  `sage.android.app` as a generated asset, read the way the desktop and web build
  info is.
- The benchmark APK's `benchmark-build-info.properties` (the chipbox and `sage`
  submodule commits for each device result). SAGE's perfbench leaves
  `provenance` to the app, so this is the app filling in its own record.

The plugin reads `.git` files without starting a process and resolves only when
a task runs, so a new commit neither invalidates the configuration cache nor
recompiles anything. Its overrides (`-Pchipbox.build.*`,
`CHIPBOX_BUILD_*`) stay as they are.

**`chipbox.telemetry.config` stays.** SAGE's `:common:analytics-http` takes the
collector endpoint and write token from the app but has no build-side way to get
them into an app without committing them. This plugin does that for Android (an
asset), the desktop (a generated object) and the browser (`telemetry-config.js`),
with the environment winning over Gradle properties so a stray
`gradle.properties` cannot shadow CI's values (see ADR 0004). Chipbox is the only
app that uses `analytics-http` today.

## Consequences

- When SAGE generates Android build info, the app drops `chipbox.build.identity`
  and reads SAGE's; only the benchmark's commit stamping would remain, and it
  can move to SAGE's perfbench if another app needs the same provenance.
- When a second app adopts `analytics-http`, the telemetry endpoint plugin moves
  into `sage-build-logic` beside the versioning and build-info conventions, with
  its environment and property names made app-neutral.
- Until then both plugins stay dependency-free in their own included build, so
  applying them adds nothing to a module's build script classpath.
