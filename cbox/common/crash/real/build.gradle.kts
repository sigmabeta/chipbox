plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.kotlin.serialization)
    alias(chipbox.plugins.kmp.test)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.crash.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.crash.api)

                // RealCrashReporter lives in jvmSharedMain (java.lang.Thread / java.io.File), so
                // these land there transitively through commonMain.
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.sage.common.appinfo)
                implementation(libs.sage.common.logging)
                // CrashTelemetryDrain: the telemetry facade and consent, Storage for its marker, and
                // TelemetryCrashFields for what a report says.
                implementation(projects.cbox.common.telemetry.real)
            }
        }

        named("jvmSharedMain") {
            dependencies {
                // AtomicFiles is plain JVM, so it only goes on the JVM-family source set.
                implementation(libs.sage.common.atomic.files)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.testing.testSupport)
                // RealCrashReporterTest decodes the written file back into a CrashReport.
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.sage.common.appinfo)
                implementation(libs.sage.common.logging)
                implementation(projects.cbox.common.telemetry.fake)
                // CrashLeakTest reads the request a crash is sent in.
                implementation(libs.ktor.client.mock)
                implementation(libs.okio.fakefilesystem)
            }
        }
    }
}
