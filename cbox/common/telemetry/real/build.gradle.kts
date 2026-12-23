plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(chipbox.plugins.kmp.test)
    // TelemetryBindings is a Metro binding container each app graph lists.
    alias(libs.plugins.metro)
}

// Chipbox's side of the Telemetry pipeline: the Install id, the Session id, the consent setting,
// the Event facade and the reporter start-up over SAGE's :common:analytics-http. Everything is
// commonMain; each app graph supplies the Ktor engine, the file system and the device facts.
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.telemetry.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.telemetry.api)
                // AnalyticsHttpReporter, TelemetrySink and TelemetryValue are in public signatures,
                // and so are the Ktor HttpClient and okio FileSystem it takes.
                api(libs.sage.common.analytics.http)
                api(libs.sage.common.storage.common)
                implementation(libs.sage.common.logging)
                // AppScope, for TelemetryBindings' scoped bindings.
                implementation(libs.sage.common.di)
                // The queue's FileSystem and Path in ChipboxTelemetryReporter's signature.
                implementation(libs.okio)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(projects.cbox.common.telemetry.fake)
                implementation(libs.sage.testing.testSupport)
                implementation(libs.ktor.client.mock)
                implementation(libs.okio.fakefilesystem)
            }
        }

        // Only there when the build has a JS target. BrowserCrashListeners takes the page's `window`.
        matching { it.name == "jsMain" }.configureEach {
            dependencies {
                implementation(chipbox.kotlinx.browser)
            }
        }
    }
}
