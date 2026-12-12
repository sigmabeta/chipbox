plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
}

// The telemetry contracts feature code and the shell see: the consent toggle and the facade that
// records chipbox's own Events. The reporter and its wiring stay in :real and the app graphs.
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.telemetry.api"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                // TelemetryConsent.enabled is a Flow.
                api(libs.kotlinx.coroutines.core)
            }
        }
    }
}
