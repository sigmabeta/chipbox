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
```

Opens the Compose Desktop window. Scan a library via Settings → Add
folder; play via Library → Browse by … → tap a track. WAV-rendering
CLI modes that used to live here (`scan` / `play` / single-file) were
removed when this became a gui-only app.

The library DB + render cache live under `<user.dir>/.chipbox-jvm/`.

The window plumbing is SAGE's `:common:ui:desktop-window`: `DesktopWindow.kt` fixes Chipbox's
choices for it (the size is stored under `window.width` / `window.height`, whole dp, which is
stored data; the default is 800 × 600) and `DesktopMain.kt` wires Escape/Backspace as Back
(`BackKeyHandler`) and opens links with `openUrl`. Only a floating window's size is saved, so a
maximized session does not make the next launch screen-sized. `DesktopWindowTest` pins the keys,
the default, the restore and that rule.

## Version

Versioning comes from SAGE: the module applies `sage.desktop.app` (the `sageDesktopApp { }`
block in `build.gradle.kts`), which reads the latest git tag (`git describe --tags --long`).

- The installers' `packageVersion` is the tag's numeric `MAJOR.MINOR.PATCH` (jpackage rejects
  a pre-release label). The plugin sets it on the jpackage tasks; the build script doesn't.
- `generateDesktopBuildInfo` generates `net.sigmabeta.chipbox.jvm.DesktopBuildInfo`:
  `VERSION_NAME` (`<tag>.<commits>`), `VERSION_CODE` (platform digit 2), `BUILD_TIME_MS` (the
  commit's time), `BUILD_BRANCH` and `BUILD_COMMIT`. `JvmAppInfoModule` builds `AppInfo` (shown
  in Settings) from it.
- Builds without `.git` can pass the values as `CHIPBOX_BUILD_VERSION`, `_VERSION_CODE`,
  `_BRANCH`, `_COMMIT`, `_TIME_MS` (or `-Pchipbox.build.*`). Without either the version is
  `0.0.0` / `0` (package `1.0.0`), the branch `desktop`, and the build logs a warning.

## Telemetry

`Main.kt` starts this launch's Telemetry right after installing the crash handler: the logged
errors become error Events from there on, and the crashes recorded since the last launch are sent
by the crash drain on `JvmTelemetryLaunch`'s `telemetryScope` (the app scope) and disk dispatcher —
the same launch shape `ChipboxApplication` uses on Android. The graph lists
`TelemetryBindings` (`:cbox:common:telemetry:real`); `di/JvmTelemetryModule.kt` provides the
`ChipboxTelemetryReporter` (OkHttp engine, queue in
`<appDataDir>/telemetry/queue.jsonl`, OS name/version and `os.arch` as device facts). The
endpoint and write token are compiled into the generated
`net.sigmabeta.chipbox.jvm.TelemetryBuildConfig` (`writeTelemetryConfig`, under
`build/generated/telemetryConfig`) from `CHIPBOX_TELEMETRY_URL` / `_TOKEN` or
`-Pchipbox.telemetry.url` / `.token`. Without them both are blank and the app binds SAGE's
no-op, so local builds send nothing. See `PRIVACY.md`.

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
