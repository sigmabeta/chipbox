plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.settings.api"
    }

    sourceSets {
        // ChipboxSettingsManager lives in commonMain so the multiplatform ChipboxAppUi
        // (appui commonMain) can read the app settings.
        named("commonMain") {
            dependencies {
                api(libs.kotlinx.coroutines.core)
            }
        }
    }
}
