# build-logic/versioning

The `chipbox.app.versioning` plugin: puts `ChipboxVersioning` on the app module's build script
classpath. It configures nothing itself; `apps/android`'s `appVersioning { }` block calls it.

`ChipboxVersioning.layout` is chipbox's release version code layout on SAGE's versioning helper
(`net.sigmabeta.sage.plugins.versioning`): place-value slots for branch, platform, commits since the
latest tag, a banded pre-release tier (alpha 0–29, beta 30–69, rc 70–98, final 99), patch, minor and
major. Release codes must never go down, so the layout is fixed; see `arch-docs/release-process.md`.

## Tests

`src/test/kotlin/ChipboxVersioningTest.kt` pins the layout to the codes and names the old build script
generated for every past release tag and the next plausible ones, under each `GITHUB_REF_NAME` a build
sees. CI does not run build-logic tests; run them after touching the layout:

```sh
./gradlew -p build-logic :versioning:test
```
