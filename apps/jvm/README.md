# Chipbox — desktop JVM app

Compose Multiplatform desktop port of the Android UI. Shares the same
`ChipboxAppUi` composable (Library / Search / Settings tabs, NowPlaying
overlay, per-tab back stacks) as Android via `cbox/android/appui/api`
(now `sage.kmp`).

It drives the **real native emulators** (not the `FakeEmulator` synth) —
GBA / GME / PSF / SSF / USF / 2SF / VGM, picked by file extension at
playback time.

## Build the native emulator libraries

The `.so`s are gitignored build artifacts. CMake / a host C-C++ toolchain
/ a JDK with JNI headers (`include/jni.h` + `include/linux/jni_md.h`) need
to be available; `apps/jvm/build.gradle.kts` registers Gradle tasks that
invoke CMake with the same flags this README used to document:

```bash
./gradlew :apps:jvm:nativeLibs     # builds all 7
./gradlew :apps:jvm:nativeEmulatorGme   # just one
```

`:apps:jvm:run` (below) already depends on `nativeLibs`, so launching the
desktop UI just-in-time builds anything missing.

Overrides:
- `-Pchipbox.jvm.cmake=/path/to/cmake` — defaults to `$PATH` cmake, then
  the Android SDK's bundled copy.
- `-Pchipbox.jvm.nativeJdk=/path/to/jdk` — defaults to a JDK probed from
  `~/.jdks` / `/usr/lib/jvm` with JNI headers present (Gradle's own
  `java.home` is often the Android Studio JBR, which strips headers).

Notes on host portability (the Android NDK build is unaffected):
- The host and NDK builds share the `cbox/native/*` CMake trees — the
  native code is no longer under `cbox/android` (two apps build it).
- `Gme.h` gained `#include <cstdint>` (NDK leaked it transitively).
- `-D__fastcall=` / `-D__cdecl=` / `-D__stdcall=` neutralise MSVC/x86
  calling-convention keywords NDK clang tolerates but host GCC rejects.
- The `android/log.h` shim + `liblog.a` satisfy psf's / mGBA's
  `__android_log_print` debug probes off-Android. The shim filters by
  priority (default WARN) so DMA / BIOS trace lines don't spam stderr;
  raise with `CHIPBOX_NATIVE_LOG_LEVEL=debug` (or `verbose|info|warn|
  error|fatal`, or `2`–`7`) when chasing an emulator bug.

## Run

```bash
./gradlew :apps:jvm:run
./gradlew :apps:jvm:run --args="chipbox://game/42"
```

Opens the Compose Desktop window. The first launch argument that decodes as a
Chipbox link (`chipbox://game/42`, or a bare `/game/42` desktop path; parsed by
`:cbox:common:webroutes`' `ChipboxDeepLink`) opens that screen; other arguments
are ignored. A link only navigates; it never starts playback. Scan a library via
Settings → Add folder; play via Library → Browse by … → tap a track. WAV-rendering
CLI modes that used to live here (`scan` / `play` / single-file) were
removed when this became a gui-only app.

The library DB + render cache live under `<user.dir>/.chipbox-jvm/`.

The window plumbing is SAGE's `:common:ui:desktop-window`: `DesktopWindow.kt` fixes Chipbox's
choices for it (the size is stored under `window.width` / `window.height`, whole dp, which is
stored data; the default is 800 × 600) and `DesktopMain.kt` wires Escape/Backspace as Back
(`BackKeyHandler`), closes the launcher splash with `CloseSplash()`, sets the window icon with
`rememberWindowIcon("icons/chipbox.png")` and opens links with `openUrl`. The splash image is
`src/main/splash/splash.png`, which `sage.desktop.app` shows from process start; debug and release
share it. Only a floating window's size is saved, so a maximized session does not make the next
launch screen-sized. `DesktopWindowTest` pins the keys, the default, the restore and that rule, and
`DesktopIconTest` checks the window icon resource decodes.

## Packages

The published packages are built with Compose's release tasks (`packageReleaseDeb`, `packageReleaseRpm`,
`packageReleaseMsi`, `packageReleaseDmg`), which shrink the app with ProGuard; the plain local tasks
(`packageDeb`, …) package it unshrunk. `proguard-rules.pro` keeps what dbus-java looks up by name for the
Linux media controls. `./gradlew :apps:jvm:runRelease` runs the shrunk app without packaging it. See
[SAGE's releasing doc](../../sage/docs/releasing.md#shrunk-desktop-packages).

## Version

Versioning comes from SAGE: the module applies `sage.desktop.app` (the `sageDesktopApp { }`
block in `build.gradle.kts`), which reads the git tag in a release build only.

- The installers' `packageVersion` is the tag, a strict `MAJOR.MINOR.PATCH` (`1.0.0` in a dev build). The plugin sets it on the jpackage tasks; the build script doesn't.
- `generateDesktopBuildInfo` generates `net.sigmabeta.chipbox.jvm.DesktopBuildInfo`:
  `VERSION_NAME` (the tag; `0.0.0-dev` in a dev build), `VERSION_CODE` (platform digit 2; 1 in a dev build), `BUILD_TIME_MS` (the
  commit's time), `BUILD_BRANCH` and `BUILD_COMMIT`. `desktopAppInfo()` builds `AppInfo` (shown
  in Settings) from it.
- Builds without `.git` can pass the values as `CHIPBOX_BUILD_VERSION`, `_VERSION_CODE`,
  `_BRANCH`, `_COMMIT`, `_TIME_MS` (or `-Pchipbox.build.*`). Without either the version is
  `0.0.0-dev` / `1` (package `1.0.0`) and the branch `desktop`.

## Telemetry

`Main.kt` calls `startTelemetry()` as soon as the graph exists, the same launch Android uses
([`:cbox:common:telemetry`](../../cbox/common/telemetry/README.md)): crash handler, reporter, error
forwarding, then the crashes recorded since the last launch. `di/JvmTelemetryBindings.kt` provides
what is the desktop's own: the OkHttp engine, the queue in `<appDataDir>/telemetry/queue.jsonl` and
the crash files in `<appDataDir>/crashes`. The endpoint and write token are compiled in by SAGE's
plugin (`telemetryEndpoint = true`) from `SAGE_TELEMETRY_BUILD_URL` / `SAGE_TELEMETRY_BUILD_TOKEN`.
Without them the app sends nothing and keeps no queue. Only release and nightly builds send
Telemetry; development builds never do. See `PRIVACY.md`.

## Verification status (host, x86-64 Linux)

All seven decode real, audible audio end-to-end on the JVM target via
the live `SourceDataLineSpeaker`.

| Emulator | Lib | Playback verified |
|----------|-----|-------------------|
| GME (spc/nsf/gbs) | libgme.so | ✅ Chrono Trigger SPC, 32 kHz |
| PSF (psf/minipsf/psf2) | libslopsf.so | ✅ FF IX .psf + FF7 .minipsf (chain) |
| VGM (vgm/vgz) | libvgm.so | ✅ Genesis .vgz, 44.1 kHz |
| USF (usf/miniusf) | libusf.so | ✅ Star Fox 64 .miniusf, 32 kHz |
| 2SF (2sf/mini2sf) | libtwosf.so | ✅ Sonic Rush .mini2sf, 44.1 kHz |
| GBA (gsf/minigsf) | libgba.so | ✅ Iridion 3D .minigsf (mgba), driver rate (32768/65536 Hz) |
| SSF/DSF | libssf.so | ✅ Panzer Dragoon .ssf + Skies .dsf (chain) |
