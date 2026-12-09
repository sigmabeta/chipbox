plugins {
    // AGP application + Compose, SDK levels, Java/Kotlin 17, detekt + ktlint (root configs, per-module
    // baseline) and `<variant>PrintTestApk`. It also versions release builds from the latest git tag
    // (SAGE's standard layout, name "<tag>.<commits>") when the release workflow sets SAGE_RELEASE;
    // every other build is versionCode 1 / "0.0.0-dev".
    // Everything app-specific stays below.
    alias(libs.plugins.sage.compose.android.app)
    alias(libs.plugins.metro)
    // Build identity (branch, commit time) resolved at execution time into a generated asset.
    id("chipbox.build.identity")
}

// Metro's `interop.includeDagger()` keeps the compiler plugin recognising the existing
// Dagger-shaped `@Inject` / `@Provides` / `@Module` / `@Binds` annotations on the
// `@ContributesTo(AppScope::class)` modules across the compile classpath. The Hilt plugin
// and KSP step are gone (Milestone 6 — see arch-docs/architecture/sage-integration.md); the Dagger annotations
// stay because rewriting them as Metro-native (`@SingleIn(AppScope::class)`, etc.) buys
// nothing functional and would churn 30+ module files.
metro {
    interop {
        includeDagger()
    }
}

