plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
}

// Test doubles for the telemetry contracts: a recording ChipboxTelemetry and an in-memory consent.
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.telemetry.fake"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.telemetry.api)

                implementation(libs.kotlinx.coroutines.core)
            }
        }
    }
}
