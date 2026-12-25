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

**`chipbox.build.identity` stays, for the device benchmark only.** Versioning and
the apps' build info come from SAGE on every platform: `DesktopBuildInfo`,
`WebBuildInfo`, and on Android the `build-info.properties` asset that
`sageAndroidApp { buildInfoAsset = true }` packages and `readAppInfo` reads. (The
Android app used this plugin for that asset until SAGE could generate it.) One use
is left: the benchmark APK's `benchmark-build-info.properties`, the chipbox and
`sage` submodule commits for each device result. SAGE's perfbench leaves
`provenance` to the app, so this is the app filling in its own record.

The plugin reads commits from `.git` files without starting a process and resolves
only when a task runs, so a new commit neither invalidates the configuration cache
nor recompiles anything. Its overrides are `-Pchipbox.build.*`, then
`CHIPBOX_BUILD_*`. SAGE reads the same names for the apps in the opposite order:
there the environment variable wins.

**`chipbox.telemetry.config` is gone.** It got the Telemetry endpoint and write token into each
app until a second app needed the same. SAGE's app plugins do that now (`telemetryEndpoint = true`).

## Consequences

- The benchmark's commit stamping can move to SAGE's perfbench if another app needs
  the same provenance, and `chipbox.build.identity` would go with it.
- Until then the plugin stays dependency-free in its own included build, so
  applying it adds nothing to a module's build script classpath.