android {
    namespace = "net.sigmabeta.chipbox"

    defaultConfig {
        applicationId = "net.sigmabeta.chipbox"
    }

    // Per-ABI split APKs (arm64-v8a + x86_64) plus a universal one. The release publishes all three:
    // targeted, smaller per-arch installs alongside a one-APK-fits-all. No per-ABI versionCode offset
    // (these are direct downloads, not Play tracks where each ABI needs a distinct code).
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }

    signingConfigs {
        create("release") {
            // Set these as CI secrets/env vars. chipbox.jks lives at the repo root and is committed.
            // Treat blank the same as unset: GitHub Actions maps an undefined secret to an *empty*
            // string (not unset), so a `!= null` check would try to release-sign with blank creds and
            // fail ("Keystore was tampered with..."); blank → debug-sign fallback, like an unset var.
            val ksAlias = System.getenv("CHIPBOX_KEY_ALIAS")
            val ksPass = System.getenv("CHIPBOX_KEYSTORE_PASSWORD")
            val keyPass = System.getenv("CHIPBOX_KEY_PASSWORD")
            if (!ksAlias.isNullOrBlank() && !ksPass.isNullOrBlank() && !keyPass.isNullOrBlank()) {
                // isolated.rootProject (not rootProject.file) reads the repo-root keystore in an
                // Isolated-Projects-safe way: a project can't reach into another project's file().
                storeFile = isolated.rootProject.projectDirectory.file("chipbox.jks").asFile
                storePassword = ksPass
                keyAlias = ksAlias
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
            // Debug installs as a separate app (net.sigmabeta.chipbox.debug) so it can sit
            // alongside a release build. The artwork ContentProvider's authority is derived from
            // the applicationId at runtime (ArtworkUris, set in ChipboxApplication.attachBaseContext)
            // and declared with ${applicationId} in the manifest, so the two installs don't collide
            // on a duplicate provider authority.
            applicationIdSuffix = ".debug"
        }
        getByName("release") {
            // R8 shrink + optimize + obfuscate, plus resource shrinking. What must survive is in
            // proguard-rules.pro (each rule explains itself); the optimize defaults already pin
            // native-method classes/names for the JNI emulators. CI publishes the resulting
            // mapping.txt with the release (SAGE's collectReleaseApks task); see sage/docs/app-versioning.md.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Release-signed with chipbox.jks when the CHIPBOX_* env vars are present (CI); falls back
            // to debug signing otherwise. isNullOrBlank (not != null) to match the signingConfig above:
            // GitHub Actions maps an undefined secret to an empty string, and selecting the "release"
            // config when it has no storeFile fails with "missing required property storeFile".
            signingConfig = if (!System.getenv("CHIPBOX_KEY_ALIAS").isNullOrBlank()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        create("benchmark") {
            initWith(getByName("release"))
            isDebuggable = false
            isProfileable = true
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    // No BuildConfig: AGP writes the release versionName/versionCode into it, which change with every
    // commit, so the Kotlin compile, R8 and lint-vital would rerun per commit. Build-type constants
    // (DEBUG, BENCHMARK) live in src/<buildType>/kotlin/.../BuildFlags.kt; the version is read from
    // PackageManager and the build identity from the generated asset below (see AndroidBuildInfo).
    buildFeatures {
        buildConfig = false
    }

    lint {
        // Library folders are read by raw path, so the app asks for All Files Access by design (see
        // the manifest); the Play policy warning is about a store listing, not this build.
        disable += "ScopedStorage"
    }
}

// Build identity as an asset, `build-info.properties` (see AndroidBuildInfo): the branch (short
// commit on a detached HEAD, "unknown" without `.git`) and the commit time. The values resolve when
// the task runs, not while Gradle configures, so a new commit keeps the configuration cache, and
// assets never reach compilation, so the Kotlin compile, R8 and lint stay cacheable across commits.
// `-Pchipbox.build.branch` / `CHIPBOX_BUILD_BRANCH` (and `.timeMs` / `_TIME_MS`) override `.git`.
androidComponents {
    onVariants { variant ->
        val writeBuildInfo = tasks.register<WriteBuildInfo>(
            "write${variant.name.replaceFirstChar(Char::uppercaseChar)}BuildInfo",
        ) {
            fileName = "build-info.properties"
            entries.put("branch", buildIdentity.branch())
            entries.put("commitTimeMs", buildIdentity.commitTimeMs())
        }
        variant.sources.assets?.addGeneratedSourceDirectory(writeBuildInfo, WriteBuildInfo::outputDirectory)
    }
}

dependencies {
    implementation(projects.cbox.common.appui.api)
    // Host capability policy bound to the Android surface (full library + debug).
    implementation(projects.cbox.common.capabilities.api)
    // Pure contract module — used only for the fixed device-benchmark layout
    // (DeviceBenchmarkLayout) the `benchmark`-variant seed rebases onto.
    implementation(projects.testing.perfbenchCore)
    implementation(projects.cbox.common.crash.real)
    implementation(projects.cbox.common.strings.real)
    implementation(projects.cbox.android.artworkprovider.api)
    implementation(projects.cbox.common.database.real)
    implementation(projects.cbox.android.database.di)
    implementation(projects.cbox.common.history.di)
    implementation(projects.cbox.android.history.di)
    implementation(projects.cbox.common.favorites.di)
    implementation(projects.cbox.android.favorites.di)
    implementation(projects.cbox.common.playlists.di)
    implementation(projects.cbox.android.playlists.di)
    implementation(projects.cbox.android.services.api)
    implementation(projects.cbox.android.contentsource.file.di)
    implementation(projects.cbox.common.player.buffer.di)
    implementation(projects.cbox.common.player.director.di)
    implementation(projects.cbox.common.player.persistence.di)
    implementation(projects.cbox.android.player.emulators.di)
    implementation(projects.cbox.common.player.emulators.di)
    implementation(projects.cbox.android.player.generator.di)
    implementation(projects.cbox.android.player.speaker.di)
    implementation(projects.cbox.common.player.resampler.di)
    implementation(projects.cbox.android.repository.di)
    implementation(projects.cbox.common.repository.di)
    implementation(projects.cbox.android.scanner.di)
    implementation(projects.cbox.common.ui.components.api)
    implementation(projects.cbox.android.coroutines.api)
    implementation(projects.cbox.android.storage.api)
    implementation(projects.cbox.common.debug.di)
    implementation(projects.cbox.common.debugInfo.di)
    implementation(libs.sage.common.di)
    implementation(libs.sage.common.viewmodel.factory)
    implementation(projects.cbox.common.notif.di)
    implementation(projects.cbox.common.settings.di)
    implementation(projects.features.settings.api)
    implementation(projects.features.settings.real)

    implementation(libs.sage.common.appinfo)

    implementation(libs.sage.common.list)
    implementation(libs.sage.common.appcomm)
    implementation(libs.sage.common.analytics)
    implementation(libs.sage.common.logging)
    implementation(libs.sage.common.coroutines)
    implementation(libs.sage.common.ui.components)
    implementation(libs.sage.common.ui.strings)

    implementation(libs.sage.android.coroutines)
    implementation(libs.sage.android.first.content)
    implementation(libs.sage.android.logging)
    implementation(libs.sage.common.ui.perfCompose)
    implementation(libs.sage.common.ui.listScreens)
    implementation(libs.sage.android.ui.themes)

    implementation(libs.androidx.core.splash)
    implementation(libs.androidx.core.ktx)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtimeCompose)
    implementation(libs.androidx.compose.runtime.tracing)

    implementation(libs.metrox.viewmodel)
    implementation(libs.metrox.viewmodel.compose)

    testImplementation(libs.kotlin.test.junit)
}

// One-shot dependency warm-up for CI's `setup` job (moved here from the root build for Isolated
// Projects — a configuration must be resolved by its owning project, and the root may not reach
// into another project's tasks). Resolves the release runtime-classpath dependency GRAPH
// (`resolutionResult`, not `incoming.files`), downloading component metadata + POMs into the Gradle
// module cache — what the old `:apps:android:dependencies` report did. It resolves the graph rather
// than artifacts because forcing artifact selection on the Android release classpath fails with
// variant ambiguity (picking the concrete jar/aar is AGP-internal work the report never did).
// apps/jvm registers the same task name for its own classpath, so one unqualified
// `./gradlew resolveCiDependencies` warms both apps in a single configured invocation.
tasks.register("resolveCiDependencies") {
    description = "Resolves this app's dependency graph to warm the Gradle module cache (CI warm-up)."
    group = "ci"
    doLast { logger.lifecycle("Warmed the release dependency graph into the Gradle module cache.") }
}
// AGP creates the variant runtime-classpath configurations late, so wire the graph as a task input
// after evaluation. It's an input Provider so Gradle resolves it in its own (CC/Isolated-Projects
// safe) phase — resolving a cross-project configuration inside doLast triggers task creation at
// execution time, which the configuration cache forbids. Graph-only (not artifacts): forcing
// artifact selection on the Android release classpath fails with variant ambiguity.
afterEvaluate {
    val releaseDependencyGraph =
        configurations.named("releaseRuntimeClasspath")
            .flatMap { it.incoming.resolutionResult.rootComponent }
            .map { it.dependencies.size }
    tasks.named("resolveCiDependencies") {
        inputs.property("dependencyGraphSize", releaseDependencyGraph)
    }
}
