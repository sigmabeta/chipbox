# Chipbox: A Chiptune Jukebox

Chipbox is a music player for video game soundtracks that doesn't play MP3s. It plays the original
sound-chip programs and data ripped from old consoles and arcade boards, and emulates the chips in
real time. The result sounds like the original hardware, and a whole game's soundtrack can fit in
a few dozen KiB.

- Browse your library by game and by artist, search it, and keep favorites and playlists.
- Track, game and artist names come straight from the files' own metadata.
- Runs on Android 8.0 and newer, and as a desktop app on Windows, Linux and macOS (Apple Silicon).
- A self-hosted server can scan a music folder and play it in a web browser.

Both native apps accept `chipbox://` links (Android intents and desktop launch arguments) that open
a screen directly: `chipbox://game/42`, `chipbox://artist/3/tracks?name=...`, `chipbox://library/playlists`,
`chipbox://settings` or a tab such as `chipbox://library` — the same paths as the browser URLs,
without the host. A link only navigates; it never starts playback. Admin and debug screens and the
picker-mode playlists have no link.

Get a release from the [download page](https://sigmabeta.github.io/chipbox/download/) or the
[GitHub releases](https://github.com/sigmabeta/chipbox/releases).

## Supported formats

| Format | System |
|--------|--------|
| SPC | Super Nintendo |
| NSF / NSFE | Nintendo (NES) |
| VGM / VGZ | Genesis / Mega Drive, 32X, arcade and many more |
| GBS | Game Boy |
| GSF | Game Boy Advance |
| PSF / miniPSF | PlayStation |
| USF / miniUSF | Nintendo 64 |
| SSF | Sega Saturn |
| 2SF | Nintendo DS |
| NCSF / miniNCSF | Nintendo DS (Nitro Composer) |
| AY, HES, KSS | ZX Spectrum, PC Engine, MSX |
| vgmstream | Streamed game audio: ADX, HCA, DSP, STRM and many more |

## Building

You need JDK 25 or newer and the Android SDK, including the NDK and CMake for the native emulator
cores. On a new machine, `scripts/dev/doctor.sh` reports which of these are missing and how to get
them.

```sh
git clone --recurse-submodules https://github.com/sigmabeta/chipbox.git
cd chipbox

./gradlew :apps:android:installDebug   # install on a connected Android device
./gradlew :apps:jvm:run                # run the desktop app on Linux or macOS
```

If you cloned without `--recurse-submodules`, run `git submodule update --init --recursive` first.

## Documentation

| Document | Covers |
|----------|--------|
| [Build from source](docs/build.md) | Windows and macOS packages, release signing, the web server's Docker image |
| [Architecture overview](arch-docs/architecture/overview.md) | Modules, dependency injection, navigation and tooling |
| [Architecture deep dives](arch-docs/architecture/) | Multiplatform structure, playback, feature screens, the web app and more |
| [Testing](arch-docs/testing.md) | The cross-platform UI test framework |
| [Benchmarks](device-bench/README.md) | Device audio, scroll and startup benchmarks |
| [Release process](arch-docs/release-process.md) | Cutting a release |
| [Roadmap](arch-docs/roadmap.md) | Planned features |
| [Decisions](docs/adr/) | Architecture decision records |
| [Glossary](GLOSSARY.md) | The terms the code and docs use |
| [Coding standards](CODING_STANDARDS.md) | Review-time rules |
