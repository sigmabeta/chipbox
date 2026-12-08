# Architecture overview

It targets modern Android (minSdk 26 / Android 8.0+, targetSdk 36) and also runs
as a desktop (JVM) application. The codebase is Kotlin Multiplatform, with a
shared Compose Multiplatform UI, Metro dependency injection, and Kotlin
coroutines.

## Architecture

Chipbox is a Kotlin Multiplatform project built on top of the **SAGE** scaffold
(included as the `sage` git submodule). Most modules follow an
`api` / `di` / `real` / `fake` split, with an `all` aggregator:

- `apps/android` — the Android application; `apps/jvm` — the desktop (JVM)
  application. Both wire the `:di` modules together and host the shared Compose
  UI.
- `cbox/common/**` — platform-agnostic, multiplatform code shared by both apps
  (player director, buffer, repository, scanner, settings, entities, and the
  Compose UI shell)
- `cbox/android/**` — Android-specific implementations (database, file content
  source, emulator JNI bridges, speaker output)
- `features/**` — Compose feature screens (library, browse, search, now-playing,
  game/artist detail, settings), most with `api` / `real` / `screenshot` modules
- `sage/` — build logic and shared infrastructure (submodule)

Dependency injection is **Metro** (with Dagger-annotation interop). Navigation
uses **Voyager**. Native emulator cores are integrated through JNI; everything
else is Kotlin.

## Tooling

- **Gradle** with the Kotlin DSL, configuration cache, and version catalogs
- **Metro** for dependency injection
- **Compose Multiplatform** (Material 3) for the shared UI
- **Voyager** for navigation
- **Paparazzi** for screenshot tests (`./gradlew verifyPaparazziDebug`)
- **ktlint** / **detekt** for static analysis (`./gradlew ktlintCheck detekt`;
  `./gradlew ktlintFormat` auto-fixes)
- **GitHub Actions** for CI (`.github/workflows/`: `ci.yml` push/PR checks,
  `release.yml` tag releases). Cutting a release: push a version tag — see
  [`release-process.md`](../release-process.md).
