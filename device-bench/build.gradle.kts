plugins {
    // com.android.test with SDK levels, Java/Kotlin 25, detekt + ktlint, the AndroidX runner (emulator
    // errors suppressed), self-instrumentation and a non-debuggable `benchmark` build type matching the
    // app's: the audio and cache axes run their Kotlin inside this APK's process, and ART runs a
    // debuggable app's code several times slower.
    alias(libs.plugins.sage.android.benchmark)
    // Build identity (chipbox + sage commits) from `.git` files, resolved when the build runs; both
    // stamp "unknown" when the build context has no `.git` (a source tarball).
    id("chipbox.build.identity")
}

android {
    namespace = "net.sigmabeta.chipbox.benchmark"

    targetProjectPath = ":apps:android"

    packaging {
        jniLibs {
            // The audio axis links the emulator `:native` cores, whose `.so`s only exist for the
            // ABIs we build (arm64-v8a on device, x86_64 on emulator). A transitive lib ships stray
            // armeabi-v7a/armeabi/x86 ABIs; drop them so the install resolves an ABI that has our
            // cores rather than a core-less primary one. Extract the `.so`s at install time
            // (extractNativeLibs=true) rather than mmap'ing from the APK, matching :testing:abrender-core.
            excludes += setOf("**/armeabi-v7a/**", "**/armeabi/**", "**/x86/**")
            useLegacyPackaging = true
        }
    }
}

// The chipbox + sage commits go into every device result's provenance (the benchmark process can't
// read git). They ship as an asset in this APK, `benchmark-build-info.properties` (read by
// DeviceBenchmark.commits()), resolved when the task runs rather than while Gradle configures, so a
// new commit keeps the configuration cache and never recompiles this module.
androidComponents {
    onVariants { variant ->
        val writeBuildInfo = tasks.register<WriteBuildInfo>(
            "write${variant.name.replaceFirstChar(Char::uppercaseChar)}BuildInfo",
        ) {
            fileName = "benchmark-build-info.properties"
            entries.put("chipboxCommit", buildIdentity.shortCommit(rootDir))
            entries.put("sageCommit", buildIdentity.shortCommit(File(rootDir, "sage")))
        }
        variant.sources.assets?.addGeneratedSourceDirectory(writeBuildInfo, WriteBuildInfo::outputDirectory)
    }
}

dependencies {
    implementation(libs.androidx.test.ext.junit)
    implementation(libs.androidx.test.runner)
    implementation(libs.androidx.test.uiautomator)
    implementation(libs.androidx.benchmark.macro.junit4)
    // The SAGE logging facade the device axes log begin/end progress through. This module resolves
    // :android:logging to its release variant, so the axes construct AndroidHatchet(enabled = true)
    // rather than relying on its BuildConfig.DEBUG default.
    implementation(libs.sage.android.logging)
    implementation(libs.sage.common.coroutines)
    // Chipbox's bench-results pieces (scenario ids, audio/cache axes, corpus pin, provenance) on top of
    // SAGE's result schema, which it re-exports.
    implementation(projects.testing.benchResults)
    // SAGE's on-device half: the device probe, the portrait lock, the run options its device script
    // passes, and the result-file writer.
    implementation(libs.sage.testing.perfbenchDevice)
    // The app's artist-name delimiter rule (`ARTIST_NAME_DELIMITERS`), so the artist this benchmark
    // opens is derived exactly as the app derives it.
    implementation(projects.cbox.common.repository.api)
    // The reused raw-emulator-core render path (EmulatorBank/runRender) the device audio axis
    // times — the same KMP consumer that pulls each emulator's arm64 `.so` into this test APK.
    implementation(projects.testing.abrenderCore)
    // The production PCM-cache path the device cache probe drives: the real factory, the real
    // content-source hash registry, and the 2SF tag reader that resolves `_lib` chain files.
    implementation(projects.cbox.common.player.cache.real)
    implementation(projects.cbox.common.player.common.api)
    implementation(projects.cbox.common.contentsource.file.real)
    implementation(projects.cbox.common.readers.api)
    implementation(projects.cbox.common.models.api)
    implementation(projects.cbox.common.player.emulators.twosf.real)
}
