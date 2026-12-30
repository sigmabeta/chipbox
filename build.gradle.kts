plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.android.library) apply false
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.compose.compiler) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.detekt) apply false
    // Both linters are applied per-module by the SAGE base plugins (sage.kmp/android/jvm, via
    // configureDetekt()/configureKtlint()); declaring them here `apply false` puts their runtime on
    // the shared classpath so those by-id applications resolve. This replaced the old root
    // `subprojects {}` lint block (which Isolated Projects forbids).
    alias(libs.plugins.ktlint) apply false
}

// Kotlin/JS (only configured under -Psage.js=true) uses the system Node + Yarn (Node 22, yarn 1.x)
// instead of downloading its own: the download adds project-level `nodejs.org` / `yarnpkg` repos,
// which `FAIL_ON_PROJECT_REPOS` (sage.settings) rejects before any JS task can run. SAGE's script
// switches the download off on the root project's Node/Yarn extensions; it must be applied to the root.
apply(from = "sage/gradle/js-toolchain.gradle.kts")

// Force-bump npm transitives the Kotlin/JS toolchain drags in that Dependabot flags. yarn won't
// pick these up on its own because the parents declare older ranges, so each needs an explicit
// resolution; `kotlinUpgradeYarnLock` rewrites kotlin-js-store/yarn.lock to honor them. Drop a
// resolution once Kotlin's own request resolves at or above it: a stale one pins the package back
// (webpack was held at 5.107.2 while Kotlin 2.5 asks for 5.111.1).
//
//  - serialize-javascript / diff: RCE / DoS via mocha's 11.x test-runner (fixed in 7.x / 8.x). The
//    :unit-test-js workflow has been dropped from CI, so a mocha-major-bump regression here would
//    only surface in local jsTest invocations.
//  - ws: the TypedArray-`reason` uninitialized-memory read; one consumer still asks for 8.20.x.
//
// webpack, webpack-dev-server and uuid had resolutions too. Kotlin 2.5 asks for webpack 5.111.1 and
// webpack-dev-server 6.0.0, both past the patched releases, and dev-server 6 no longer pulls in
// sockjs, the only consumer of uuid.
plugins.withType<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnPlugin> {
    // Kotlin 2.4 moved `download` off YarnRootExtension onto the shared YarnRootEnvSpec, which is
    // what each project's YarnEnvSpec reads. Without it Kotlin looks for a downloaded yarn in
    // ~/.gradle/yarn instead of the system one.
    the<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootEnvSpec>().download.set(false)
    rootProject.the<org.jetbrains.kotlin.gradle.targets.js.yarn.YarnRootExtension>().apply {
        resolution("serialize-javascript", "^7.0.5")
        resolution("diff", "^8.0.4")
        resolution("ws", "^8.21.0")
    }
}

// chipbox's convention plugins live in the included build-logic build, which no task-name selector
// (`ktlintCheck`, `test`, …) reaches from here. Verification runs its lint and tests through these
// root tasks (scripts/ci/verify.sh static-analysis and unit-test, and the matching CI jobs).
val buildLogicProjects = listOf(":convention", ":git")
tasks.register("buildLogicLint") {
    group = "verification"
    description = "Runs ktlint and detekt over the included build-logic build."
    buildLogicProjects.forEach { path ->
        dependsOn(gradle.includedBuild("build-logic").task("$path:ktlintCheck"))
        dependsOn(gradle.includedBuild("build-logic").task("$path:detekt"))
    }
}
tasks.register("buildLogicTest") {
    group = "verification"
    description = "Runs the tests of the included build-logic build."
    buildLogicProjects.forEach { path ->
        dependsOn(gradle.includedBuild("build-logic").task("$path:test"))
    }
}

// Android device-test sources of every module that has them, compiled but not run. Compile-only:
// no device or emulator is needed. Listed by task path because Isolated Projects forbids the root
// from reaching into a subproject's task container; add a module here when it gains device tests.
tasks.register("deviceTestCompile") {
    group = "verification"
    description = "Compiles every module's Android device tests (no device needed)."
    dependsOn(
        ":cbox:common:player:speaker:real:compileAndroidDeviceTest",
        ":cbox:common:uitest:compileAndroidDeviceTest",
        ":testing:abrender-core:compileAndroidDeviceTest",
    )
}

// ktlint + detekt are applied per-module by the SAGE base plugins (sage.kmp/android/jvm) via
// configureDetekt()/configureKtlint(); the `apply false` declarations above just put their runtime
// on the shared classpath. This replaced the old root `subprojects { }` lint block, which Isolated
// Projects forbids (a project configuring its siblings). Per-module apply keeps ktlint co-resident
// with each module's Kotlin plugin, which ktlint-gradle's KMP integration needs.

// The `resolveCiDependencies` CI dependency-cache warm-up is registered in each app's own build
// file (apps/android, apps/jvm) rather than here — Isolated Projects forbids the root reaching into
// `project(":apps:*").tasks`, and a configuration must be resolved by its owning project anyway.

