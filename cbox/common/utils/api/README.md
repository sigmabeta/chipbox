# `:cbox:common:utils:api`

> Shared low-level utilities: byte/number helpers, the emulator dispatcher, and RSN/RAR archive unpacking.

A leaf-ish utility module of small, broadly-shared helpers. Despite the `:api`
suffix it is mostly concrete code (with `expect`/`actual` declarations for the
platform-specific bits), not interfaces — it's the common toolbox that the
scanner, playback, and app layers reuse. It does **not** apply `sage.compose.kmp`
(no Compose).

## Contents

**Byte & number helpers** (`commonMain`)
- `ByteArrayExtensions.kt` — `ByteArray.convert()` (Latin-1 / ISO-8859-1 decode, by hand since the common stdlib has none) and `ByteArray.convertUtf()` (UTF-8).
- `NumberFormatting.kt` — `formatDecimal(value, decimals)`, a multiplatform stand-in for `String.format("%.Nf")` (round half-up).

**Emulator dispatcher** (`expect`/`actual`)
- `EmulatorDispatcher.kt` — `expect val emulatorDispatcher`: a single dedicated thread every native-emulator call is confined to (tracks share one emulator object per core, which has no locking, so its loads/renders/teardowns must never overlap). JVM/Android actual = one daemon thread (`src/main/java`); JS actual = `Dispatchers.Default` (single event loop already serialises).

General-purpose dispatchers are not here: blocking I/O, computation and main come from SAGE's
injected `SageDispatchers` (`disk`, `computation`, `main`), which every app graph binds. The emulator
dispatcher stays app-local because `SageDispatchers` has no slot for it and its contract is
different: one named OS thread that playback's native-core calls are confined to, not a pool. Tracks
share one emulator object per core, which one thread at a time may drive, and a thread of its own keeps
long native calls out of the SAGE pools. Factories take it as a constructor
parameter (tests pass their own) and default to this one.

**RAR / RSN archive handling** (`expect`/`actual`)
- `RarEntry.kt` — `class RarEntry(name, bytes)` and `expect fun unrar(bytes): List<RarEntry>?` (null when not a readable RAR / no decoder on this platform). JVM/Android actual (`Rar.kt`, `src/main/java`) decodes via **junrar** (JVM-only, RAR 4.x and RAR 5.x including solid archives, RAR5 dictionaries capped at 32 MiB, in iteration order; null on a skipped header); JS actual (`Rar.kt`, `jsMain`) is a null stub.
- `RsnArchive.kt` — RSN files are solid-RAR archives bundling a game's SPC rips. `rsnSpcMembers(bytes)` returns the `.spc` members in stable subsong order (case-insensitive by name), dropping non-SPC and directory entries. The single source of truth for member ordering, shared by the scanner's `RsnReader` and the playback staging layer. Constants `RSN_EXTENSION` / `RSN_MEMBER_EXTENSION`.

**App data dir** (JVM, `src/main/java`)

## Why depend on this module

Depend on `:cbox:common:utils:api` when you need any of these primitives: the
emulator dispatcher (playback code), RSN unpacking
(`rsnSpcMembers` in the scanner and playback staging), the byte/number decoders,
or the JVM app data dir (desktop/CLI apps). It is a leaf — no Chipbox/SAGE module
dependencies, only kotlinx-coroutines (common) and junrar (JVM).

## Using it

```kotlin
import net.sigmabeta.chipbox.utils.emulatorDispatcher
import net.sigmabeta.chipbox.utils.rsnSpcMembers

// Confine native-emulator work to the single emulator thread.
withContext(emulatorDispatcher) { emulator.loadTrack(...) }

// Unpack an RSN set into its ordered SPC subsongs (null = not decodable here).
val members = rsnSpcMembers(rsnBytes) ?: return
val spcAtIndex = members[subsong].bytes
```

## Module facts

- **Plugin:** `sage.kmp` + `sage.kmp.js`
- **Targets:** Android + JVM; JS (Node) when built with `-Psage.js`
- **Source set:** `commonMain` (helpers + `expect`), `src/main/java`
  (`jvmSharedMain` actuals: emulator dispatcher, `unrar`), `jsMain`
  (JS actuals / stubs)
- **SAGE/module dependencies:** none (leaf). External libs:
  `api(libs.kotlinx.coroutines.core)` (common); `chipbox.junrar` (`jvmSharedMain`)
