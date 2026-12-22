// SAGE's settings plugin owns what every SAGE app repeats: the sage/local.properties copy, plugin and
// library repositories (FAIL_ON_PROJECT_REPOS), the `libs` catalog from sage/gradle/libs.versions.toml
// and TYPESAFE_PROJECT_ACCESSORS. A settings plugin can only come from a build included through
// pluginManagement, and that build is its own (sage-settings), separate from sage-build-logic.
pluginManagement {
    // Listed here because sage.settings itself brings the Android and Kotlin plugins, before it can add repositories.
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
    includeBuild("sage/sage-build-logic/sage-settings")
}

plugins {
    id("sage.settings")
}

sageSettings {
    // Develocity Build Scans on the free public service (scans.gradle.com): published from CI only
    // (tagged CI); locally nothing is uploaded unless you pass `--scan`. In this composite build the
    // root build owns the scan and the sage submodule's own Develocity plugin defers to it.
    publishBuildScansOnCi()

    // The remote build cache needs no call here: sage.settings turns it on when GRADLE_CACHE_URL (env)
    // or the sage.buildCache.url Gradle property is set. Everyone reads anonymously; only CI pushes,
    // and only with GRADLE_CACHE_PASSWORD set. GRADLE_CACHE_USER is optional: unset or blank means the
    // node's write user, "ci". The local cache stays on (default).
}

includeBuild("build-logic")
includeBuild("sage/sage-build-logic")
includeBuild("sage")

dependencyResolutionManagement {
    versionCatalogs {
        // Chipbox's own convention plugins live in a chipbox-owned catalog (not sage's `libs`, which
        // sage.settings creates), applied as `alias(chipbox.plugins.<name>)`.
        create("chipbox") {
            from(files("$settingsDir/gradle/chipbox.versions.toml"))
        }
    }
}

// ktlint + detekt are applied per-module by the SAGE plugins (`sage.android`/`jvm`/`kmp`, the app's
// `sage.compose.android.app` and the benchmark's `sage.android.benchmark` → `configureKtlint()`/
// `configureDetekt()` in sage-build-logic, via `alias(libs.plugins.*) apply false` on the root
// classpath) — there is no settings-level `chipbox.lint` convention. A module on a non-SAGE plugin
// gets no lint from them, so it must apply ktlint/detekt itself. The root project has no
// hand-written sources to lint.
rootProject.name = "Chipbox"

// apps/js (and the Kotlin/JS variants its shared deps expose via sage.kmp.js) is gated behind
// -Psage.js so ordinary Android/JVM builds and IDE syncs never configure Kotlin/JS. Include it
// only when the flag is set — an unconditional include made a no-flag sync fail to resolve its
// JS-only project deps (e.g. :cbox:common:appui:api exposes no JS variant without the flag).
// apps:server's web-bundle wiring is gated to match (see apps/server/build.gradle.kts).
// The emulator worker (apps/js-worker) and the browser-only emulator library it shares with apps/js
// (cbox/web/emulators) are JS-only too, so they sit behind the same gate.
if (providers.gradleProperty("sage.js").orNull.toBoolean()) {
    include(":apps:js")
    include(":apps:js-worker")
    include(":cbox:web:emulators")
}

