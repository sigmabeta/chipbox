plugins {
    alias(libs.plugins.sage.kmp)
    alias(libs.plugins.sage.kmp.js)
    alias(chipbox.plugins.kmp.test)
}

kotlin {
    android {
        namespace = "net.sigmabeta.chipbox.common.settings.real"
    }

    sourceSets {
        named("commonMain") {
            dependencies {
                api(projects.cbox.common.settings.api)

                implementation(libs.sage.common.storage.common)
            }
        }

        named("commonTest") {
            dependencies {
                implementation(libs.sage.common.settings.general)
                implementation(libs.sage.testing.testSupport)
            }
        }
    }
}
