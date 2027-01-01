# Release process

How Chipbox releases are cut and published. The shared model every SAGE app follows is
[`sage/docs/releasing.md`](../sage/docs/releasing.md); this document is what chipbox adds to it (the
files, the Windows chain, the web image check) and the one-time setup in this repository. The
migration that built the original pipeline is history (`ci-actions-migration.md`).

## TL;DR — cutting a release

Releases are **tag-triggered, and the tag is cut for you**. Do not make a release branch by hand and
do not push a tag by hand: `release-publish.yml` refuses a tag that is not a release commit, so a
hand-pushed tag publishes nothing.

1. Land everything on `main` through a pull request and let CI go green.
2. Run **Cut a release** (Actions → Cut a release → Run workflow) with the version:

   ```sh
   gh workflow run cut-release.yml -f version=1.2.3
   ```

3. The cut refuses unless `ci.yml` passed on `main`'s commit, makes one `release` commit from it, tags
   that commit `1.2.3` and pushes both atomically. The tag push starts **Release**, which builds every
   artifact, publishes the GitHub release and re-renders the site.

There is no merge back to `main`, no per-line branch and no per-release commit on `main`: the release
commit is a squashed snapshot, and `main` has already had everything it contains.

## Branches

| Branch | Holds | Written by |
|---|---|---|
| `main` | All development. The only branch anyone commits to; the default. | People, through pull requests. |
| `release` | One commit per release. Its tree is exactly `main`'s tree at the released commit, and the message carries a `Source-Commit: <sha>` trailer. | `release-cut.yml` only. |
| `gh-pages` | The generated site. | `pages.yml` only; never edit it by hand. |

`release` is never checked out to work in. A release commit is made with `git commit-tree`, so it
cannot conflict, and the `Source-Commit` trailer is what proves which `main` commit CI passed. Every
cut compares the previous release commit's tree with the commit its trailer names; a tree that
differs means someone edited `release` by hand and the cut refuses.

The first cut creates `release` (this repository has none yet), so it needs no
`adopt-existing-release`; every later cut has a parent the guard can check.

### What is retired

`beta` was renamed to `main` and `release/3.0` is retired: nothing writes to it and no workflow reads
it. The branch still exists on the remote as a record; the next release comes from `main`. Tags that
predate the model (`3.0.0`, `3.0.1-beta02`, …) stay, and they set the floor for the next version: a
cut compares every tag that starts like `X.Y.Z` by its numeric prefix, so `3.0.1-beta02` means
`3.0.1` is the next legal release (the final release outranks its pre-release) and anything below it
is refused.

- A release tag is **strict `X.Y.Z`**: digits only, no `v`, no `-beta02`. The versioning code and
  `release-publish.yml` both refuse anything else.
- The first release is `1.0.0`, never `0.x` (desktop packaging coerces a major of 0 to 1, so a `0.x`
  would install as a downgrade). Minor and patch are one digit each.

## What the pipeline does

`release.yml` runs on a strict `X.Y.Z` tag and calls `build-dist.yml` (reusable, shared with the
nightly) under `SAGE_RELEASE: 'true'`:

| Job | Runner | Produces |
|---|---|---|
| `build` → `android` | ubuntu | split signed APKs (universal + per-ABI) and the R8 mapping |
| `build` → `desktop-linux` | ubuntu | `.deb` + `.rpm` (jpackage) |
| `build` → `windows-natives` | ubuntu | the emulator `.dll` (MinGW cross-compile) |
| `build` → `desktop-windows` | windows | `.msi` (jpackage over the prebuilt `.dll`) |
| `build` → `desktop-macos` | macos | `.dmg` (native `.dylib` build + jpackage) |
| `web-image` | ubuntu | multi-arch server image build + smoke — a check, not a publication |
| `publish` | ubuntu | the GitHub release, via `release-publish.yml` |
| `pages` | ubuntu | dispatches `pages.yml` |

`publish` needs both `build` and `web-image`: a failed image check blocks the release just as a
failed installer does. `pages` needs `publish`, so a tag that is not a release commit fails before a
byte reaches the site.

`build-dist.yml` sets `SAGE_RELEASE`/`SAGE_NIGHTLY_DATE` from its `mode` input, not from the caller's
environment: a called workflow inherits no `env`, so the switch has to be set where the build runs.
The installers are renamed from jpackage's numeric names to `chipbox-<version>-<arch>.<ext>`
(`chipbox-nightly-<date>-…` for a nightly); the APKs keep SAGE's own
`chipbox-<versionName>-<abi>.apk`, which SAGE also writes as `chipbox-nightly-<date>-<abi>.apk` for a
nightly.

### Why Windows is two jobs

jpackage can't cross-compile, but it also doesn't *compile* native code — it only *assembles*. So
`windows-natives` builds the `.dll` with the proven MinGW cross-compile on a Linux job, uploads them
as an artifact, and `desktop-windows` (which `needs` it) downloads them into
`apps/jvm/prebuilt-natives` and runs jpackage with
`-Pchipbox.jvm.prebuiltNativeDir=prebuilt-natives -Pchipbox.jvm.nativeTarget=windows-x64
-Pchipbox.jvm.nativeJdk=$JAVA_HOME`. No native Windows toolchain is needed.

