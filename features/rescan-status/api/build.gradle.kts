plugins {
    alias(chipbox.plugins.feature.api)
}

// The route key, and how a scan looks, which the screen and the Home card share.
kotlin {
    sourceSets {
        named("commonMain") {
            dependencies {
                api(libs.sage.common.library.screens)
            }
        }
    }
}