include(
    // SAGE-aware modules
    ":apps:android",
    ":apps:jvm",
    ":apps:cli",
    ":apps:server",
    ":device-bench",

    // Test systems — measurement/golden harnesses run on the host JVM and on a device, not shipped.
    ":testing:abrender",
    ":testing:abrender-core",
    ":testing:host-bench",
    ":testing:bench-results",

    ":cbox:common:appui:api",
    ":cbox:android:artworkprovider:api",
    ":cbox:android:contentsource:file:di",
    ":cbox:common:contentsource:file:real",
    ":cbox:android:coroutines:api",
    ":cbox:common:database:api",
    ":cbox:android:database:di",
    ":cbox:common:database:real",
    ":cbox:common:history:api",
    ":cbox:common:history:real",
    ":cbox:common:history:fake",
    ":cbox:common:history:di",
    ":cbox:android:history:di",
    ":cbox:common:favorites:api",
    ":cbox:common:favorites:real",
    ":cbox:common:favorites:fake",
    ":cbox:common:favorites:di",
    ":cbox:android:favorites:di",
    ":cbox:common:playlists:api",
    ":cbox:common:playlists:real",
    ":cbox:common:playlists:fake",
    ":cbox:common:playlists:di",
    ":cbox:common:browserstate",
    ":cbox:common:webroutes",
    ":cbox:android:playlists:di",
    ":cbox:android:images:api",
    ":cbox:common:player-status:api",
    ":cbox:android:player:emulators:di",
    ":cbox:android:player:emulators:gba:native",
    ":cbox:common:player:emulators:gba:real",
    ":cbox:android:player:emulators:gme:native",
    ":cbox:common:player:emulators:gme:real",
    ":cbox:android:player:emulators:ncsf:native",
    ":cbox:common:player:emulators:ncsf:real",
    ":cbox:android:player:emulators:psf:native",
    ":cbox:common:player:emulators:psf:real",
    ":cbox:android:player:emulators:ssf:native",
    ":cbox:common:player:emulators:ssf:real",
    ":cbox:android:player:emulators:twosf:native",
    ":cbox:common:player:emulators:twosf:real",
    ":cbox:android:player:emulators:usf:native",
    ":cbox:common:player:emulators:usf:real",
    ":cbox:android:player:emulators:vgm:native",
    ":cbox:common:player:emulators:vgm:real",
    ":cbox:android:player:emulators:vgmstream:native",
    ":cbox:common:player:emulators:vgmstream:real",
    ":cbox:android:player:generator:di",
    ":cbox:common:player:generator:real",
    ":cbox:android:player:speaker:di",
    ":cbox:android:repository:di",
    ":cbox:common:repository:real",
    ":cbox:android:scanner:di",
    ":cbox:common:scanner:real",
    ":cbox:android:services:api",
    ":cbox:android:storage:api",
    ":cbox:common:ui:chrome:api",
    ":cbox:common:ui:components:api",
    ":cbox:common:ui:list:api",
    ":cbox:common:ui:freeform:api",
    ":cbox:common:uitest",
    ":cbox:android:ui:previews",
    ":cbox:android:ui:theme:api",

    ":cbox:common:appcomm:api",
    ":cbox:common:capabilities:api",
    ":cbox:common:contentsource:api",
    ":cbox:common:contentsource:fake",
    ":cbox:common:coverart:api",
    ":cbox:common:coverart:real",
    ":cbox:common:database:fake",
    ":cbox:common:debug:api",
    ":cbox:common:debug:di",
    ":cbox:common:debug:fake",
    ":cbox:common:debug:real",
    ":cbox:common:debug-info:api",
    ":cbox:common:debug-info:di",
    ":cbox:common:debug-info:fake",
    ":cbox:common:debug-info:real",
    ":cbox:common:entities:api",
    ":cbox:common:models:api",
    ":cbox:common:notif:api",
    ":cbox:common:notif:di",
    ":cbox:common:notif:fake",
    ":cbox:common:notif:real",
    ":cbox:common:organizer:api",
    ":cbox:common:organizer:real",
    ":cbox:common:perf:api",
    ":cbox:common:player:buffer:api",
    ":cbox:common:player:buffer:di",
    ":cbox:common:player:buffer:real",
    ":cbox:common:player:cache:api",
    ":cbox:common:player:cache:real",
    ":cbox:common:player:cache:fake",
    ":cbox:common:player:common:api",
    ":cbox:common:player:director:api",
    ":cbox:common:player:director:di",
    ":cbox:common:player:director:fake",
    ":cbox:common:player:director:real",
    ":cbox:common:crash:api",
    ":cbox:common:crash:real",
    ":cbox:common:player:emulators:api",
    ":cbox:common:player:emulators:di",
    ":cbox:common:player:emulators:fake",
    ":cbox:common:player:generator:api",
    ":cbox:common:player:generator:fake",
    ":cbox:common:player:persistence:api",
    ":cbox:common:player:persistence:di",
    ":cbox:common:player:persistence:fake",
    ":cbox:common:player:persistence:real",
    ":cbox:common:player:resampler:api",
    ":cbox:common:player:resampler:real",
    ":cbox:common:player:resampler:di",
    ":cbox:common:player:speaker:api",
    ":cbox:common:player:speaker:fake",
    ":cbox:common:player:speaker:real",
    ":cbox:common:readers:api",
    ":cbox:common:repository:api",
    ":cbox:common:repository:di",
    ":cbox:common:repository:fake",
    ":cbox:common:scanner:api",
    ":cbox:common:scanner:fake",
    ":cbox:common:settings:api",
    ":cbox:common:settings:di",
    ":cbox:common:settings:fake",
    ":cbox:common:settings:real",
    ":cbox:common:strings:api",
    ":cbox:common:strings:real",
    ":cbox:common:telemetry:api",
    ":cbox:common:telemetry:fake",
    ":cbox:common:telemetry:real",
    ":cbox:common:ui:fonts:api",
    ":cbox:common:ui:fonts:real",
    ":cbox:common:ui:theme:api",
    ":cbox:common:utils:api",

    ":features:browse-all-tracks:api",
    ":features:browse-all-tracks:real",
    ":features:browse-all-tracks:screenshot",
    ":features:browse-by-artist:api",
    ":features:browse-by-artist:real",
    ":features:browse-by-artist:screenshot",
    ":features:browse-by-game:api",
    ":features:browse-by-game:real",
    ":features:browse-by-game:screenshot",
    ":features:browse-by-platform:api",
    ":features:browse-by-platform:real",
    ":features:browse-by-platform:screenshot",
    ":features:favorites:api",
    ":features:favorites:real",
    ":features:favorites:screenshot",
    ":features:games-for-platform:api",
    ":features:games-for-platform:real",
    ":features:games-for-platform:screenshot",
    ":features:home:api",
    ":features:home:real",
    ":features:home:screenshot",
    ":features:artist-detail:api",
    ":features:artist-detail:real",
    ":features:artist-detail:screenshot",
    ":features:tracks-for-artist:api",
    ":features:tracks-for-artist:real",
    ":features:tracks-for-artist:screenshot",
    ":features:game-detail:api",
    ":features:game-detail:real",
    ":features:game-detail:screenshot",
    ":features:library:api",
    ":features:library:real",
    ":features:library:screenshot",
    ":features:playlists:api",
    ":features:playlists:real",
    ":features:playlists:screenshot",
    ":features:playlist-detail:api",
    ":features:playlist-detail:real",
    ":features:playlist-detail:route",
    ":features:playlist-detail:screenshot",
    ":features:folder-picker:api",
    ":features:folder-picker:real",
    ":features:folder-picker:screenshot",
    ":features:manage-library:api",
    ":features:manage-library:real",
    ":features:manage-library:screenshot",
    ":features:rescan-status:api",
    ":features:rescan-status:real",
    ":features:rescan-status:screenshot",
    ":features:now-playing:api",
    ":features:now-playing:real",
    ":features:now-playing:screenshot",
    ":features:playback-status:api",
    ":features:playback-status:real",
    ":features:error-log:api",
    ":features:error-log:real",
    ":features:crash-log:api",
    ":features:crash-log:real",
    ":features:component-library:api",
    ":features:component-library:real",
    ":features:component-library:route",
    ":features:search:api",
    ":features:search:real",
    ":features:search:screenshot",
    ":features:settings:api",
    ":features:settings:real",
    ":features:settings:route",
    ":features:settings:screenshot",
)

