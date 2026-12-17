plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(libs.plugins.kotlin.serialization)
}

// Implementations behind the cover-art domain (coverart/api). The logic is all commonMain — files
// via okio, time via kotlin.time.Clock, waits via coroutines, IGDB search through SAGE's shared
// :common:igdb client, and cover image downloads behind the [CoverArtHttp] interface — so Android,
// the desktop JVM app and the CLI all share it (the js target keeps the metadata compile honest
// about purity). The app supplies the Ktor HttpClient (and with it the engine) that both SAGE's
// client and the Ktor-backed downloader use.
kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.coverart.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.coverart.api)
                api(projects.cbox.common.models.api)
                // CoverArtIgdb wraps SAGE's IgdbClient; KtorCoverArtHttp takes its HttpClient.
                api(libs.sage.common.igdb)
                api(libs.ktor.client.core)
                implementation(libs.okio)
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.coroutines.core)
            }
        }
        named("commonTest") {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.okio.fakefilesystem)
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.ktor.client.mock)
            }
        }
    }
}