The `.msi` step shells out to **WiX v3** (preinstalled on `windows-latest`; the job `choco install`s
it unpinned as a safety net) and exports `WIX_PATH` so Compose skips a bootstrap that would violate
Gradle Isolated Projects.

### Why the web image stays in `release.yml`

`web-image` builds the Dockerfile's default `runtime` target for `linux/amd64` and `linux/arm64`,
verifies the OCI index and smokes both. It publishes nothing (no registry, no credentials — see
[ADR-0003](../docs/adr/0003-web-app-self-hosted-browser-client.md)), so it is a release-time check:
it runs in `release.yml` only, not in the nightly and not in `build-dist.yml`.

## Nightly

`nightly.yml` builds `main` every night at 07:17 UTC and publishes it as the rolling `nightly`
prerelease:

1. `prepare` (SAGE's `nightly-prepare.yml`) picks the UTC date `YYMMDD` and the tip of `main`, and
   skips when the `nightly` release already points at that commit. `force` builds anyway.
2. `build` calls `build-dist.yml` with `mode: nightly`, the date and the commit.
3. `check-files` requires the Android, Linux and Windows files. The macOS `.dmg` is optional, because
   GitHub often has no macOS runner free: without it the nightly is published and the run still ends red.
4. `publish` (`nightly-publish.yml`) deletes last night's release, moves the `nightly` tag to the
   commit and recreates the release with tonight's assets.
5. `pages` dispatches the site build so the download page links the new nightly.

A nightly installs **beside** the release, never over it:

- Android: SAGE appends `.nightly` to the release variants' applicationId
  (`net.sigmabeta.chipbox.nightly`) and the launcher label says **Chipbox Nightly**. Both come from
  `apps/android/build.gradle.kts`.
- Desktop: `apps/jvm` names the package `chipbox-nightly`, so its installers sit beside `chipbox`.

The `nightly` tag is not a version: the versioning code ignores it, and it is replaced through the
API rather than pushed.

## Versioning

The details are SAGE's ([`sage/docs/app-versioning.md`](../sage/docs/app-versioning.md)); what
matters here:

- **A release** takes the strict `X.Y.Z` tag HEAD is on: version name `1.2.3`, code from SAGE's
  standard layout with platform digit 1 (Android). `SAGE_RELEASE: 'true'` is what turns the switch
  on, and a release build on a tag without it fails rather than ship `0.0.0-dev`.
- **A nightly** takes the date: version name `261210`, code `2612101` on Android. Nothing reads git
  for it.
- **Every other build** (local, pull requests, CI's checks, `verify.sh`) is `0.0.0-dev` / code 1.
- **Desktop package versions** are the number jpackage accepts: the tag for a release, `YY.M.D` for
  a nightly. jpackage names the file by that numeric version, which is why `build-dist.yml` renames
  the installers to the build's identity.
- **The embedded OS-package fields** (`.deb`/`.rpm` `Version`, `.msi` `ProductVersion`) stay numeric;
  a pre-release suffix cannot go there, and under this model there is none to put there.

`./gradlew :apps:android:printAppVersion --platform=android` and
`./gradlew -q :apps:jvm:printAppVersion --platform=desktop` print what a build takes in any mode.

## Published assets

For a release tag `X` the GitHub release carries (raw files, no zip wrapper):

- `chipbox-X-amd64.deb`, `chipbox-X-x86_64.rpm`, `chipbox-X-x64.msi`, `chipbox-X-arm64.dmg`
- `chipbox-X.<commits>-universal.apk`, `-arm64-v8a.apk`, `-armeabi-v7a.apk`, `-x86_64.apk`
- `chipbox-X.<commits>-mapping.txt.gz` — the R8 mapping for that build. It is not a download for
  users (the download page ignores it); keep it to de-obfuscate crash reports with `retrace` (see
  `apps/android/README.md`).

A nightly carries the same set with its date as the APK version and `chipbox-nightly-<date>` as the
prefix of every file name, APKs and mapping included.

The macOS `.dmg` is **Apple Silicon (arm64) only** — `macos-latest` is arm64, so Intel Macs aren't
covered (a universal build via `lipo`, or an `x86_64` runner, is a follow-up). It ships **unsigned**:
Gatekeeper warns on first launch (right-click → Open, or
`xattr -dr com.apple.quarantine`); Developer-ID signing + notarization is a TODO.

The intermediate CI **artifacts** (Actions → run → Artifacts) are always zipped by `upload-artifact`
(`compression-level: 0`, since installers are already compressed); the **release** assets are the raw
files.

## Download page automation

The landing site's [download page](https://sigmabeta.github.io/chipbox/download/) is generated by SAGE's shared
`sage/scripts/gen-download-page.sh`, never hand-edited. The app's `scripts/ci/gen-download-page.sh` is
a copy of SAGE's entry-point template, and its settings are in `.sage/download-page.conf`
(`DOWNLOAD_REPO=sigmabeta/chipbox`, `DOWNLOAD_BUILD_PAGE=build.md`):

- The generator reads the publishing releases from the GitHub API and prints the page in two content
  tabs: **Stable** (the latest release) and **Nightly** (the rolling `nightly` prerelease). Each tab
  links that release's **actual** asset filenames, so the APK `.commits` suffix is picked up without
  reconstruction and a platform with no asset is simply omitted.
- With no release yet the page says so per tab and exits 0 instead of failing the site build, and a
  404 from `gh api` is dropped rather than read as a release.
- `pages.yml` checks out the `sage` submodule and runs the generator into `docs/download.md` before
  `mkdocs build`, so the page follows the published releases with **no commit-back**.
  `docs/download.md` is a gitignored build artifact, never committed; regenerate it with
  `scripts/ci/gen-download-page.sh > docs/download.md` for a local build.

SAGE tests the generator itself; `verify.sh` runs `scripts/ci/gen-download-page.sh --check` as the
`download-page` task to validate this app's configuration without `gh` or the network.

`pages.yml` deploys from `main` (and `workflow_dispatch`), on docs changes and on dispatch by the
release and nightly workflows.

## One-time setup in this repository

1. **The default branch is `main`** (done: `beta` was renamed).
2. **Protect `release`.** A repository ruleset on `release` that blocks direct pushes, force pushes
   and deletion, with the release deploy key as a bypass actor. Nothing but the cut writes the
   branch, and the ruleset is what keeps it that way.
3. **Add the release deploy key.** Generate one used for nothing else:

   ```sh
   ssh-keygen -t ed25519 -N '' -C chipbox-release -f release_deploy_key
   ```

   Add `release_deploy_key.pub` as a deploy key with write access, delete both files, and store the
   private key as the `RELEASE_DEPLOY_KEY` secret. It is also the ruleset's bypass actor. The key is
   needed because a push made with `GITHUB_TOKEN` does not start another workflow, so the tag push
   would never start Release.
4. **Let Actions call SAGE's pieces.** The repository must allow actions and reusable workflows from
   outside the owner (SAGE's `.github/README.md`).
5. **Pages.** Enable Pages with "GitHub Actions" as the source; `pages.yml` has
   `workflow_dispatch`, which is what lets the release and nightly dispatch it.

## Secrets

| Secret | Used by | Notes |
|---|---|---|
| `CHIPBOX_KEY_ALIAS` / `CHIPBOX_KEYSTORE_PASSWORD` / `CHIPBOX_KEY_PASSWORD` | the `android` build job (release and nightly) | release APK signing with the committed `chipbox.jks`. A release or nightly build fails its signing check when any is missing; a dev build falls back to debug signing. |
| `RELEASE_DEPLOY_KEY` | `cut-release.yml` | private half of the write deploy key that pushes `release` and the tag. |
| `GRADLE_CACHE_USER` / `GRADLE_CACHE_PASSWORD` / `GRADLE_ENCRYPTION_KEY` | every Gradle job | remote build-cache **push** (anonymous read always works). The node's write user is `ci`; the workflows pass `ci` when `GRADLE_CACHE_USER` is unset. |

The cache's URL is not a secret: it is the `GRADLE_CACHE_URL` **repository variable**, passed to
SAGE's setup action as `cache-url`. Both release and nightly pass it and the cache secrets to
`build-dist.yml`; `web-image` reads the cache anonymously and consumes no secret.

## Verifying a release

CI proves the artifacts *build*, not that they *run*. After a release, sanity-check on real
hardware — especially the desktop installers, whose native `System.loadLibrary` and
`java.library.path` wiring CI can't exercise:

- Install the `.deb`/`.rpm`/`.msi` and **play a track through** (past the caching point) — confirms
  the bundled natives load and the cache writer completes.
- Check the launcher icon and that the app runs in **release** mode (title "Chipbox", not "Chipbox
  Debug"; the packaged app defaults `isDebug=false`, and only the dev `./gradlew :apps:jvm:run` opts
  into debug via `-Dchipbox.debug=true`).
- For a nightly, confirm it installed **beside** the release (`Chipbox Nightly` on the launcher,
  `chipbox-nightly` package on desktop) rather than over it.

## Gotchas

- **jpackage needs a full JDK** (not a stripped JBR). CI's Temurin has it; a machine building
  installers locally needs `-Pchipbox.jvm.jpackageJdk=/path/to/jdk`.
- **`publish` needs the whole build and the image check green** — a Windows or web-image failure
  skips publish, so a broken build never produces a partial release.
- **A tag is only a release if it is on a release commit.** `release-publish.yml` refuses a tag not
  on `origin/release`, not strict `X.Y.Z`, or without the `Source-Commit` trailer; use Cut a release.
- **Moving the `nightly` tag across a workflow change can fail.** GitHub refuses a token that would
  publish changes under `.github/workflows` unless the repository allows it, so a night whose commit
  changed the workflows may fail to move the tag; the next night tries again.
- **Local dry run**: `./gradlew :apps:jvm:packageReleaseDeb :apps:jvm:packageReleaseRpm
  -Pchipbox.jvm.jpackageJdk=…` builds the Linux installers without touching CI (needs
  `fakeroot`/`rpmbuild`).