// 2sf starts with a digit — map to a valid project name. :real moved to cbox/common; :native stays in cbox/android.
project(":cbox:android:player:emulators:twosf").projectDir = file("cbox/android/player/emulators/2sf")
project(":cbox:android:player:emulators:twosf:native").projectDir = file("cbox/android/player/emulators/2sf/native")
project(":cbox:common:player:emulators:twosf").projectDir = file("cbox/common/player/emulators/2sf")
project(":cbox:common:player:emulators:twosf:real").projectDir = file("cbox/common/player/emulators/2sf/real")

// Kotlin/JS tests run under Node. Compose Multiplatform's JS distribution ships Skiko only as a
// browser/WASM loader (no Node loader), so any module whose JS module graph links Compose fails at
// import time before a single test runs (`Cannot find module './skiko.mjs'`). That is a property of
// the module graph, not of the test: a feature-real test that only exercises a VM still imports its
// module's Compose UI references.
//
// Disable the Node test task for every module that applies `sage.compose.kmp`. Pure modules —
// models, feature route keys, browser-state codecs — keep their jsNodeTest, and those are the
// shared JS-side suites CI runs. `cbox/common/appui/api` used to do this locally; centralising it
// keeps a new Compose module from silently re-breaking the web job.
//
// Only `jsNodeTest` is disabled, and its test executables are not compiled either: the task graph
// still compiles dependencies of a skipped task, and compiling ~95 unreachable Compose test
// executables is most of the aggregate web job's memory cost. These modules declare a Node test
// host only; if a browser test tree is added, give it a host and remove both disables.
gradle.beforeProject {
    plugins.withId("sage.compose.kmp") {
        tasks.matching {
            it.name == "jsNodeTest" ||
                (it.name.startsWith("compileTest") && it.name.endsWith("KotlinJs"))
        }.configureEach {
            enabled = false
        }
    }
}
