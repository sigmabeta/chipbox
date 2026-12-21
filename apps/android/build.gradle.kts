import net.sigmabeta.sage.plugins.versioning.VersioningMode
import net.sigmabeta.sage.plugins.versioning.versioningMode

plugins {
    // AGP application + Compose, SDK levels, Java/Kotlin 17, detekt + ktlint (root configs, per-module
    // baseline) and `<variant>PrintTestApk`. It also versions release builds from the strict X.Y.Z tag
    // (SAGE's standard layout, name "<tag>.<commits>") in a release build and from SAGE_NIGHTLY_DATE
    // in a nightly; every other build is versionCode 1 / "0.0.0-dev".
    // Everything app-specific stays below.
    alias(libs.plugins.sage.compose.android.app)
    // Reads this build's versioning mode (`versioningMode()`): a release or nightly is distributed, so
    // it must be signed, and a nightly is a separate app with its own launcher label.
    alias(libs.plugins.sage.app.versioning)
    alias(libs.plugins.metro)
    // Build identity (branch, commit time) resolved at execution time into a generated asset.
    id("chipbox.build.identity")
    // The Telemetry endpoint and write token, resolved at execution time into a generated asset.
    id("chipbox.telemetry.config")
}

/** The build's versioning mode: a release, a nightly, or a dev build. */
val buildMode: VersioningMode = versioningMode()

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
        // The launcher label: `@string/app_name`, or the nightly's own name (set below), so a nightly
        // reads as one on the launcher rather than as the release it installs beside.
        manifestPlaceholders["appLabel"] = "@string/app_name"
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
            // Release-signed with chipbox.jks when the CHIPBOX_* env vars are present (CI). A dev build
            // falls back to debug signing; a release or nightly build without them never gets this far,
            // because checkReleaseSigningForRelease fails preReleaseBuild. isNullOrBlank (not != null) to
            // match the signingConfig above: GitHub Actions maps an undefined secret to an empty string,
            // and selecting the "release" config when it has no storeFile fails with "missing required
            // property storeFile".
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

// A nightly is a separate app: SAGE appends `.nightly` to the release variant's applicationId, so it
// installs beside the release instead of over it, and this puts a label of its own on the launcher.
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        if (buildMode is VersioningMode.Nightly) {
            variant.manifestPlaceholders.put("appLabel", "Chipbox Nightly")
        }
    }
}

// A release or nightly build is distributed, so its release variant must be signed with chipbox.jks:
// when the CHIPBOX_KEY_* variables are missing, building the variant fails here with a message that
// names them, rather than shipping a development-signed APK. A dev build is not distributed and keeps
// the debug-signing fallback below. The variant's `preReleaseBuild` depends on the task, so only a
// build that builds the variant runs it, and it reads the variables when it runs.
val checkReleaseSigning = tasks.register("checkReleaseSigningForRelease", CheckReleaseSigning::class.java) {
    group = "verification"
    description = "Fails a release or nightly build of the release variant when the signing secrets are missing."
    mode.set(
        when (buildMode) {
            VersioningMode.Dev -> "dev"
            VersioningMode.Release -> "release"
            is VersioningMode.Nightly -> "nightly"
        },
    )
    keystorePath.set(isolated.rootProject.projectDirectory.file("chipbox.jks").asFile.absolutePath)
    keyAlias.set(providers.environmentVariable("CHIPBOX_KEY_ALIAS").orElse(""))
    storePassword.set(providers.environmentVariable("CHIPBOX_KEYSTORE_PASSWORD").orElse(""))
    keyPassword.set(providers.environmentVariable("CHIPBOX_KEY_PASSWORD").orElse(""))
}
tasks.matching { it.name == "preReleaseBuild" }.configureEach { dependsOn(checkReleaseSigning) }

abstract class CheckReleaseSigning : DefaultTask() {
    /** The build's versioning mode; a dev build signs nothing for distribution. */
    @get:Input
    abstract val mode: Property<String>

    /** Where the keystore is, for the message. */
    @get:Input
    abstract val keystorePath: Property<String>

    @get:Input
    abstract val keyAlias: Property<String>

    @get:Input
    abstract val storePassword: Property<String>

    @get:Input
    abstract val keyPassword: Property<String>

    @TaskAction
    fun check() {
        // A dev build is not distributed: it ships debug-signed, as before.
        if (mode.get() == "dev") return
        val missing = listOfNotNull(
            "CHIPBOX_KEY_ALIAS".takeIf { keyAlias.get().isBlank() },
            "CHIPBOX_KEYSTORE_PASSWORD".takeIf { storePassword.get().isBlank() },
            "CHIPBOX_KEY_PASSWORD".takeIf { keyPassword.get().isBlank() },
        )
        check(missing.isEmpty()) {
            "This is a ${mode.get()} build, so the release APK is signed with chipbox.jks, and " +
                "${missing.joinToString(", ")} ${if (missing.size == 1) "is" else "are"} not set. " +
                "Set ${if (missing.size == 1) "it" else "them"} for the build. The keystore is " +
                "${keystorePath.get()}."
        }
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

// The Telemetry endpoint and write token as an asset, `telemetry.properties` (see AndroidTelemetryConfig).
// `CHIPBOX_TELEMETRY_URL` / `_TOKEN` win over `-Pchipbox.telemetry.url` / `.token`; with neither the
// values are blank and the app binds SAGE's no-op reporter, so dev builds and forks send nothing.
// Release and nightly CI pass them; the asset is generated, never committed, and its task is not
// build-cached because it holds the token.
androidComponents {
    onVariants { variant ->
        val writeTelemetryConfig = tasks.register<WriteTelemetryConfig>(
            "write${variant.name.replaceFirstChar(Char::uppercaseChar)}TelemetryConfig",
        ) {
            format = TelemetryConfigFormat.PROPERTIES
            fileName = "telemetry.properties"
            url = telemetryConfig.url()
            token = telemetryConfig.token()
        }
        variant.sources.assets?.addGeneratedSourceDirectory(writeTelemetryConfig, WriteTelemetryConfig::outputDirectory)
    }
}

dependencies {
    implementation(projects.cbox.common.appui.api)
    // Host capability policy bound to the Android surface (full library + debug).
    implementation(projects.cbox.common.capabilities.api)
    // Pure contract module — used only for the fixed device-benchmark layout
    // (DeviceBenchmarkLayout) the `benchmark`-variant seed rebases onto.
    implementation(projects.testing.benchResults)
    implementation(projects.cbox.common.crash.real)
    implementation(projects.cbox.common.strings.real)
    implementation(libs.sage.common.ui.stringResources)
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
    implementation(libs.sage.common.debug)
    implementation(libs.sage.common.di)
    implementation(libs.sage.common.viewmodel.factory)
    implementation(projects.cbox.common.notif.di)
    implementation(projects.cbox.common.settings.di)
    // Telemetry: the shared bindings plus this app's reporter (OkHttp engine, filesDir queue).
    implementation(projects.cbox.common.telemetry.real)
    implementation(libs.ktor.client.okhttp)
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
