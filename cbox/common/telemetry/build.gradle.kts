plugins {
    // Multiplatform: every app reports the same Events under the same name.
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(chipbox.plugins.kmp.test)
    // Metro compiler plugin: the reporter and the error forwarder are contributed to AppScope here.
    alias(libs.plugins.metro)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.telemetry"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                // `Telemetry`, its consent and the reporter's collaborators are in public signatures.
                api(libs.sage.common.telemetry)
                implementation(libs.sage.common.di)
                implementation(libs.kotlinx.coroutines.core)
                // SHA-256 for the Track / game / Artist pseudonyms, identically on every target.
                implementation(libs.okio)
            }
        }

        named("jvmSharedMain") {
            dependencies {
                // Crash files, for Android and the desktop. The browser sends its crashes as they happen.
                api(libs.sage.common.crash)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
                implementation(libs.ktor.client.mock)
                implementation(libs.okio.fakefilesystem)
                implementation(libs.kotlinx.serialization.json)
            }
        }

        named("jvmTest") {
            dependencies {
                // OldInstall: what an app from before SAGE's shared Telemetry left on disk and sent.
                implementation(projects.cbox.common.telemetry.fake)
            }
        }
    }
}
