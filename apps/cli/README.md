# `:apps:cli`

> Headless terminal TUI for scanning, browsing, and organizing a Chipbox library on the desktop.

A JVM command-line app that drives the real Chipbox scan + library stack from an
interactive terminal menu. Unlike the GUI apps it does **not** use Metro — it
hand-assembles the slice it needs (`ChipboxLibrary`). It's a leaf at the top of
the graph: nothing depends on it.

The menus use SAGE's shared `:common:tui` pieces: `TuiStrings`/`TuiStringId` for
terminal chrome (Back, Cancel, Exit), `TuiPicker` for the numbered game picker,
and `TuiListState` for the browser's row window. App-specific menu labels,
actions, and dispatch stay here, with labels in `:cbox:common:strings` and the
menu flows resolving them through the CLI's `StringProvider`; Mordant itself is
re-exported by `:common:tui`.

## What this builds / how to run it

- **App target:** the `chipbox-cli` application (`mainClass =
  net.sigmabeta.chipbox.cli.MainKt`), built via the Gradle `application` plugin.
- **Run:** `./gradlew :apps:cli:run --console=plain` forks a JVM with `System.in`
  wired through for Mordant's raw-mode picker. The reliable way to drive the TUI
  is the installed distribution:
  `./gradlew :apps:cli:installDist` →
  `apps/cli/build/install/chipbox-cli/bin/chipbox-cli`.
- **Native library:** none. Every in-scope chiptune *and* streamed format is
  parsed from its file header by the pure-Kotlin `:cbox:common:readers:api`
  module, and the CLI never plays audio, so the distribution neither ships nor
  loads `libvgmstream` (or any other native emulator library). A scan reads
  bytes and parses headers; it never reaches a decoder. Mordant (through JNA)
  and bundled SQLite do load libraries of their own, so the start script passes
  `--enable-native-access=ALL-UNNAMED`; without it Java 25 prints a warning above the menu.
- The CLI never renders Compose; the build excludes the transitively-pulled
  Compose/skiko groups from the runtime classpath to keep the distribution slim.

## Entry point

`Main.kt`'s `main()` opens a Mordant `Terminal`, resolves the per-OS
SAGE's `appDataDir("chipbox-cli")`, constructs `ChipboxLibrary(workDir)`, and runs
`MainMenu`. `MainMenu` loops over the actions that currently apply (View needs a
scanned DB, Rescan needs a saved location, Organize/cover-art need both; Add /
Remove / Exit are always offered).

## Contents

| File | What it is |
| --- | --- |
| `Main.kt` | Entry point: terminal + `appDataDir` + `ChipboxLibrary` + `MainMenu`. |
| `ChipboxLibrary.kt` | Hand-wired scan/library stack: Room (bundled SQLite) → `DatabaseRepository`, `LocalFileContentSource`, `RealScanner`. Exposes scan + query helpers. |
| `MainMenu.kt` | Top-level menu loop; dispatches to the action handlers. |
| `LibraryMenu.kt`, `LibraryBrowser.kt`, `LibraryFolderPicker.kt` | Browse games / artists / platforms / tracks; the interactive folder picker. `LibraryBrowser`'s row window uses SAGE `TuiListState`, and `LibraryMenu` builds section counts/module labels from the string provider. |
| `LibraryScan.kt` | Runs a scan, reporting per-game progress. |
| `GetCoverArt.kt`, `OverrideCoverArt.kt` | IGDB cover-art fetch and manual game→IGDB link override (build the Ktor OkHttp client, SAGE's IGDB client, and the cover-art fetcher); only `OverrideCoverArt`'s game picker uses SAGE `Terminal.pick`/`TuiPicker`. |
| `OrganizeLibrary.kt` | Plans/applies an on-disk library reorganization via the shared organizer. |
| `CliStrings.kt`, `CliStringLoader.kt` | Builds the CLI's `StringProvider` from the packaged `.cvr` string resources (no Compose `getString`) and merges SAGE's `TuiStrings.english`; menu labels live in `cbox/common/strings`' `strings-cli.xml`. |

## Using it

`ChipboxLibrary` is the reusable core if you want the scan/query stack without
the menu:

```kotlin
val library = ChipboxLibrary(workDir = appDataDir(xdgName = "chipbox-cli", nativeName = "Chipbox CLI"))
library.addLibraryFolder(File("/music/chiptunes"))
val finalState = library.scan { name, trackCount -> println("Found $name ($trackCount tracks)") }
val games: List<Game> = library.games()
library.close()
```

## Module facts

- **Plugin:** `sage.jvm` + `application`.
- **Targets:** JVM only.
- **Source set:** `src/main/java` (`jvmSharedMain`).
- **SAGE/module dependencies:** `cbox/common` `scanner`, `repository`,
  `database`, `contentsource(.file)`, `readers`, `models`, `utils`, `strings`,
  `coverart`, `organizer`; `sage.common.tui` (re-exports Mordant),
  `sage.common.logging`, `sage.common.ui.strings`, `sage.common.app.dirs`;
  `sage.common.igdb`; bundled SQLite, kotlinx coroutines, Ktor client (OkHttp
  engine), okio. No emulator or native library dependency: scanning is pure
  Kotlin and the CLI does not play audio.
- **Tests:** `apps/cli/src/test/kotlin` — string-table assembly (app strings +
  SAGE terminal vocabulary), packaged string loading, and the browser row window
  (`:apps:cli:test`).
