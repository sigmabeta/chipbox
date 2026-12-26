plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(chipbox.plugins.kmp.test)
}

// The production Generator wiring is pure Kotlin (the real work lives in the pure-JVM
// :cbox:common:player:cache:real). The Android Context that used to appear here was just
// caller-supplied config (the two cache dirs) — now passed as plain File params from the
// Android Hilt module — so this is one KMP module for both variants, no platform seam.
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.player.generator.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.player.generator.api)
                api(projects.cbox.common.player.emulators.api)
                api(projects.cbox.common.player.cache.real)

                // emulatorDispatcher: the default in-process render launcher's confinement thread.
                implementation(projects.cbox.common.utils.api)
            }
        }
        named("commonTest") {
            dependencies {
                implementation(projects.cbox.common.repository.fake)
            }
        }
    }
}
