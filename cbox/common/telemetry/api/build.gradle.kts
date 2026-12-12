plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(chipbox.plugins.kmp.test)
}

// The telemetry contracts feature code and the shell see: the consent toggle, the facade that
// records chipbox's own Events and the pseudonyms a play carries. The reporter and its wiring
// stay in :real and the app graphs.
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.telemetry.api"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                // TelemetryConsent.enabled is a Flow.
                api(libs.kotlinx.coroutines.core)
                // SHA-256 for the Track / game / Artist pseudonyms, identically on every target (as
                // the scanner's folder signature does).
                implementation(libs.okio)
            }
        }
    }
}
